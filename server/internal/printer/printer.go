// Package printer sends jobs to the receipt printer. Every send ends in exactly
// one of three outcomes, and nothing is ever retried or resent.
package printer

import (
	"encoding/json"

	"orderpad/internal/ticket"
)

// Kind says whether paper is really involved.
type Kind string

const (
	KindNetwork   Kind = "NETWORK"
	KindSimulated Kind = "SIMULATED"
	KindUSB       Kind = "USB"
	KindNone      Kind = "NONE"
)

// MarshalJSON tells tablets only the kinds that the first apps knew, as those
// can't read an answer that has another. The rest are null: not said.
func (k Kind) MarshalJSON() ([]byte, error) {
	if k == KindNetwork || k == KindSimulated {
		return json.Marshal(string(k))
	}
	return []byte("null"), nil
}

// Link is how well the station can reach the printer.
type Link string

const (
	LinkReady        Link = "READY"
	LinkNotConnected Link = "NOT_CONNECTED"
	LinkUnavailable  Link = "UNAVAILABLE"
)

// State is the last answer from the printer.
type State struct {
	Kind    Kind   `json:"kind"`
	Link    Link   `json:"link"`
	Message string `json:"message"`
	// Hardware is nil when the printer couldn't be asked; unknown stays unknown.
	Hardware *ticket.HardwareStatus `json:"hardware"`
	Device   string                 `json:"device"`
}

// Blocker is why an order can't be sent now, or "" when it may be tried.
func (s State) Blocker() string {
	if s.Link != LinkReady {
		return s.Message
	}
	if s.Hardware != nil {
		return s.Hardware.Blocker()
	}
	return ""
}

// Status is the outcome of one send.
type Status string

const (
	// Accepted is positive completion: the printer processed the whole job.
	// That is still not proof of what is on the paper.
	Accepted Status = "accepted"
	// Failed means it is certain that no print data was submitted.
	Failed Status = "failed"
	// Unknown means some or all of the job may have printed.
	Unknown Status = "unknown"
)

// Failure codes.
const (
	CodeDisconnected = "DISCONNECTED"
	CodeCoverOpen    = "COVER_OPEN"
	CodePaperOut     = "PAPER_OUT"
	CodePrinterBusy  = "PRINTER_BUSY"
	CodePrinterError = "PRINTER_ERROR"
	CodeTransport    = "TRANSPORT"
	CodeTimeout      = "TIMEOUT"
	CodeSimulated    = "SIMULATED"
	CodeInterrupted  = "INTERRUPTED"
)

// Result is what became of one job.
type Result struct {
	Status  Status `json:"status"`
	Code    string `json:"code"`
	Message string `json:"message"`
	// Confirmed means the printer answered after processing the job.
	Confirmed bool `json:"confirmed"`
	// Simulated means no paper was involved.
	Simulated bool `json:"simulated"`
}

// Printer is one physical or explicitly simulated receipt printer. Callers must
// not use it from two goroutines at once.
type Printer interface {
	Kind() Kind
	// Check probes the printer. It never prints.
	Check() State
	// Send sends one job, once.
	Send(job ticket.Job) Result
}

func blockedCode(status *ticket.HardwareStatus) string {
	switch {
	case status.CoverOpen:
		return CodeCoverOpen
	case status.PaperOut:
		return CodePaperOut
	}
	return CodePrinterError
}
