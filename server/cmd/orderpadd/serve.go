package main

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"log"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"orderpad/internal/api"
	"orderpad/internal/auth"
	"orderpad/internal/printer"
	"orderpad/internal/station"
	"orderpad/internal/store"
)

const (
	databaseName = "station.db"
	socketName   = "admin.sock"
)

func serve(data, listen, device, appDir string) error {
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

	identity, err := auth.LoadIdentity(data)
	if err != nil {
		return err
	}
	records, err := store.Open(filepath.Join(data, databaseName))
	if err != nil {
		return err
	}
	defer records.Close()
	if u := records.Upgrade; u.From != u.To {
		logger.Info("database upgraded", "from", u.From, "to", u.To, "backup", u.Backup)
	}

	var out printer.Printer
	var simulated *printer.Simulated
	if device == "sim" {
		simulated = printer.NewSimulated()
		out = simulated
		logger.Warn("SIMULATED PRINTER: nothing will be printed")
	} else {
		if _, _, err := net.SplitHostPort(device); err != nil {
			device = net.JoinHostPort(device, "9100")
		}
		out = printer.NewNetwork(device)
	}

	codes := &auth.Codes{}
	owner := &station.Station{Store: records, Printer: out, Codes: codes, Check: identity.Check, Log: logger}
	interrupted, err := owner.Start()
	if err != nil {
		return err
	}
	if interrupted > 0 {
		logger.Warn("unfinished prints are now unknown; nothing is resent", "count", interrupted)
	}

	observing, stopObserving := context.WithCancel(context.Background())
	defer stopObserving()
	go owner.ObservePrinter(observing, station.CheckEvery)

	server := &api.Server{
		Station: owner, Store: records, Codes: codes, Limiter: &auth.Limiter{},
		Simulated: simulated, Log: logger, Version: version,
	}
	// Tablets can do without an update, so a bad package never stops the station.
	if appDir != "" {
		if app, err := api.LoadApp(appDir); err != nil {
			logger.Warn("no app to hand out to tablets", "dir", appDir, "error", err)
		} else {
			server.App = app
			logger.Info("handing out the app", "versionCode", app.Release.VersionCode, "versionName", app.Release.VersionName)
		}
	}
	public := &http.Server{
		Handler:           server.Handler(),
		TLSConfig:         &tls.Config{Certificates: []tls.Certificate{identity.Certificate}, MinVersion: tls.VersionTLS12},
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		// Longer than the slowest print.
		WriteTimeout:   3 * time.Minute,
		IdleTimeout:    time.Minute,
		MaxHeaderBytes: 8 << 10,
		// Handshake noise from other devices on the Wi-Fi isn't worth the flash.
		ErrorLog: log.New(io.Discard, "", 0),
	}
	public.RegisterOnShutdown(server.CloseStreams)
	listener, err := net.Listen("tcp", listen)
	if err != nil {
		return err
	}
	local := &http.Server{
		Handler:           adminHandler(&adminService{station: owner, store: records, codes: codes, data: data, log: logger}),
		ReadHeaderTimeout: 5 * time.Second,
	}

	failed := make(chan error, 2)
	go func() { failed <- public.ServeTLS(listener, "", "") }()
	go func() { failed <- local.Serve(admin) }()

	devices, err := records.Devices()
	if err != nil {
		return err
	}
	logger.Info("station ready", "version", version, "listen", listener.Addr().String(), "printer", device,
		"stationCheck", auth.Group(identity.Check), "pairedDevices", len(devices))
	if len(devices) == 0 {
		fmt.Fprintln(os.Stderr, "No tablet is paired yet. Run: orderpadd access mint")
	}

	stop, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	select {
	case err := <-failed:
		return err
	case <-stop.Done():
	}
	// A print that has started is allowed to finish and be recorded.
	deadline, done := context.WithTimeout(context.Background(), 2*time.Minute)
	defer done()
	err = errors.Join(public.Shutdown(deadline), local.Shutdown(deadline))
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
