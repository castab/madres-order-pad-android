package printer

import (
	"sync"
	"time"

	"orderpad/internal/ticket"
)

// Mode is a failure to rehearse, offered only by the simulated printer.
type Mode string

const (
	ModeReady           Mode = "READY"
	ModePaperLow        Mode = "PAPER_LOW"
	ModePaperOut        Mode = "PAPER_OUT"
	ModeCoverOpen       Mode = "COVER_OPEN"
	ModeDisconnected    Mode = "DISCONNECTED"
	ModeFailsBeforeSend Mode = "FAILS_BEFORE_SEND"
	ModeDiesMidSend     Mode = "DIES_MID_SEND"
	ModeSlow            Mode = "SLOW"
)

// Valid reports whether m is a known mode.
func (m Mode) Valid() bool {
	switch m {
	case ModeReady, ModePaperLow, ModePaperOut, ModeCoverOpen, ModeDisconnected,
		ModeFailsBeforeSend, ModeDiesMidSend, ModeSlow:
		return true
	}
	return false
}

// Simulated stands in for a printer in development and tests. Every accepted
// result is marked simulated, so it can never read as a real print.
type Simulated struct {
	// Delay is how long a normal send takes; Slow is used in ModeSlow.
	Delay, Slow time.Duration

	mu   sync.Mutex
	mode Mode
	jobs []ticket.Job
}

// NewSimulated returns a ready simulated printer.
func NewSimulated() *Simulated {
	return &Simulated{Delay: 300 * time.Millisecond, Slow: 8 * time.Second, mode: ModeReady}
}

// Kind is always KindSimulated.
func (s *Simulated) Kind() Kind { return KindSimulated }

// Mode is the failure being rehearsed.
func (s *Simulated) Mode() Mode {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.mode
}

// SetMode chooses the failure to rehearse.
func (s *Simulated) SetMode(mode Mode) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.mode = mode
}

// Jobs is every job that reached the "printer", oldest first.
func (s *Simulated) Jobs() []ticket.Job {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]ticket.Job(nil), s.jobs...)
}

// Check reports the rehearsed state.
func (s *Simulated) Check() State {
	ok := ticket.HardwareStatus{Online: true}
	state := func(message string, hardware ticket.HardwareStatus) State {
		return State{Kind: KindSimulated, Link: LinkReady, Message: message, Hardware: &hardware, Device: "Simulated TM-T88V"}
	}
	switch s.Mode() {
	case ModeDisconnected:
		return State{Kind: KindSimulated, Link: LinkNotConnected, Message: "No printer found (simulated)."}
	case ModePaperOut:
		ok.PaperOut = true
		return state("The printer is out of paper.", ok)
	case ModeCoverOpen:
		ok.CoverOpen = true
		return state("The printer cover is open.", ok)
	case ModePaperLow:
		ok.PaperNearEnd = true
		return state("Ready. Paper is low.", ok)
	}
	return state("Ready (simulated).", ok)
}

// Send pretends to print.
func (s *Simulated) Send(job ticket.Job) Result {
	mode := s.Mode()
	blocked := map[Mode]Result{
		ModePaperOut:        {Code: CodePaperOut, Message: "The printer is out of paper."},
		ModeCoverOpen:       {Code: CodeCoverOpen, Message: "The printer cover is open."},
		ModeDisconnected:    {Code: CodeDisconnected, Message: "No printer found."},
		ModeFailsBeforeSend: {Code: CodePrinterBusy, Message: "Simulated failure before sending."},
	}
	if result, ok := blocked[mode]; ok {
		result.Status = Failed
		result.Message += " Nothing was sent."
		return result
	}
	if mode == ModeSlow {
		time.Sleep(s.Slow)
	} else {
		time.Sleep(s.Delay)
	}
	s.mu.Lock()
	s.jobs = append(s.jobs, job)
	s.mu.Unlock()
	if mode == ModeDiesMidSend {
		return Result{Status: Unknown, Code: CodeTransport,
			Message: "Simulated break while sending. A ticket may have printed."}
	}
	return Result{Status: Accepted, Code: CodeSimulated, Message: "Simulated print. Nothing is on paper.",
		Confirmed: true, Simulated: true}
}
