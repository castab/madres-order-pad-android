package main

import (
	"bufio"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// menu offers the commands to someone who doesn't know them, until they quit.
// do runs one.
func menu(in io.Reader, out io.Writer, do func(args []string) error) error {
	input := bufio.NewScanner(in)
	ask := func(question string) (string, bool) {
		fmt.Fprint(out, question)
		if !input.Scan() {
			return "", false
		}
		return strings.TrimSpace(input.Text()), true
	}
	for {
		fmt.Fprint(out, `
Order Pad Station

  1  Let a tablet join
  2  Tablets and sign-in codes
  3  Settings
  4  Change the printer
  5  Change the station's name
  6  Back up
  0  Quit

`)
		choice, ok := ask("Choose: ")
		if !ok {
			return input.Err()
		}
		fmt.Fprintln(out)
		var args []string
		switch choice {
		case "0":
			return nil
		case "1":
			args = []string{"access", "mint", "-no-print"}
		case "2":
			args = []string{"access", "status"}
		case "3":
			args = []string{"settings"}
		case "4":
			printer, _ := ask("The printer's IP address or hostname, or sim to print nothing (Enter to leave it): ")
			if printer == "" {
				continue
			}
			args = []string{"settings", "printer", printer}
		case "5":
			name, _ := ask("The name that tablets show, such as Kitchen (Enter to leave it): ")
			if name == "" {
				continue
			}
			args = []string{"settings", "name", name}
		case "6":
			folder := backupFolder(time.Now())
			typed, ok := ask(fmt.Sprintf("A new folder for the copy (Enter for %s): ", folder))
			if !ok {
				return input.Err()
			}
			if typed != "" {
				folder = typed
			}
			args = []string{"backup", "--", folder}
		default:
			fmt.Fprintln(out, "Type one of the numbers.")
			continue
		}
		if err := do(args); err != nil {
			fmt.Fprintln(out, err)
		}
	}
}

func backupFolder(now time.Time) string {
	home, err := os.UserHomeDir()
	if err != nil {
		home = "."
	}
	return filepath.Join(home, "order-pad-backup-"+now.Format("20060102-150405"))
}
