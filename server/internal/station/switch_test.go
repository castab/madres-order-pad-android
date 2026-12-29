package station_test

import (
	"testing"
	"time"

	"orderpad/internal/printer"
)

func TestWithoutAPrinterNoNumberIsUsed(t *testing.T) {
	r := newRig(t)
	r.station.SetPrinter(printer.None{})
	_, err := r.station.Submit(order_(r.tablet, "d1", "a1", 2))
	refused(t, err, "No printer is chosen. Choose one in Order tools. Nothing changed.")
	r.station.SetPrinter(r.printer)
	if printed := r.submit("d1", "a1"); printed.Ticket.Number != 1 || printed.Outcome.Status != printer.Accepted {
		t.Fatalf("got %+v", printed)
	}
}

func TestSwitchingWaitsForThePrintInProgress(t *testing.T) {
	r := newRig(t)
	r.printer.SetMode(printer.ModeSlow)
	done := make(chan printer.Status, 1)
	go func() {
		printed, _ := r.station.Submit(order_(r.tablet, "d1", "a1", 2))
		done <- printed.Outcome.Status
	}()
	for { // until the print has the printer
		if _, printing := r.station.PrinterState(); printing {
			break
		}
		time.Sleep(time.Millisecond)
	}
	r.station.SetPrinter(printer.None{})
	select {
	case status := <-done:
		if status != printer.Accepted || r.jobs() != 1 {
			t.Fatalf("got %q with %d jobs", status, r.jobs())
		}
	case <-time.After(time.Second):
		t.Fatal("switched before the print was done")
	}
	if r.station.Simulated() != nil {
		t.Error("still simulated")
	}
	if state, _ := r.station.PrinterState(); state.Link != printer.LinkNotConnected {
		t.Errorf("got %+v", state)
	}
}
