package main

import (
	"context"
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"orderpad/internal/auth"
	"orderpad/internal/service"
	"orderpad/internal/store"
)

// install stands in for an installer: it returns the settings file, holding content.
func install(t *testing.T, content string) string {
	t.Helper()
	for _, key := range []string{keyPrinter, keyListen, keyName, keyData} {
		t.Setenv(key, "")
	}
	before := installed
	t.Cleanup(func() { installed = before })
	dir := t.TempDir()
	installed = installation{filepath.Join(dir, "station.conf"), filepath.Join(dir, "data"), filepath.Join(dir, "station.log")}
	if err := os.WriteFile(installed.settings, []byte(content), 0o644); err != nil {
		t.Fatal(err)
	}
	return installed.settings
}

func values(t *testing.T, args ...string) (printer, listen, name, data string) {
	t.Helper()
	c := newCommand("serve", keyPrinter, keyListen, keyName)
	if err := c.parse(args); err != nil {
		t.Fatal(err)
	}
	return c.value(keyPrinter), c.value(keyListen), c.value(keyName), c.value(keyData)
}

func TestSettingsPrecedence(t *testing.T) {
	install(t, "\ufeff# a comment\r\nORDERPAD_PRINTER = 10.0.0.1\r\n\r\nORDERPAD_NAME=Kitchen window\r\n")

	printer, listen, name, data := values(t)
	if printer != "10.0.0.1" || listen != ":8443" || name != "Kitchen window" || data != installed.data {
		t.Errorf("from the file: %q %q %q %q", printer, listen, name, data)
	}
	t.Setenv(keyPrinter, "10.0.0.2")
	if printer, _, name, _ = values(t); printer != "10.0.0.2" || name != "Kitchen window" {
		t.Errorf("the environment should win over the file: %q %q", printer, name)
	}
	if printer, _, name, _ = values(t, "-printer", "sim", "-name", ""); printer != "sim" || name != "" {
		t.Errorf("a flag should win, even an empty one: %q %q", printer, name)
	}
}

func TestInstalledSettingsStayOutOfOtherStations(t *testing.T) {
	install(t, "ORDERPAD_PRINTER=10.0.0.1\nORDERPAD_NAME=Kitchen\n")
	if printer, listen, name, data := values(t, "-data", "mine"); printer != "" || listen != "127.0.0.1:8443" || name != "" || data != "mine" {
		t.Errorf("with -data: %q %q %q %q", printer, listen, name, data)
	}
	t.Setenv(keyData, "/data")
	if printer, _, name, data := values(t); printer != "" || name != "" || data != "/data" {
		t.Errorf("with %s: %q %q %q", keyData, printer, name, data)
	}
}

func TestMisspelledSettingIsRefused(t *testing.T) {
	install(t, "ORDERPAD_PRINTER=sim\nORDERPAD_PRINTR=10.0.0.1\n")
	if err := newCommand("serve").parse(nil); err == nil || !strings.Contains(err.Error(), "line 2") {
		t.Errorf("got %v", err)
	}
}

func TestChangeSetting(t *testing.T) {
	path := install(t, "# The printer\nORDERPAD_PRINTER=sim\n#ORDERPAD_NAME=\n")
	for _, args := range [][]string{{"printer", "printer.lan:9101"}, {"name", "Café 1"}, {"listen", "192.168.1.20:8443"}} {
		if err := settings(append([]string{"-no-restart"}, args...)); err != nil {
			t.Fatalf("%q: %v", args, err)
		}
	}
	for _, args := range [][]string{
		{"printer", "two words"}, {"printer", ""}, {"listen", "8443"}, {"listen", ":0"}, {"listen", "host:1"},
		{"name", "a\nORDERPAD_PRINTER=sim"}, {"name", strings.Repeat("x", 31)}, {"data", "/tmp"}, {"printer"},
	} {
		if err := settings(append([]string{"-no-restart"}, args...)); err == nil {
			t.Errorf("%q was accepted", args)
		}
	}
	got, err := os.ReadFile(path)
	want := "# The printer\nORDERPAD_PRINTER=printer.lan:9101\n#ORDERPAD_NAME=\nORDERPAD_NAME=Café 1\nORDERPAD_LISTEN=192.168.1.20:8443\n"
	if err != nil || string(got) != want {
		t.Errorf("got %q %v, want %q", got, err, want)
	}
	if left, _ := filepath.Glob(path + ".*"); len(left) > 0 {
		t.Errorf("left behind: %q", left)
	}
	t.Setenv(keyData, t.TempDir())
	if err := settings([]string{"printer", "sim"}); err == nil || !strings.Contains(err.Error(), ".env") {
		t.Errorf("a station that isn't installed should say where to change it: %v", err)
	}
}

// start runs a station with the simulated printer until the test ends it.
func start(t *testing.T) (data string, stop func() error) {
	t.Helper()
	// Short, as the path of a socket can't be long.
	data, err := os.MkdirTemp("", "op")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	ended := make(chan error, 1)
	go func() {
		ended <- serve(ctx, options{data: data, listen: "127.0.0.1:0", printer: simulated, name: ""},
			slog.New(slog.NewTextHandler(io.Discard, nil)))
	}()
	stopped := false
	stop = func() error {
		if stopped {
			return nil
		}
		stopped = true
		cancel()
		return <-ended
	}
	t.Cleanup(func() {
		stop()
		os.RemoveAll(data)
	})
	for deadline := time.Now().Add(20 * time.Second); ; time.Sleep(20 * time.Millisecond) {
		var reply statusReply
		if err = call(data, "GET", "/status", nil, &reply); err == nil {
			if reply.Printer != simulated || reply.Listen == "" {
				t.Errorf("status: %+v", reply)
			}
			return data, stop
		}
		if time.Now().After(deadline) {
			t.Fatal(err)
		}
	}
}

func TestBackup(t *testing.T) {
	data, stop := start(t)
	target := filepath.Join(t.TempDir(), "copy")
	if err := backup(data, target); err != nil {
		t.Fatal(err)
	}
	if err := backup(data, target); err == nil {
		t.Error("a backup was written over another")
	}
	entries, err := os.ReadDir(data)
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if strings.HasPrefix(entry.Name(), stagedPrefix) {
			t.Errorf("left behind: %s", entry.Name())
		}
	}
	if err := stop(); err != nil {
		t.Fatal(err)
	}
	original, err := auth.LoadIdentity(data)
	if err != nil {
		t.Fatal(err)
	}
	if copied, err := auth.LoadIdentity(target); err != nil || copied.Check != original.Check {
		t.Errorf("the copy is another station: %q %v, want %q", copied.Check, err, original.Check)
	}
	records, err := store.Open(filepath.Join(target, service.DatabaseName))
	if err != nil {
		t.Fatal(err)
	}
	records.Close()
}

func TestFailedBackupLeavesNothing(t *testing.T) {
	target := filepath.Join(t.TempDir(), "copy")
	if err := backup(t.TempDir(), target); err == nil {
		t.Fatal("there is no station to back up")
	}
	if _, err := os.Stat(target); !os.IsNotExist(err) {
		t.Errorf("the folder is still there: %v", err)
	}
}

func TestStaleBackupsAreCleared(t *testing.T) {
	data := t.TempDir()
	for _, name := range []string{stagedPrefix + "1", "backup-mine"} {
		if err := os.Mkdir(filepath.Join(data, name), 0o700); err != nil {
			t.Fatal(err)
		}
	}
	clearStaged(data, slog.New(slog.NewTextHandler(io.Discard, nil)))
	entries, _ := os.ReadDir(data)
	if len(entries) != 1 || entries[0].Name() != "backup-mine" {
		t.Errorf("left: %v", entries)
	}
}

func TestStopLetsAPrintFinish(t *testing.T) {
	data, stop := start(t)
	printed := make(chan error, 1)
	go func() {
		var reply mintReply
		printed <- call(data, "POST", "/mint", mintRequest{Print: true}, &reply)
	}()
	time.Sleep(100 * time.Millisecond) // the simulated printer takes 300
	if err := stop(); err != nil {
		t.Errorf("stopping: %v", err)
	}
	if err := <-printed; err != nil {
		t.Errorf("the print was cut off: %v", err)
	}
}

func TestMenu(t *testing.T) {
	var ran []string
	in := strings.NewReader("1\n9\n4\n10.0.0.5\n5\n\n6\nfolder\n0\n1\n")
	var out strings.Builder
	err := menu(in, &out, func(args []string) error {
		ran = append(ran, strings.Join(args, " "))
		return nil
	})
	want := "access mint -no-print|settings printer 10.0.0.5|backup -- folder"
	if got := strings.Join(ran, "|"); err != nil || got != want {
		t.Errorf("ran %q %v, want %q", got, err, want)
	}
	if err := menu(strings.NewReader("1\n"), &out, func([]string) error { return nil }); err != nil {
		t.Errorf("at the end of the input: %v", err)
	}
}

func TestLogFile(t *testing.T) {
	dir := t.TempDir()
	path, previous := filepath.Join(dir, "station.log"), filepath.Join(dir, "station-previous.log")
	if err := os.WriteFile(path, []byte("before\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	log, err := openLog(path, previous, 20)
	if err != nil {
		t.Fatal(err)
	}
	for _, line := range []string{"one\n", "two\n", "three\n", "four\n", strings.Repeat("x", 30) + "\n", "five\n"} {
		if n, err := log.Write([]byte(line)); err != nil || n != len(line) {
			t.Fatalf("%q: %d %v", line, n, err)
		}
	}
	if err := log.Close(); err != nil {
		t.Fatal(err)
	}
	now, _ := os.ReadFile(path)
	old, _ := os.ReadFile(previous)
	if string(now) != "five\n" || string(old) != strings.Repeat("x", 30)+"\n" {
		t.Errorf("now %q, previous %q", now, old)
	}
}

func TestNewSettingsFileIsReadable(t *testing.T) {
	content, err := os.ReadFile("station.conf")
	if err != nil {
		t.Fatal(err)
	}
	got, err := parseSettings(string(content))
	if err != nil || got[keyPrinter] != "" || got[keyListen] != ":8443" {
		t.Errorf("got %v %v", got, err)
	}
}

func TestServiceCheck(t *testing.T) {
	for args, good := range map[string]bool{
		"-printer 192.168.1.50 -name Kitchen": true, "-printer sim": true, "-printer a/b": false,
		"-printer sim -data x": false, "-printer sim more": false,
	} {
		err := serviceCommand(append([]string{"check"}, strings.Fields(args)...))
		if (err == nil) != good {
			t.Errorf("%q: %v", args, err)
		}
	}
}
