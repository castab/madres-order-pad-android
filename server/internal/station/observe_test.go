package station_test

import (
	"context"
	"sync/atomic"
	"testing"
	"time"

	"orderpad/internal/printer"
	"orderpad/internal/station"
)

// asked counts how often the printer is asked, and can keep it thinking.
type asked struct {
	*printer.Simulated
	times   atomic.Int32
	started chan struct{}
	answer  chan struct{}
}

func (a *asked) Check() printer.State {
	a.times.Add(1)
	if a.answer != nil {
		a.started <- struct{}{}
		<-a.answer
	}
	return a.Simulated.Check()
}

func (r *rig) observe(p printer.Printer, every time.Duration) *station.Station {
	r.t.Helper()
	r.station = &station.Station{Store: r.store, Printer: p}
	ctx, stop := context.WithCancel(context.Background())
	stopped := make(chan struct{})
	go func() {
		defer close(stopped)
		r.station.ObservePrinter(ctx, every)
	}()
	r.t.Cleanup(func() { stop(); <-stopped })
	return r.station
}

func (r *rig) sees(looks <-chan struct{}, message string) {
	r.t.Helper()
	timeout := time.After(5 * time.Second)
	for {
		if state, ok := r.station.LastPrinterState(); ok && state.Message == message {
			return
		}
		select {
		case <-looks:
		case <-timeout:
			state, ok := r.station.LastPrinterState()
			r.t.Fatalf("waited for %q, have %+v %v", message, state, ok)
		}
	}
}

func TestThePrinterIsWatchedOnlyForSomeone(t *testing.T) {
	r := newRig(t)
	p := &asked{Simulated: r.printer}
	s := r.observe(p, 10*time.Millisecond)
	time.Sleep(100 * time.Millisecond)
	if _, ok := s.LastPrinterState(); ok || p.times.Load() != 0 {
		t.Fatalf("asked %d times for nobody", p.times.Load())
	}

	looks, stop := s.WatchPrinter()
	r.sees(looks, "Ready (simulated).")
	r.printer.SetMode(printer.ModeCoverOpen)
	r.sees(looks, "The printer cover is open.")

	stop()
	time.Sleep(50 * time.Millisecond) // a look already under way
	before := p.times.Load()
	time.Sleep(100 * time.Millisecond)
	if p.times.Load() != before {
		t.Fatal("still asking after the last one left")
	}
}

func TestATabletsPollLeavesThePrinterAlone(t *testing.T) {
	r := newRig(t)
	p := &asked{Simulated: r.printer}
	s := r.observe(p, time.Hour)
	looks, stop := s.WatchPrinter()
	defer stop()
	r.sees(looks, "Ready (simulated).")

	r.printer.SetMode(printer.ModePaperOut)
	before := p.times.Load()
	view, err := s.State(r.tablet, noon, false)
	if err != nil || view.Printer.Message != "Ready (simulated)." || p.times.Load() != before {
		t.Fatalf("got %+v %v after %d more", view.Printer, err, p.times.Load()-before)
	}
	// Check printer means now, and everyone hears of it.
	view, err = s.State(r.tablet, noon, true)
	if err != nil || view.Printer.Message != "The printer is out of paper." || p.times.Load() != before+1 {
		t.Fatalf("got %+v %v", view.Printer, err)
	}
	r.sees(looks, "The printer is out of paper.")
}

func TestThePrinterIsLookedAtAfterAPrint(t *testing.T) {
	r := newRig(t)
	p := &asked{Simulated: r.printer}
	s := r.observe(p, time.Hour)
	looks, stop := s.WatchPrinter()
	defer stop()
	r.sees(looks, "Ready (simulated).")
	r.printer.SetMode(printer.ModeSlow)
	printed := make(chan error)
	go func() {
		_, err := s.TestPrint(noon, 0)
		printed <- err
	}()
	time.Sleep(100 * time.Millisecond)
	// It ran out during the slip, which is still going.
	r.printer.SetMode(printer.ModePaperOut)
	if state, ok := s.LastPrinterState(); !ok || state.Message != "Ready (simulated)." {
		t.Fatalf("got %+v %v", state, ok)
	}
	if err := <-printed; err != nil {
		t.Fatal(err)
	}
	r.sees(looks, "The printer is out of paper.")
}

func TestAnOrderWaitsForACheckInsteadOfBeingRefused(t *testing.T) {
	r := newRig(t)
	p := &asked{Simulated: r.printer, started: make(chan struct{}, 10), answer: make(chan struct{})}
	r.station = &station.Station{Store: r.store, Printer: p}
	go r.station.PrinterState()
	<-p.started

	printed := make(chan error)
	go func() {
		result, err := r.station.Submit(order_(r.tablet, "draft-1", "attempt-1", 2))
		if err == nil && result.Outcome.Status != printer.Accepted {
			t.Errorf("got %+v", result)
		}
		printed <- err
	}()
	select {
	case err := <-printed:
		t.Fatal("it didn't wait: ", err)
	case <-time.After(100 * time.Millisecond):
	}
	close(p.answer)
	if err := <-printed; err != nil || r.jobs() != 1 {
		t.Fatal(err, r.jobs())
	}
}
