package main

import (
	"errors"
	"fmt"
	"time"
)

// serviceCommand is for the installers, not for people: see server/deploy.
func serviceCommand(args []string) error {
	if len(args) == 0 {
		return errUsage
	}
	if args[0] == "check" {
		_, err := givenSettings("service check", args[1:])
		return err
	}
	return manageService(args[0], args[1:])
}

// givenSettings reads the settings given as flags, and refuses any that can't be used.
func givenSettings(name string, args []string) (map[string]string, error) {
	c := newCommand(name, keyPrinter, keyName, keyListen)
	if err := c.Parse(args); err != nil {
		return nil, err
	}
	if _, ok := c.given[keyData]; ok || c.NArg() > 0 {
		return nil, errUsage
	}
	for key, value := range c.given {
		checked, err := checkSetting(key, value)
		if err != nil {
			return nil, err
		}
		c.given[key] = checked
	}
	return c.given, nil
}

// waitReady returns once the station whose records are in data answers, or why it doesn't.
func waitReady(data string, patience time.Duration) error {
	deadline := time.Now().Add(patience)
	for {
		err := call(data, "GET", "/status", nil, &statusReply{})
		if err == nil {
			return nil
		}
		if time.Now().After(deadline) {
			return fmt.Errorf("the station didn't start; its log says why (%s): %w", installed.log, err)
		}
		time.Sleep(500 * time.Millisecond)
	}
}

// errNotInstalled means that there is no service to restart.
var errNotInstalled = errors.New("the station isn't installed as a service")
