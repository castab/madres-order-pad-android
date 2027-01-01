// Command orderpad-station is Order Pad Station, the standalone station: it owns
// the database and the receipt printer and serves paired tablets over HTTPS.
//
//	orderpad-station [serve] -printer HOST[:PORT]|sim [-listen ADDR] [-name NAME] [-data DIR]
//	orderpad-station access mint [-no-print]
//	orderpad-station access cancel
//	orderpad-station access status
//	orderpad-station access revoke DEVICE-ID|all
//	orderpad-station settings [printer|name|listen VALUE]
//	orderpad-station backup NEW-DIRECTORY
//	orderpad-station menu
//
// Settings come from flags, then the environment, then the settings file of an
// installed station; see settings.go.
//
// Every command but serve talks to the running service through a socket in the data
// directory, so only someone in charge of the station itself can use them.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"os/signal"
	"strings"
	"syscall"
	_ "time/tzdata" // where it runs may carry no zone files
)

// version is set when building.
var version = "dev"

const usage = `usage:
  orderpad-station [serve] -printer HOST[:PORT]|sim [-listen ADDR] [-name NAME] [-data DIR]
  orderpad-station access mint [-no-print] [-data DIR]
  orderpad-station access cancel [-data DIR]
  orderpad-station access status [-data DIR]
  orderpad-station access revoke [-data DIR] DEVICE-ID|all
  orderpad-station settings [-data DIR]
  orderpad-station settings printer|name|listen VALUE
  orderpad-station backup [-data DIR] NEW-DIRECTORY
  orderpad-station menu
  orderpad-station version
ORDERPAD_PRINTER, ORDERPAD_LISTEN, ORDERPAD_NAME and ORDERPAD_DATA stand in for flags left out.
An installed station keeps the same settings in its station.conf.`

var errUsage = errors.New(usage)

func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, err)
		if errors.Is(err, errUsage) {
			os.Exit(2)
		}
		os.Exit(1)
	}
}

func run(args []string) error {
	name := "serve"
	if len(args) > 0 && !strings.HasPrefix(args[0], "-") {
		name, args = args[0], args[1:]
	}
	switch name {
	case "serve":
		c := newCommand("serve", keyPrinter, keyListen, keyName)
		if err := c.parse(args); err != nil {
			return err
		}
		if c.value(keyPrinter) == "" || c.NArg() > 0 {
			// No default: a station must never fall back to a pretend printer.
			return errUsage
		}
		stop, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer cancel()
		return serve(stop, options{
			data: c.value(keyData), listen: c.value(keyListen), printer: c.value(keyPrinter), name: c.value(keyName),
		}, slog.New(slog.NewTextHandler(os.Stderr, nil)))
	case "access":
		if len(args) == 0 {
			return errUsage
		}
		return access(args[0], args[1:])
	case "settings":
		return settings(args)
	case "backup":
		c := newCommand("backup")
		if err := c.parse(args); err != nil {
			return err
		}
		if c.NArg() != 1 {
			return errUsage
		}
		return backup(c.value(keyData), c.Arg(0))
	case "menu":
		if len(args) > 0 {
			return errUsage
		}
		return menu(os.Stdin, os.Stdout, run)
	case "version":
		fmt.Println(version)
		return nil
	}
	return errUsage
}
