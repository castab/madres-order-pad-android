package station

import (
	"context"
	"time"

	"orderpad/internal/printer"
)

const (
	// CheckEvery is how long the station leaves the printer alone between checks.
	CheckEvery = 3 * time.Second
	// freshFor is how long an answer stands. A printer that can't be reached takes
	// several seconds to give up on, so this is longer than a check and the wait.
	freshFor = 15 * time.Second
)

// ObservePrinter keeps the printer's state current until ctx ends: every so
// often, and at once when a tablet connects or a print ends. With no tablet
// listening it leaves the printer alone. It never prints.
func (s *Station) ObservePrinter(ctx context.Context, every time.Duration) {
	wake, stop := s.wake.Watch()
	defer stop()
	s.mu.Lock()
	s.observing = true
	s.mu.Unlock()
	for {
		if s.observers.Watched() {
			s.PrinterState()
		}
		select {
		case <-ctx.Done():
			return
		case <-wake:
		case <-time.After(every):
		}
	}
}

// WatchPrinter reports each later look at the printer until stop is called, and
// asks for one now.
func (s *Station) WatchPrinter() (looks <-chan struct{}, stop func()) {
	looks, stop = s.observers.Watch()
	s.wake.Changed()
	return looks, stop
}

// LastPrinterState is what the station knows without asking the printer. ok is
// false when that is nothing, or too old to go by.
func (s *Station) LastPrinterState() (state printer.State, ok bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	// The printer isn't asked during a print, however long that takes.
	known := !s.lastAt.IsZero() && (s.busy.Load() || time.Since(s.lastAt) < freshFor)
	return s.last, s.observing && known
}

// PrinterState asks the printer, or reports the last answer while it is busy
// printing. It never prints.
func (s *Station) PrinterState() (state printer.State, printing bool) {
	if !s.busy.Load() {
		s.device.Lock()
		defer s.device.Unlock()
		// A print that is waiting for its turn goes first.
		if !s.busy.Load() {
			return s.check(), false
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.last, true
}

// check must be called with device held.
func (s *Station) check() printer.State {
	state := s.Printer.Check()
	s.mu.Lock()
	differs := state.Link != s.last.Link || state.Message != s.last.Message
	s.last, s.lastAt = state, time.Now()
	s.mu.Unlock()
	if differs && s.Log != nil {
		s.Log.Info("printer", "link", state.Link, "message", state.Message)
	}
	s.observers.Changed()
	return state
}

// tryPrinting takes the printer for one print, or reports that another has it. A
// check in progress is waited for; it is short, and no reason to refuse an order.
func (s *Station) tryPrinting() (done func(), ok bool) {
	if !s.printing.TryLock() {
		return nil, false
	}
	return s.takeDevice(), true
}

// takeDevice must be called with printing held, which done releases.
func (s *Station) takeDevice() (done func()) {
	s.busy.Store(true)
	s.device.Lock()
	return func() {
		s.busy.Store(false)
		s.device.Unlock()
		s.printing.Unlock()
		// The print may have used up the paper.
		s.wake.Changed()
	}
}
