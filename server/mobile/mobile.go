// Package mobile is the station for the app on a tablet, which then needs no
// other computer. gomobile turns it into an Android library, so only simple
// types cross its border.
//
// What it offers beyond the HTTPS interface, such as showing a sign-in code, is
// for the tablet's own screen. No other device can ask for it.
package mobile

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
	_ "time/tzdata" // the station can't read Android's zone files

	"orderpad/internal/printer"
	"orderpad/internal/service"
)

// version is set when building.
var version = "dev"

const (
	// finishWithin is how long stopping waits for a print. The longest is given up on sooner.
	finishWithin = 2 * time.Minute
	// leaveWithin is the same for other tablets when sharing ends. A print goes on
	// without them, and they ask later what became of it.
	leaveWithin = 5 * time.Second
)

// running keeps a second station off the same records.
var running sync.Mutex

// USBPrinter is the app's way to a printer on a USB cable.
type USBPrinter interface {
	// Open takes hold of the printer, or returns why it can't in words for staff.
	Open() string
	// Device names the printer.
	Device() string
	// Star reports whether the open printer is a Star, and not an Epson.
	Star() bool
	// Write returns how many bytes were transferred: zero or less when it failed.
	Write(data []byte, timeoutMs int) int
	// Read returns what arrived within the time, or nothing.
	Read(timeoutMs int) []byte
	Close()
}

// Host is a running station.
type Host struct {
	service *service.Service
	own     *service.Endpoint
	address string

	mu     sync.Mutex
	shared *service.Endpoint
	code   string
	expiry *time.Timer
}

// Start runs the station whose records are in directory, with no printer yet. It
// serves this device only.
func Start(directory string) (*Host, error) {
	if !running.TryLock() {
		return nil, errors.New("the station is already running")
	}
	h, err := start(directory)
	if err != nil {
		running.Unlock()
	}
	return h, err
}

func start(directory string) (*Host, error) {
	logger := slog.New(slog.NewTextHandler(os.Stderr, nil))
	owner, err := service.Open(directory, version, printer.None{}, logger)
	if err != nil {
		return nil, err
	}
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		owner.Close()
		return nil, err
	}
	return &Host{service: owner, own: owner.Serve(listener), address: listener.Addr().String()}, nil
}

// Stop ends the station once a print in progress is done.
func (h *Host) Stop() {
	h.StopSharing()
	h.CancelCode()
	ctx, done := context.WithTimeout(context.Background(), finishWithin)
	defer done()
	h.own.Stop(ctx)
	h.service.Close()
	running.Unlock()
}

// Address is where this device reaches the station. It differs each time.
func (h *Host) Address() string { return h.address }

// Check is the station check, which tells this station from any other.
func (h *Host) Check() string { return h.service.Identity.Check }

// Share also serves other devices on the network.
func (h *Host) Share(port int) error {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.shared != nil {
		return nil
	}
	listener, err := net.Listen("tcp", ":"+strconv.Itoa(port))
	if err != nil {
		return err
	}
	h.shared = h.service.Serve(listener)
	return nil
}

// StopSharing leaves other devices without a station. They stay signed in.
func (h *Host) StopSharing() {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.shared == nil {
		return
	}
	ctx, done := context.WithTimeout(context.Background(), leaveWithin)
	defer done()
	h.shared.Stop(ctx)
	h.shared = nil
}

// NewCode makes the sign-in code to show, in place of the one before. It can be
// used once, for the given time.
func (h *Host) NewCode(seconds int) (string, error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.cancelCode()
	code, err := h.service.Codes.Mint()
	if err != nil {
		return "", err
	}
	h.code = code
	h.expiry = time.AfterFunc(time.Duration(seconds)*time.Second, func() { h.service.Codes.Void(code) })
	return code, nil
}

// CodeUnused reports whether the code from NewCode still works.
func (h *Host) CodeUnused() bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.code != "" && h.service.Codes.Unused(h.code)
}

// CancelCode makes the code from NewCode useless.
func (h *Host) CancelCode() {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.cancelCode()
}

func (h *Host) cancelCode() {
	if h.code == "" {
		return
	}
	h.expiry.Stop()
	h.service.Codes.Void(h.code)
	h.code = ""
}

// Devices lists the signed-in tablets, this one included, as JSON.
func (h *Host) Devices() (string, error) {
	devices, err := h.service.Store.Devices()
	if err != nil {
		return "", err
	}
	data, err := json.Marshal(devices)
	return string(data), err
}

// SignOut ends one tablet's sign-in. Its orders stay.
func (h *Host) SignOut(deviceID string) error {
	if deviceID == "all" {
		return errors.New("name one tablet")
	}
	_, err := h.service.Store.Revoke(deviceID, time.Now())
	return err
}

// UseNoPrinter refuses to print until a printer is chosen.
func (h *Host) UseNoPrinter() { h.service.Station.SetPrinter(printer.None{}) }

// UseSimulatedPrinter prints nothing, and says so.
func (h *Host) UseSimulatedPrinter() { h.service.Station.SetPrinter(printer.NewSimulated()) }

// UseUSBPrinter prints on the printer that link reaches.
func (h *Host) UseUSBPrinter(link USBPrinter) { h.service.Station.SetPrinter(printer.NewUSB(link)) }

// UseNetworkPrinter prints on the printer at an IP address or hostname, with a
// port if it isn't 9100.
func (h *Host) UseNetworkPrinter(address string) error {
	address, err := PrinterAddress(address)
	if err != nil {
		return err
	}
	h.service.Station.SetPrinter(printer.NewNetwork(address))
	return nil
}

// PrinterAddress completes an address that someone typed, or says that it can't
// be one.
func PrinterAddress(typed string) (string, error) {
	bad := errors.New("That isn't an IP address or a hostname, such as 192.168.1.50.")
	typed = strings.TrimSpace(typed)
	host, port, err := net.SplitHostPort(typed)
	if err != nil {
		host, port = strings.Trim(typed, "[]"), "9100"
	}
	if n, err := strconv.Atoi(port); err != nil || n < 1 || n > 65535 {
		return "", bad
	}
	if net.ParseIP(host) == nil {
		u, err := url.Parse(fmt.Sprintf("http://%s/", host))
		if err != nil || host == "" || u.Host != host || strings.ContainsAny(host, ":@ ") {
			return "", bad
		}
	}
	return net.JoinHostPort(host, port), nil
}

// PrinterChanged looks at the printer now, after its cable was plugged in or
// out. It never prints.
func (h *Host) PrinterChanged() { h.service.Station.PrinterState() }
