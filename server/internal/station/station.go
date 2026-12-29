// Package station is the one owner of the durable records and the printer. It
// is a port of the printing half of the Android app's Station: only submit,
// reprint, the test slip and code slips ever send anything, and nothing is sent
// twice.
package station

import (
	"errors"
	"log/slog"
	"sync"
	"sync/atomic"
	"time"

	"orderpad/internal/auth"
	"orderpad/internal/notify"
	"orderpad/internal/order"
	"orderpad/internal/printer"
	"orderpad/internal/store"
	"orderpad/internal/ticket"
)

const (
	busyPrinting = "A print is still in progress."
	resultUnsure = "The print result couldn't be saved. Check the printer. Nothing will be sent again."
	transport    = "The printer connection failed. The ticket may have printed."
)

// ErrResultUnsaved means a finished print still couldn't be recorded.
var ErrResultUnsaved = errors.New(resultUnsure)

// Station coordinates printing. Requests arrive concurrently; the printer is
// used by one of them at a time.
type Station struct {
	Store *store.Store
	// Printer is set before Start; SetPrinter changes it afterwards.
	Printer printer.Printer
	Codes   *auth.Codes
	// Check is the station check printed on code slips.
	Check string
	// Now is the station's own clock, used only for records it keeps for itself.
	Now func() time.Time

	// Log, if set, hears when the printer's state changes.
	Log *slog.Logger

	// printing is held for the whole of one print, and busy says that it is.
	printing sync.Mutex
	busy     atomic.Bool
	// device is held for one use of the printer: a print, or a check between them.
	device sync.Mutex
	// observers hear of each look at the printer; wake asks for one.
	observers, wake notify.Hub

	mu        sync.Mutex
	observing bool
	last      printer.State
	lastAt    time.Time
	unsaved   map[string]printer.Result
}

func (s *Station) now() time.Time {
	if s.Now != nil {
		return s.Now()
	}
	return time.Now()
}

// Start must run before requests are served: unfinished attempts become
// unknown, and nothing is resent.
func (s *Station) Start() (interrupted int64, err error) {
	s.last = unchecked(s.Printer)
	return s.Store.Recover(s.now())
}

func unchecked(p printer.Printer) printer.State {
	return printer.State{Kind: p.Kind(), Link: printer.LinkUnavailable, Message: "The printer hasn't been checked yet."}
}

// SetPrinter changes to another printer. It waits for a print in progress, which
// is finished and recorded on the printer it began on.
func (s *Station) SetPrinter(p printer.Printer) {
	s.printing.Lock()
	defer s.takeDevice()()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Printer = p
	s.last, s.lastAt = unchecked(p), time.Time{}
}

// Simulated is the printer when it is a simulated one, and otherwise nil.
func (s *Station) Simulated() *printer.Simulated {
	s.mu.Lock()
	defer s.mu.Unlock()
	simulated, _ := s.Printer.(*printer.Simulated)
	return simulated
}

// ready must be called with device held.
func (s *Station) ready() error {
	if blocker := s.check().Blocker(); blocker != "" {
		return order.Refuse("%s Nothing changed.", blocker)
	}
	return nil
}

// Flush retries results that couldn't be saved. The printer is never involved.
func (s *Station) Flush() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	for attemptID, r := range s.unsaved {
		if err := s.Store.Finish(attemptID, r.Status, r.Code, r.Message, s.now()); err != nil {
			return ErrResultUnsaved
		}
		delete(s.unsaved, attemptID)
	}
	return nil
}

// Printed is what became of a print request.
type Printed struct {
	Ticket  order.Ticket   `json:"ticket"`
	Attempt store.Attempt  `json:"attempt"`
	Outcome printer.Result `json:"outcome"`
	// Replay means this request had been handled already and sent nothing now.
	Replay bool `json:"replay"`
	// Problem is set when the result is known but couldn't be saved.
	Problem string `json:"problem,omitempty"`
}

// stored describes an attempt from the records alone.
func stored(t order.Ticket, a store.Attempt) Printed {
	out := Printed{Ticket: t, Attempt: a, Replay: true}
	if a.Status != nil {
		out.Outcome.Status = *a.Status
		out.Outcome.Confirmed = *a.Status == printer.Accepted
	}
	if a.Code != nil {
		out.Outcome.Code = *a.Code
		out.Outcome.Simulated = *a.Code == printer.CodeSimulated
	}
	if a.Message != nil {
		out.Outcome.Message = *a.Message
	}
	return out
}

func replayed(saved *store.Saved, attemptID string) Printed {
	attempt := saved.Attempts[len(saved.Attempts)-1]
	for _, a := range saved.Attempts {
		if a.ID == attemptID {
			attempt = a
		}
	}
	return stored(saved.Ticket, attempt)
}

// Submit saves the order as a numbered ticket and sends it once. Repeating a
// request returns what happened the first time.
func (s *Station) Submit(o store.NewOrder) (Printed, error) {
	if err := s.Flush(); err != nil {
		return Printed{}, err
	}
	if saved, err := s.Store.Replay(o); err != nil || saved != nil {
		if err != nil {
			return Printed{}, err
		}
		return replayed(saved, o.AttemptID), nil
	}
	done, ok := s.tryPrinting()
	if !ok {
		return Printed{}, order.Refuse(busyPrinting)
	}
	defer done()
	// Refuse an unprintable order before involving the printer.
	if _, err := s.draftTicket(o.CustomerName, o.Plates, o.Now, o.ZoneID, o.UTCOffset); err != nil {
		return Printed{}, err
	}
	if err := s.ready(); err != nil {
		return Printed{}, err
	}
	o.Printer = s.Printer.Kind()
	pending, err := s.Store.Submit(o)
	if err != nil {
		return Printed{}, err
	}
	return s.send(o.DeviceID, pending)
}

// Reprint is a new attempt for a saved order: same number, ticket and labels.
func (s *Station) Reprint(deviceID, ticketID, attemptID string, checked, customerCopy bool) (Printed, error) {
	if err := s.Flush(); err != nil {
		return Printed{}, err
	}
	a, t, err := s.Store.AttemptByID(deviceID, attemptID)
	if err != nil {
		return Printed{}, err
	}
	if a != nil {
		return stored(*t, *a), nil
	}
	done, ok := s.tryPrinting()
	if !ok {
		return Printed{}, order.Refuse(busyPrinting)
	}
	defer done()
	if err := s.ready(); err != nil {
		return Printed{}, err
	}
	pending, err := s.Store.Reprint(deviceID, ticketID, attemptID, checked, customerCopy, s.Printer.Kind(), s.now())
	if err != nil {
		return Printed{}, err
	}
	return s.send(deviceID, pending)
}

// send must be called with printing held.
func (s *Station) send(deviceID string, pending store.Pending) (Printed, error) {
	var result printer.Result
	claimed, err := s.Store.Claim(pending.AttemptID, s.now())
	switch {
	case err != nil:
		result = printer.Result{Status: printer.Failed, Code: printer.CodeTransport,
			Message: "Saving failed, so nothing was sent."}
	case !claimed:
		a, t, err := s.Store.AttemptByID(deviceID, pending.AttemptID)
		if err != nil || a == nil {
			return Printed{}, err
		}
		return stored(*t, *a), nil
	default:
		result = s.transmit(ticket.Order(pending.Ticket, pending.Reprint, pending.CustomerCopy))
	}

	out := Printed{Ticket: pending.Ticket, Outcome: result}
	if err := s.Store.Finish(pending.AttemptID, result.Status, result.Code, result.Message, s.now()); err != nil {
		s.mu.Lock()
		if s.unsaved == nil {
			s.unsaved = map[string]printer.Result{}
		}
		s.unsaved[pending.AttemptID] = result
		s.mu.Unlock()
		out.Problem = resultUnsure
	}
	// The outcome stands even if it can't be read back.
	if a, _, err := s.Store.AttemptByID(deviceID, pending.AttemptID); err == nil && a != nil {
		out.Attempt = *a
	}
	return out, nil
}

func (s *Station) transmit(job ticket.Job) (result printer.Result) {
	defer func() {
		if recover() != nil {
			result = printer.Result{Status: printer.Unknown, Code: printer.CodeTransport, Message: transport}
		}
	}()
	return s.Printer.Send(job)
}

// TestPrint prints a slip marked "do not prepare": no number, tally or
// last-order change.
func (s *Station) TestPrint(now time.Time, utcOffsetSeconds int) (printer.Result, error) {
	done, ok := s.tryPrinting()
	if !ok {
		return printer.Result{}, order.Refuse(busyPrinting)
	}
	defer done()
	if err := s.ready(); err != nil {
		return printer.Result{}, err
	}
	return s.transmit(ticket.TestSlip(now.UnixMilli(), utcOffsetSeconds)), nil
}

// PrintCodes mints sign-in codes and prints one slip each. A code whose slip
// didn't print is voided; its value is never returned.
func (s *Station) PrintCodes(count int) (printed int, err error) {
	done, ok := s.tryPrinting()
	if !ok {
		return 0, order.Refuse(busyPrinting)
	}
	defer done()
	if err := s.ready(); err != nil {
		return 0, err
	}
	codes, err := s.Codes.Mint(count)
	if err != nil {
		return 0, order.Refuse("No codes were made: %s.", err)
	}
	return s.printCodes(codes)
}

// PrintMinted prints slips for codes already minted on the station.
func (s *Station) PrintMinted(codes []string) (printed int, err error) {
	s.printing.Lock()
	defer s.takeDevice()()
	if err := s.ready(); err != nil {
		return 0, err
	}
	return s.printCodes(codes)
}

func (s *Station) printCodes(codes []string) (int, error) {
	for i, code := range codes {
		result := s.transmit(ticket.CodeSlip(auth.Group(code), auth.Group(s.Check)))
		if result.Status != printer.Accepted {
			for _, unprinted := range codes[i:] {
				s.Codes.Void(unprinted)
			}
			return i, order.Refuse("Only %d of %d code slips printed. %s", i, len(codes), result.Message)
		}
	}
	return len(codes), nil
}

// draftTicket lays out an order that isn't saved.
func (s *Station) draftTicket(name *string, plates []order.Plate, now time.Time, zone string, offset int) (order.Ticket, error) {
	menu, err := s.Store.Menu()
	if err != nil {
		return order.Ticket{}, err
	}
	printable, err := order.PrintablePlates(plates, menu)
	if err != nil {
		return order.Ticket{}, err
	}
	next, err := s.Store.NextNumber()
	if err != nil {
		return order.Ticket{}, err
	}
	t := order.Ticket{
		Schema: order.TicketSchema, ID: "00000000-0000-0000-0000-000000000000", Number: next,
		CreatedAtMillis: now.UnixMilli(), ZoneID: zone, UTCOffsetSeconds: offset,
		CustomerName: name, Plates: printable,
	}
	return t, ticket.RequirePrintable(t)
}

// Preview is the paper an unsaved order would print. The station keeps nothing.
func (s *Station) Preview(name *string, plates []order.Plate, customerCopy bool,
	now time.Time, zone string, offset int) (ticket.Job, error) {
	t, err := s.draftTicket(name, plates, now, zone, offset)
	if err != nil {
		return ticket.Job{}, err
	}
	return ticket.Order(t, false, customerCopy), nil
}

// Paper is what one of the tablet's saved orders would print.
func (s *Station) Paper(deviceID, ticketID string, reprint, customerCopy bool) (ticket.Job, error) {
	t, err := s.Store.Ticket(deviceID, ticketID)
	if err != nil {
		return ticket.Job{}, err
	}
	return ticket.Order(t, reprint, customerCopy), nil
}

// recentOrders is how far back a tablet can look up and reprint its orders.
const recentOrders = 50

// Recent lists the tablet's own latest orders, newest first.
func (s *Station) Recent(deviceID string) ([]store.Saved, error) {
	// State reports a result that still can't be saved; the list is useful anyway.
	_ = s.Flush()
	return s.Store.Recent(deviceID, recentOrders)
}

// View is everything one tablet shows.
type View struct {
	store.Snapshot
	Printer  printer.State `json:"printer"`
	Printing bool          `json:"printing"`
	Problem  string        `json:"problem,omitempty"`
}

// State reads the tablet's view. since is the start of its business day. The
// printer is asked only if the tablet wants it checked, or if the station hasn't
// kept up with it.
func (s *Station) State(deviceID string, since time.Time, checkPrinter bool) (View, error) {
	problem := ""
	if err := s.Flush(); err != nil {
		problem = err.Error()
	}
	state, known := s.LastPrinterState()
	printing := s.busy.Load()
	if checkPrinter || !known {
		state, printing = s.PrinterState()
	}
	snapshot, err := s.Store.Snapshot(deviceID, since)
	if err != nil {
		return View{}, err
	}
	return View{Snapshot: snapshot, Printer: state, Printing: printing, Problem: problem}, nil
}
