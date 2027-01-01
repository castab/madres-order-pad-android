package main

import (
	"errors"
	"flag"
	"fmt"
	"io/fs"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode"

	"orderpad/internal/printer"
)

// The settings, as they are named in the environment and in the settings file.
const (
	keyPrinter = "ORDERPAD_PRINTER"
	keyListen  = "ORDERPAD_LISTEN"
	keyName    = "ORDERPAD_NAME"
	keyData    = "ORDERPAD_DATA"
)

var settingFlags = map[string]struct{ flag, usage string }{
	keyPrinter: {"printer", "printer as `HOST[:PORT]`, an IP address or a hostname, or sim"},
	keyListen:  {"listen", "`address` to serve tablets on; never one open to the internet"},
	keyName:    {"name", "`name` that tablets on the same network find the station by; without one it isn't announced"},
	keyData:    {"data", "`directory` holding the database and certificate"},
}

// installation is where an installer puts a station. Without one, all are empty.
// log says where the log is, to people.
type installation struct{ settings, data, log string }

// installed is where this system's installer puts a station. Tests change it.
var installed = func() installation {
	switch runtime.GOOS {
	case "windows":
		if root := os.Getenv("ProgramData"); root != "" {
			root = filepath.Join(root, "Order Pad Station")
			return installation{
				filepath.Join(root, "station.conf"), filepath.Join(root, "data"), filepath.Join(root, "logs", "station.log"),
			}
		}
	case "linux":
		return installation{"/etc/orderpad-station/station.conf", "/var/lib/orderpad-station", "journalctl -u orderpad-station"}
	}
	return installation{}
}()

// command is one command's flags and the settings that apply to it: a flag wins
// over the environment, and that over the settings file of an installed station.
// That file counts only when nothing else names a data directory, so a container
// or a station run by hand never picks up the settings of an installed one.
type command struct {
	*flag.FlagSet
	given map[string]string
	// file is nil unless the installed station is meant.
	file map[string]string
}

// newCommand returns a command that takes the data directory and the settings in keys.
func newCommand(name string, keys ...string) *command {
	c := &command{FlagSet: flag.NewFlagSet(name, flag.ContinueOnError), given: map[string]string{}}
	for _, key := range append(keys, keyData) {
		about := settingFlags[key]
		c.Func(about.flag, about.usage, func(value string) error {
			c.given[key] = value
			return nil
		})
	}
	return c
}

func (c *command) parse(args []string) error {
	if err := c.Parse(args); err != nil {
		return err
	}
	if _, ok := c.given[keyData]; ok || os.Getenv(keyData) != "" || installed.settings == "" {
		return nil
	}
	content, err := os.ReadFile(installed.settings)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return explain(err)
	}
	c.file, err = parseSettings(string(content))
	if err != nil {
		return fmt.Errorf("%s: %w", installed.settings, err)
	}
	return nil
}

func (c *command) value(key string) string {
	if value, ok := c.given[key]; ok {
		return value
	}
	if value := os.Getenv(key); value != "" {
		return value
	}
	if value := c.file[key]; value != "" {
		return value
	}
	switch {
	case key == keyData && c.file != nil:
		return installed.data
	case key == keyData:
		return "data"
	case key == keyListen && c.file != nil:
		return ":8443"
	case key == keyListen:
		return "127.0.0.1:8443"
	}
	return ""
}

// parseSettings reads lines of NAME=value. An unknown name is refused, as it is
// most likely a misspelled one.
func parseSettings(content string) (map[string]string, error) {
	out := map[string]string{}
	// Notepad may have put a mark at the start.
	for i, line := range strings.Split(strings.TrimPrefix(content, "\ufeff"), "\n") {
		line = strings.TrimSpace(line)
		if line == "" || line[0] == '#' {
			continue
		}
		key, value, ok := strings.Cut(line, "=")
		key = strings.TrimSpace(key)
		if _, known := settingFlags[key]; !ok || !known {
			return nil, fmt.Errorf("line %d isn't a setting", i+1)
		}
		out[key] = strings.TrimSpace(value)
	}
	return out, nil
}

// withSetting returns content with one setting changed, in its place, and
// everything else as it was.
func withSetting(content, key, value string) string {
	lines := strings.Split(strings.TrimRight(content, "\r\n"), "\n")
	line := key + "=" + value
	place := -1
	for i, old := range lines {
		name, _, ok := strings.Cut(strings.TrimPrefix(old, "\ufeff"), "=")
		if ok && strings.TrimSpace(name) == key {
			place = i // the last one counts
		}
	}
	if place >= 0 {
		lines[place] = line
	} else {
		lines = append(lines, line)
	}
	return strings.TrimLeft(strings.Join(lines, "\n"), "\n") + "\n"
}

// checkSetting returns a value as it is to be kept, or why it can't be used.
func checkSetting(key, value string) (string, error) {
	value = strings.TrimSpace(value)
	switch key {
	case keyPrinter:
		if value == simulated {
			return value, nil
		}
		if _, err := printer.Address(value); err != nil {
			return "", err
		}
	case keyListen:
		host, port, err := net.SplitHostPort(value)
		n, portErr := strconv.Atoi(port)
		if err != nil || portErr != nil || n < 1 || n > 65535 || host != "" && net.ParseIP(host) == nil {
			return "", errors.New("That isn't :PORT or ADDRESS:PORT, such as :8443.")
		}
	case keyName:
		if len([]rune(value)) > 30 || strings.ContainsFunc(value, func(r rune) bool { return !unicode.IsPrint(r) }) {
			return "", errors.New("A name is up to 30 letters, digits, spaces and signs.")
		}
	}
	return value, nil
}

// settings shows the settings, or changes one of an installed station.
func settings(args []string) error {
	c := newCommand("settings")
	noRestart := c.Bool("no-restart", false, "leave the running station as it is for now")
	if err := c.parse(args); err != nil {
		return err
	}
	switch c.NArg() {
	case 0:
		return showSettings(c)
	case 2:
		for _, key := range []string{keyPrinter, keyName, keyListen} {
			if settingFlags[key].flag == c.Arg(0) {
				return changeSetting(c, key, c.Arg(1), !*noRestart)
			}
		}
	}
	return errUsage
}

const elsewhere = `This station gets its settings from how it is started, so change them there:
  Docker               .env, beside compose.yaml
  GL-MT3000 router     /etc/config/orderpad
  started by hand      its flags, or ORDERPAD_... in the environment`

func showSettings(c *command) error {
	// What the running station uses counts, wherever it came from.
	var now statusReply
	err := call(c.value(keyData), "GET", "/status", nil, &now)
	if err != nil && c.file == nil {
		return err
	}
	if err != nil {
		fmt.Println("The station isn't running. It is set to:")
		now.Printer, now.Name, now.Listen = c.value(keyPrinter), c.value(keyName), c.value(keyListen)
	}
	name := now.Name
	if name == "" {
		name = "none, so tablets need its address"
	}
	fmt.Println("Printer:  ", now.Printer)
	fmt.Println("Name:     ", name)
	fmt.Println("Listens on", now.Listen)
	fmt.Println("Data in   ", c.value(keyData))
	if c.file != nil {
		fmt.Println("Settings: ", installed.settings)
		fmt.Println("Log:      ", installed.log)
	} else {
		fmt.Println(elsewhere)
	}
	return nil
}

func changeSetting(c *command, key, value string, restart bool) error {
	if c.file == nil {
		return errors.New(elsewhere)
	}
	value, err := checkSetting(key, value)
	if err != nil {
		return err
	}
	content, err := os.ReadFile(installed.settings)
	if err != nil {
		return explain(err)
	}
	if err := replaceFile(installed.settings, withSetting(string(content), key, value)); err != nil {
		return explain(err)
	}
	if !restart {
		fmt.Println("Saved. The station uses it from its next start.")
		return nil
	}
	fmt.Println("Saved. Restarting the station...")
	if err := restartService(); errors.Is(err, errNotInstalled) {
		fmt.Println("It doesn't run as a service here, so restart it yourself.")
		return nil
	} else if err != nil {
		return fmt.Errorf("the setting is saved, but the station couldn't be restarted: %w", explain(err))
	}
	if err := waitReady(c.value(keyData), time.Minute); err != nil {
		return err
	}
	fmt.Println("The station is running with it.")
	return nil
}

// replaceFile writes beside the file and then renames, so that it is never half written.
func replaceFile(path, content string) error {
	about, err := os.Stat(path)
	if err != nil {
		return err
	}
	beside, err := os.CreateTemp(filepath.Dir(path), filepath.Base(path)+".*")
	if err != nil {
		return err
	}
	defer os.Remove(beside.Name())
	_, err = beside.WriteString(content)
	err = errors.Join(err, beside.Chmod(about.Mode().Perm()), beside.Sync(), beside.Close())
	if err != nil {
		return err
	}
	return os.Rename(beside.Name(), path)
}

// explain says what to do about being refused, which is how the station keeps
// its key and sign-in codes from other people on the computer.
func explain(err error) error {
	if !slices.ContainsFunc(refusals, func(refusal error) bool { return errors.Is(err, refusal) }) {
		return err
	}
	how := "run this with sudo"
	if runtime.GOOS == "windows" {
		how = "run this as administrator"
	}
	return fmt.Errorf("only an administrator may do this: %s (%w)", how, err)
}

// refusals are the errors for not being allowed. The second is what Windows says
// about a socket.
var refusals = []error{fs.ErrPermission, syscallRefused}
