package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"orderpad/internal/announce"
	"orderpad/internal/auth"
	"orderpad/internal/printer"
	"orderpad/internal/service"
)

const socketName = "admin.sock"

func serve(data, listen, device, name string) error {
	logger := slog.New(slog.NewTextHandler(os.Stderr, nil))
	if err := os.MkdirAll(data, 0o700); err != nil {
		return err
	}

	// The socket doubles as the lock that keeps a second station off this data.
	admin, err := listenAdmin(filepath.Join(data, socketName))
	if err != nil {
		return err
	}
	defer admin.Close()

	var out printer.Printer
	if device == "sim" {
		out = printer.NewSimulated()
		logger.Warn("SIMULATED PRINTER: nothing will be printed")
	} else {
		if _, _, err := net.SplitHostPort(device); err != nil {
			device = net.JoinHostPort(device, "9100")
		}
		out = printer.NewNetwork(device)
	}

	owner, err := service.Open(data, version, out, logger)
	if err != nil {
		return err
	}
	defer owner.Close()

	listener, err := net.Listen("tcp", listen)
	if err != nil {
		return err
	}
	local := &http.Server{
		Handler:           adminHandler(&adminService{station: owner.Station, store: owner.Store, codes: owner.Codes, data: data, log: logger}),
		ReadHeaderTimeout: 5 * time.Second,
	}

	failed := make(chan error, 1)
	public := owner.Serve(listener)
	go func() { failed <- local.Serve(admin) }()

	if name != "" {
		about := announce.Station{Name: name, ID: owner.Identity.ID, Address: listener.Addr().(*net.TCPAddr)}
		defer announce.Start(about, owner.Station.Joinable, logger)()
	}

	devices, err := owner.Store.Devices()
	if err != nil {
		return err
	}
	logger.Info("station ready", "version", version, "listen", listener.Addr().String(), "printer", device,
		"stationCheck", auth.Group(owner.Identity.Check), "pairedDevices", len(devices))
	if len(devices) == 0 {
		fmt.Fprintln(os.Stderr, "No tablet is paired yet. Run: orderpadd access mint")
	}

	stop, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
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
