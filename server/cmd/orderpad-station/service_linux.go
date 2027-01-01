package main

import (
	"errors"
	"os/exec"
)

const unit = "orderpad-station"

// asService is for Windows. On Linux a service is an ordinary program.
func asService() (handled bool, err error) { return false, nil }

// elevateMenu is for Windows.
func elevateMenu() (handled bool, err error) { return false, nil }

func manageService(string, []string) error {
	return errors.New("on Linux, install.sh installs, updates and removes the station")
}

// restartService makes the installed service read its settings again.
func restartService() error {
	if exec.Command("systemctl", "is-enabled", "--quiet", unit).Run() != nil {
		return errNotInstalled
	}
	return exec.Command("systemctl", "restart", unit).Run()
}
