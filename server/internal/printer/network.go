package printer

import (
	"errors"
	"net"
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

// DefaultTiming suits a TM-T88V on a local network.
var DefaultTiming = Timing{
	Connect:      3 * time.Second,
	Write:        10 * time.Second,
	Status:       800 * time.Millisecond,
	Confirm:      15 * time.Second,
	SendDeadline: 90 * time.Second,
	ChunkBytes:   4096,
}

// Network is a raw ESC/POS printer on TCP port 9100. It connects for each
// status check or job and closes afterwards.
type Network struct {
	Address string
	Timing  Timing
}

// NewNetwork returns a printer at host:port.
func NewNetwork(address string) *Network { return &Network{Address: address, Timing: DefaultTiming} }

// Kind is always KindNetwork.
func (n *Network) Kind() Kind { return KindNetwork }

func (n *Network) state(link Link, message string, hardware *ticket.HardwareStatus) State {
	return State{Kind: KindNetwork, Link: link, Message: message, Hardware: hardware, Device: n.Address}
}

func (n *Network) dial() (net.Conn, error) {
	return net.DialTimeout("tcp", n.Address, n.Timing.Connect)
}

const (
	unreachable = "The station can't reach the printer."
	// A TM-T88V with DIP switch 2-1 off (the factory setting) stops reading while
	// its cover is open or its paper is out, so silence usually means one of those.
	silent = "The printer didn't answer. Check that its cover is closed and it has paper."
)

// Check asks the printer for its status.
func (n *Network) Check() State {
	conn, err := n.dial()
	if err != nil {
		return n.state(LinkNotConnected, unreachable, nil)
	}
	defer conn.Close()
	status := n.status(conn)
	if status == nil {
		return n.state(LinkUnavailable, silent, nil)
	}
	message := "Ready."
	if blocker := status.Blocker(); blocker != "" {
		message = blocker
	} else if status.PaperNearEnd {
		message = "Ready. Paper is low."
	}
	return n.state(LinkReady, message, status)
}

// Send transfers one job and waits for the printer to say it processed it.
//
// Evidence for "accepted": every byte was written, and the printer answered
// GS r 1 sent after the job, which it only processes once everything before it
// has been processed.
func (n *Network) Send(job ticket.Job) Result {
	conn, err := n.dial()
	if err != nil {
		return Result{Status: Failed, Code: CodeDisconnected, Message: unreachable + " Nothing was sent."}
	}
	defer conn.Close()

	status := n.status(conn)
	if status == nil {
		// A networked TM-T88V always answers; sending blind would only risk an
		// outcome nobody can know.
		return Result{Status: Failed, Code: CodePrinterError, Message: silent + " Nothing was sent."}
	}
	if blocker := status.Blocker(); blocker != "" {
		return Result{Status: Failed, Code: blockedCode(status), Message: blocker + " Nothing was sent."}
	}

	payload := append(append([]byte{}, ticket.DisableAutoStatus...), ticket.ESCPOS(job)...)
	deadline := time.Now().Add(n.Timing.SendDeadline)
	for offset := 0; offset < len(payload); {
		end := min(offset+n.Timing.ChunkBytes, len(payload))
		// A failed or stalled transfer may have delivered bytes: never replay it.
		if err := n.write(conn, payload[offset:end]); err != nil {
			return Result{Status: Unknown, Code: CodeTransport,
				Message: "The connection failed while sending. The ticket may have printed, fully or partly."}
		}
		offset = end
		if offset < len(payload) && time.Now().After(deadline) {
			return Result{Status: Unknown, Code: CodeTimeout,
				Message: "Sending took too long. Part of the ticket may have printed."}
		}
	}
	return n.confirm(conn, job)
}

func (n *Network) confirm(conn net.Conn, job ticket.Job) Result {
	noAnswer := Result{Status: Unknown, Code: CodeTimeout,
		Message: "The printer did not confirm that it finished. The ticket may have printed, fully or partly."}
	if n.write(conn, ticket.TransmitPaperStatus) != nil {
		return noAnswer
	}
	wait := n.Timing.Confirm + time.Duration(job.EstimatedMM())*10*time.Millisecond
	// GS r replies have bits 4 and 7 clear, unlike real-time status bytes.
	reply, ok := readByte(conn, wait, func(b byte) bool { return b&0x90 == 0 })
	if !ok {
		return noAnswer
	}
	if reply&0x0C != 0 {
		return Result{Status: Unknown, Code: CodePaperOut,
			Message: "The printer ran out of paper. The ticket may be incomplete."}
	}
	return Result{Status: Accepted, Message: "The printer processed the whole job.", Confirmed: true}
}

// status is the printer's answer, or nil when it doesn't answer. Prints nothing.
func (n *Network) status(conn net.Conn) *ticket.HardwareStatus {
	drain(conn)
	if n.write(conn, ticket.DisableAutoStatus) != nil {
		return nil
	}
	var replies [3]byte
	for i, query := range []byte{1, 2, 4} {
		if n.write(conn, ticket.RealtimeStatus(query)) != nil {
			return nil
		}
		reply, ok := readByte(conn, n.Timing.Status, func(byte) bool { return true })
		if !ok {
			return nil
		}
		replies[i] = reply
	}
	return ticket.ParseStatus(replies[0], replies[1], replies[2])
}

func (n *Network) write(conn net.Conn, data []byte) error {
	if err := conn.SetWriteDeadline(time.Now().Add(n.Timing.Write)); err != nil {
		return err
	}
	_, err := conn.Write(data)
	return err
}

// drain discards anything the printer had already sent.
func drain(conn net.Conn) {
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
func readByte(conn net.Conn, timeout time.Duration, accept func(byte) bool) (byte, bool) {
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
