package printer

import (
	"errors"
	"io"
	"os"
	"time"

	"orderpad/internal/ticket"
)

// USBLink is a printer on a USB cable. The program around the station provides
// it, since how to reach one depends on the system.
type USBLink interface {
	// Open takes hold of the printer, or returns why it can't in words for staff.
	Open() (problem string)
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

// USB is an Epson TM-T88V or a Star TSP143IIIU on a USB cable. It is opened for each
// status check or job and closed afterwards.
type USB struct {
	Link   USBLink
	Timing Timing
}

// NewUSB returns the printer that link reaches.
func NewUSB(link USBLink) *USB { return &USB{Link: link, Timing: DefaultTiming} }

// Kind is always KindUSB.
func (u *USB) Kind() Kind { return KindUSB }

// Check asks the printer for its status.
func (u *USB) Check() State {
	if problem := u.Link.Open(); problem != "" {
		return State{Kind: KindUSB, Link: LinkNotConnected, Message: problem, Device: u.Link.Device()}
	}
	defer u.Link.Close()
	link, message, hardware := u.conversation().look()
	return State{Kind: KindUSB, Link: link, Message: message, Hardware: hardware, Device: u.Link.Device()}
}

// Send transfers one job, once.
func (u *USB) Send(job ticket.Job) Result {
	if problem := u.Link.Open(); problem != "" {
		return Result{Status: Failed, Code: CodeDisconnected, Message: problem + " Nothing was sent."}
	}
	defer u.Link.Close()
	return u.conversation().send(job)
}

// conversation is in the language of the printer that is open.
func (u *USB) conversation() interface {
	look() (Link, string, *ticket.HardwareStatus)
	send(ticket.Job) Result
} {
	e := exchange{&usbWire{link: u.Link}, u.Timing}
	if u.Link.Star() {
		return starExchange{e}
	}
	return e
}

var errUSB = errors.New("the USB transfer failed")

// usbRead is the longest one read may wait, so that an unplugged cable is noticed.
const usbRead = 250 * time.Millisecond

// usbPause keeps an unplugged cable from being asked without a break.
const usbPause = 5 * time.Millisecond

// usbWire gives a USBLink the deadlines of a network connection.
type usbWire struct {
	link              USBLink
	received          []byte
	readBy, writtenBy time.Time
}

func (w *usbWire) SetReadDeadline(t time.Time) error  { w.readBy = t; return nil }
func (w *usbWire) SetWriteDeadline(t time.Time) error { w.writtenBy = t; return nil }
func (w *usbWire) Close() error                       { return nil }

func (w *usbWire) Write(data []byte) (int, error) {
	done := 0
	for done < len(data) {
		left := time.Until(w.writtenBy)
		if left <= 0 {
			return done, os.ErrDeadlineExceeded
		}
		// At least 1 ms, as 0 means to wait forever.
		n := w.link.Write(data[done:], int(left.Milliseconds())+1)
		if n <= 0 || n > len(data)-done {
			return done, errUSB
		}
		done += n
	}
	return done, nil
}

// Read keeps what doesn't fit, since USB delivers whole packets.
func (w *usbWire) Read(into []byte) (int, error) {
	if len(into) == 0 {
		return 0, io.ErrShortBuffer
	}
	for len(w.received) == 0 {
		left := time.Until(w.readBy)
		if left <= 0 {
			return 0, os.ErrDeadlineExceeded
		}
		began := time.Now()
		w.received = w.link.Read(int(min(left, usbRead).Milliseconds()) + 1)
		if len(w.received) == 0 && time.Since(began) < usbPause {
			// Unplugged: it says nothing without waiting.
			time.Sleep(usbPause)
		}
	}
	n := copy(into, w.received)
	w.received = w.received[n:]
	return n, nil
}
