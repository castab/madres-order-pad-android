package printer

import (
	"errors"
	"io"
	"os"
	"time"

	"orderpad/internal/ticket"
)

// Timing bounds each step of a job.
type Timing struct {
	Connect time.Duration
	Write   time.Duration
	Status  time.Duration
	// Confirm is added to 10 ms for each millimetre of paper.
	Confirm      time.Duration
	SendDeadline time.Duration
	ChunkBytes   int
}

// DefaultTiming suits a TM-T88V, on a local network or by USB.
var DefaultTiming = Timing{
	Connect:      3 * time.Second,
	Write:        10 * time.Second,
	Status:       800 * time.Millisecond,
	Confirm:      15 * time.Second,
	SendDeadline: 90 * time.Second,
	ChunkBytes:   4096,
}

// wire carries bytes to and from a printer, until its deadlines. It is a part of
// net.Conn.
type wire interface {
	io.ReadWriteCloser
	SetReadDeadline(time.Time) error
	SetWriteDeadline(time.Time) error
}

// exchange is the ESC/POS conversation, whatever carries it.
type exchange struct {
	wire   wire
	timing Timing
}

// A TM-T88V with DIP switch 2-1 off (the factory setting) stops reading while
// its cover is open or its paper is out, so silence usually means one of those.
const silent = "The printer didn't answer. Check that its cover is closed and it has paper."

// look asks for the printer's status and says what it means.
func (e exchange) look() (Link, string, *ticket.HardwareStatus) {
	status := e.status()
	if status == nil {
		return LinkUnavailable, silent, nil
	}
	message := "Ready."
	if blocker := status.Blocker(); blocker != "" {
		message = blocker
	} else if status.PaperNearEnd {
		message = "Ready. Paper is low."
	}
	return LinkReady, message, status
}

// send transfers one job and waits for the printer to say it processed it.
//
// Evidence for "accepted": every byte was written, and the printer answered
// GS r 1 sent after the job, which it only processes once everything before it
// has been processed.
func (e exchange) send(job ticket.Job) Result {
	status := e.status()
	if status == nil {
		// A TM-T88V always answers; sending blind would only risk an
		// outcome nobody can know.
		return Result{Status: Failed, Code: CodePrinterError, Message: silent + " Nothing was sent."}
	}
	if blocker := status.Blocker(); blocker != "" {
		return Result{Status: Failed, Code: blockedCode(status), Message: blocker + " Nothing was sent."}
	}

	payload := append(append([]byte{}, ticket.DisableAutoStatus...), ticket.ESCPOS(job)...)
	if failure := e.transfer(payload); failure != nil {
		return *failure
	}
	return e.confirm(job)
}

// transfer writes a job once, and returns what to report if that didn't go well.
func (e exchange) transfer(payload []byte) *Result {
	deadline := time.Now().Add(e.timing.SendDeadline)
	for offset := 0; offset < len(payload); {
		end := min(offset+e.timing.ChunkBytes, len(payload))
		// A failed or stalled transfer may have delivered bytes: never replay it.
		if err := e.write(payload[offset:end]); err != nil {
			return &Result{Status: Unknown, Code: CodeTransport,
				Message: "The connection failed while sending. The ticket may have printed, fully or partly."}
		}
		offset = end
		if offset < len(payload) && time.Now().After(deadline) {
			return &Result{Status: Unknown, Code: CodeTimeout,
				Message: "Sending took too long. Part of the ticket may have printed."}
		}
	}
	return nil
}

var notConfirmed = Result{Status: Unknown, Code: CodeTimeout,
	Message: "The printer did not confirm that it finished. The ticket may have printed, fully or partly."}

func (e exchange) confirm(job ticket.Job) Result {
	if e.write(ticket.TransmitPaperStatus) != nil {
		return notConfirmed
	}
	wait := e.timing.Confirm + time.Duration(job.EstimatedMM())*10*time.Millisecond
	// GS r replies have bits 4 and 7 clear, unlike real-time status bytes.
	reply, ok := readByte(e.wire, wait, func(b byte) bool { return b&0x90 == 0 })
	if !ok {
		return notConfirmed
	}
	if reply&0x0C != 0 {
		return Result{Status: Unknown, Code: CodePaperOut,
			Message: "The printer ran out of paper. The ticket may be incomplete."}
	}
	return Result{Status: Accepted, Message: "The printer processed the whole job.", Confirmed: true}
}

// status is the printer's answer, or nil when it doesn't answer. Prints nothing.
func (e exchange) status() *ticket.HardwareStatus {
	drain(e.wire)
	if e.write(ticket.DisableAutoStatus) != nil {
		return nil
	}
	var replies [3]byte
	for i, query := range []byte{1, 2, 4} {
		if e.write(ticket.RealtimeStatus(query)) != nil {
			return nil
		}
		reply, ok := readByte(e.wire, e.timing.Status, func(byte) bool { return true })
		if !ok {
			return nil
		}
		replies[i] = reply
	}
	return ticket.ParseStatus(replies[0], replies[1], replies[2])
}

func (e exchange) write(data []byte) error {
	if err := e.wire.SetWriteDeadline(time.Now().Add(e.timing.Write)); err != nil {
		return err
	}
	_, err := e.wire.Write(data)
	return err
}

// drain discards anything the printer had already sent.
func drain(conn wire) {
	buffer := make([]byte, 64)
	for range 32 {
		_ = conn.SetReadDeadline(time.Now().Add(10 * time.Millisecond))
		if count, err := conn.Read(buffer); count == 0 || err != nil {
			return
		}
	}
}

// readByte returns the first acceptable byte within timeout. Unacceptable ones
// are discarded.
func readByte(conn wire, timeout time.Duration, accept func(byte) bool) (byte, bool) {
	deadline := time.Now().Add(timeout)
	if conn.SetReadDeadline(deadline) != nil {
		return 0, false
	}
	// One byte at a time, so a later reply is never swallowed with this one.
	buffer := make([]byte, 1)
	for {
		count, err := conn.Read(buffer)
		if count > 0 && accept(buffer[0]) {
			return buffer[0], true
		}
		if err != nil && (errors.Is(err, os.ErrDeadlineExceeded) || count == 0) {
			return 0, false
		}
		if time.Now().After(deadline) {
			return 0, false
		}
	}
}
