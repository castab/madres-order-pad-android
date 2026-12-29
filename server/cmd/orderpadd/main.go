// Command orderpadd is the order station: it owns the database and the receipt
// printer and serves paired tablets over HTTPS.
//
//	orderpadd [serve] -printer HOST[:PORT]|sim [-listen ADDR] [-name NAME] [-data DIR]
//	orderpadd access mint [-no-print]
//	orderpadd access cancel
//	orderpadd access status
//	orderpadd access revoke DEVICE-ID|all
//	orderpadd backup NEW-DIRECTORY
//
// ORDERPAD_PRINTER, ORDERPAD_LISTEN, ORDERPAD_NAME and ORDERPAD_DATA stand in for
// the flags of the same names, which win when both are given.
//
// The access and backup commands talk to the running service through a socket
// in the data directory, so only someone on the station itself can use them.
package main

import (
	"errors"
	"flag"
	"fmt"
	"os"
	"strings"
	_ "time/tzdata" // where it runs may carry no zone files
)

// version is set when building.
var version = "dev"

const usage = `usage:
  orderpadd [serve] -printer HOST[:PORT]|sim [-listen ADDR] [-name NAME] [-data DIR]
  orderpadd access mint [-no-print] [-data DIR]
  orderpadd access cancel [-data DIR]
  orderpadd access status [-data DIR]
  orderpadd access revoke [-data DIR] DEVICE-ID|all
  orderpadd backup [-data DIR] NEW-DIRECTORY
  orderpadd version
ORDERPAD_PRINTER, ORDERPAD_LISTEN, ORDERPAD_NAME and ORDERPAD_DATA stand in for flags left out.`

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

// setting reads an environment variable, or returns fallback when it is unset or empty.
func setting(name, fallback string) string {
	if value := os.Getenv(name); value != "" {
		return value
	}
	return fallback
}

// flags returns a flag set with the data directory every command takes.
func flags(name string) (*flag.FlagSet, *string) {
	set := flag.NewFlagSet(name, flag.ContinueOnError)
	return set, set.String("data", setting("ORDERPAD_DATA", "data"), "directory holding the database and certificate")
}

func run(args []string) error {
	command := "serve"
	if len(args) > 0 && !strings.HasPrefix(args[0], "-") {
		command, args = args[0], args[1:]
	}
	switch command {
	case "serve":
		set, data := flags("serve")
		listen := set.String("listen", setting("ORDERPAD_LISTEN", "127.0.0.1:8443"), "address to serve tablets on; never one open to the internet")
		device := set.String("printer", setting("ORDERPAD_PRINTER", ""), "printer as HOST[:PORT], an IP address or a hostname, or sim")
		name := set.String("name", setting("ORDERPAD_NAME", ""), "name that tablets on the same network find the station by; without one it isn't announced")
		if err := set.Parse(args); err != nil {
			return err
		}
		if *device == "" || set.NArg() > 0 {
			// No default: a station must never fall back to a pretend printer.
			return errUsage
		}
		return serve(*data, *listen, *device, *name)
	case "access":
		if len(args) == 0 {
			return errUsage
		}
		return access(args[0], args[1:])
	case "backup":
		set, data := flags("backup")
		if err := set.Parse(args); err != nil {
			return err
		}
		if set.NArg() != 1 {
			return errUsage
		}
		return backup(*data, set.Arg(0))
	case "version":
		fmt.Println(version)
		return nil
	}
	return errUsage
}
