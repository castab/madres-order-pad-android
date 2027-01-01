package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"orderpad/internal/announce"
	"orderpad/internal/auth"
	"orderpad/internal/printer"
	"orderpad/internal/service"
)

const socketName = "admin.sock"

// simulated stands for the pretend printer, in place of an address.
const simulated = "sim"

// options are the settings that a station runs with.
type options struct{ data, listen, printer, name string }

// serve runs the station until stop ends or something fails. Whatever runs it, a
// console or a service manager, a print that has started may finish first.
func serve(stop context.Context, with options, logger *slog.Logger) error {
	data, device := with.data, with.printer
	if err := os.MkdirAll(data, 0o700); err != nil {
		return err
	}

	// The socket doubles as the lock that keeps a second station off this data.
	admin, err := listenAdmin(filepath.Join(data, socketName))
	if err != nil {
		return err
	}
	defer admin.Close()

	clearStaged(data, logger)

	var out printer.Printer
	if device == simulated {
		out = printer.NewSimulated()
		logger.Warn("SIMULATED PRINTER: nothing will be printed")
	} else {
		if device, err = printer.Address(device); err != nil {
			return fmt.Errorf("the printer's address %q can't be used: %w", with.printer, err)
		}
		out = printer.NewNetwork(device)
	}

	owner, err := service.Open(data, version, out, logger)
	if err != nil {
		return err
	}
	defer owner.Close()

	listener, err := net.Listen("tcp", with.listen)
	if err != nil {
		return err
	}
	local := &http.Server{
		Handler: adminHandler(&adminService{
			station: owner.Station, store: owner.Store, codes: owner.Codes, log: logger,
			with: options{data: data, listen: listener.Addr().String(), printer: device, name: with.name},
		}),
		ReadHeaderTimeout: 5 * time.Second,
	}

	failed := make(chan error, 1)
	public := owner.Serve(listener)
	go func() { failed <- local.Serve(admin) }()

	if with.name != "" {
		about := announce.Station{Name: with.name, ID: owner.Identity.ID, Address: listener.Addr().(*net.TCPAddr)}
		defer announce.Start(about, owner.Station.Joinable, logger)()
	}

	devices, err := owner.Store.Devices()
	if err != nil {
		return err
	}
	logger.Info("station ready", "version", version, "listen", listener.Addr().String(), "printer", device,
		"stationCheck", auth.Group(owner.Identity.Check), "pairedDevices", len(devices))
	if len(devices) == 0 {
		logger.Info("no tablet is paired yet; to pair one, run: orderpad-station access mint")
	}

	select {
	case err := <-failed:
		return err
	case err := <-public.Failed:
		return err
	case <-stop.Done():
	}
	// A print that has started is allowed to finish and be recorded.
	deadline, done := context.WithTimeout(context.Background(), 2*time.Minute)
	defer done()
	err = errors.Join(public.Stop(deadline), local.Shutdown(deadline))
	logger.Info("station stopped")
	return err
}

// listenAdmin opens the local socket, replacing one left by a crash.
func listenAdmin(path string) (net.Listener, error) {
	if conn, err := net.DialTimeout("unix", path, time.Second); err == nil {
		conn.Close()
		return nil, errors.New("a station is already running on this data directory")
	}
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	listener, err := net.Listen("unix", path)
	if err != nil {
		return nil, fmt.Errorf("opening %s: %w", path, err)
	}
	if err := os.Chmod(path, 0o600); err != nil {
		listener.Close()
		return nil, err
	}
	return listener, nil
}
