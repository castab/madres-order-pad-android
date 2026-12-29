// Package service puts a station together: its records, key, printer and the
// HTTPS interface. A program runs it, whether that is a service of its own or
// the app on a tablet.
package service

import (
	"context"
	"crypto/tls"
	"errors"
	"io"
	"log"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"orderpad/internal/api"
	"orderpad/internal/auth"
	"orderpad/internal/printer"
	"orderpad/internal/station"
	"orderpad/internal/store"
)

// DatabaseName is the file that holds the records, in a data directory or a backup.
const DatabaseName = "station.db"

// Service is a station that is running. Tablets reach it once Serve is called.
type Service struct {
	Station  *station.Station
	Store    *store.Store
	Codes    *auth.Codes
	Identity auth.Identity

	limiter *auth.Limiter
	log     *slog.Logger
	version string
	stop    context.CancelFunc
	stopped chan struct{}
}

// Open starts the station whose records are in the directory data, creating them
// the first time. The caller makes sure that no other one is using them.
func Open(data, version string, out printer.Printer, logger *slog.Logger) (*Service, error) {
	if err := os.MkdirAll(data, 0o700); err != nil {
		return nil, err
	}
	identity, err := auth.LoadIdentity(data)
	if err != nil {
		return nil, err
	}
	records, err := store.Open(filepath.Join(data, DatabaseName))
	if err != nil {
		return nil, err
	}
	if u := records.Upgrade; u.From != u.To {
		logger.Info("database upgraded", "from", u.From, "to", u.To, "backup", u.Backup)
	}
	codes := &auth.Codes{}
	owner := &station.Station{Store: records, Printer: out, Codes: codes, Check: identity.Check, Log: logger}
	interrupted, err := owner.Start()
	if err != nil {
		records.Close()
		return nil, err
	}
	if interrupted > 0 {
		logger.Warn("unfinished prints are now unknown; nothing is resent", "count", interrupted)
	}
	observing, stop := context.WithCancel(context.Background())
	s := &Service{
		Station: owner, Store: records, Codes: codes, Identity: identity,
		limiter: &auth.Limiter{}, log: logger, version: version, stop: stop, stopped: make(chan struct{}),
	}
	go func() {
		defer close(s.stopped)
		owner.ObservePrinter(observing, station.CheckEvery)
	}()
	return s, nil
}

// Close ends the station. Every Endpoint must have been stopped before.
func (s *Service) Close() error {
	s.stop()
	<-s.stopped
	return s.Store.Close()
}

// Endpoint is one address that the station serves tablets on.
type Endpoint struct {
	server *http.Server
	// Failed gets the error if serving ends other than by Stop.
	Failed <-chan error
}

// Serve answers tablets on listener until the endpoint is stopped.
func (s *Service) Serve(listener net.Listener) *Endpoint {
	tablets := &api.Server{
		Station: s.Station, Store: s.Store, Codes: s.Codes, Limiter: s.limiter, Log: s.log, Version: s.version,
	}
	server := &http.Server{
		Handler:           tablets.Handler(),
		TLSConfig:         &tls.Config{Certificates: []tls.Certificate{s.Identity.Certificate}, MinVersion: tls.VersionTLS12},
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		// Longer than the slowest print.
		WriteTimeout:   3 * time.Minute,
		IdleTimeout:    time.Minute,
		MaxHeaderBytes: 8 << 10,
		// Handshake noise from other devices on the Wi-Fi isn't worth the flash.
		ErrorLog: log.New(io.Discard, "", 0),
	}
	server.RegisterOnShutdown(tablets.CloseStreams)
	failed := make(chan error, 1)
	go func() {
		if err := server.ServeTLS(listener, "", ""); !errors.Is(err, http.ErrServerClosed) {
			failed <- err
		}
	}()
	return &Endpoint{server: server, Failed: failed}
}

// Stop ends the endpoint. A print that has started is allowed to finish, be
// recorded and be answered, until ctx ends.
func (e *Endpoint) Stop(ctx context.Context) error {
	if err := e.server.Shutdown(ctx); err != nil {
		e.server.Close()
		return err
	}
	return nil
}
