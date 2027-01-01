//go:build !windows && !linux

package main

func asService() (handled bool, err error) { return false, nil }

func elevateMenu() (handled bool, err error) { return false, nil }

func manageService(string, []string) error { return errNotInstalled }

func restartService() error { return errNotInstalled }
