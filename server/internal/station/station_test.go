package station_test

import (
	"database/sql"
	"errors"
	"fmt"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"orderpad/internal/auth"
	"orderpad/internal/order"
	"orderpad/internal/printer"
	"orderpad/internal/station"
	"orderpad/internal/store"
)

var noon = time.Date(2026, 12, 20, 18, 0, 0, 0, time.UTC)

type rig struct {
	t       *testing.T
	path    string
	store   *store.Store
	printer *printer.Simulated
	station *station.Station
	tablet  string
}

func newRig(t *testing.T) *rig {
	t.Helper()
	r := &rig{t: t, path: filepath.Join(t.TempDir(), "station.db"), printer: printer.NewSimulated()}
	r.printer.Delay, r.printer.Slow = 0, 300*time.Millisecond
	r.open()
	r.tablet = r.device("tablet")
	return r
}

// open starts the station, as after a reboot when called again.
func (r *rig) open() {
	r.t.Helper()
	s, err := store.Open(r.path)
	if err != nil {
		r.t.Fatal(err)
	}
	r.t.Cleanup(func() { s.Close() })
	r.store = s
	r.station = &station.Station{Store: s, Printer: r.printer, Codes: &auth.Codes{}, Check: "ABCDEFGH"}
	if _, err := r.station.Start(); err != nil {
		r.t.Fatal(err)
	}
}

func (r *rig) device(name string) string {
	r.t.Helper()
	id, err := r.store.AddDevice(name, auth.TokenHash(auth.NewToken()), noon)
	if err != nil {
		r.t.Fatal(err)
	}
	return id
}

func order_(device, draft, attempt string, tacos int) store.NewOrder {
	return store.NewOrder{
		DeviceID: device, DraftID: draft, AttemptID: attempt, ContentHash: []byte{byte(tacos)},
		Plates: []order.Plate{{ID: 3, Lines: []order.TacoLine{{Protein: "Asada", Quantity: tacos}}}},
		Now:    noon,
		ZoneID: "America/Chicago", UTCOffset: -6 * 3600,
	}
}

func (r *rig) submit(draft, attempt string) station.Printed {
	r.t.Helper()
	printed, err := r.station.Submit(order_(r.tablet, draft, attempt, 2))
	if err != nil {
		r.t.Fatal(err)
	}
	return printed
}

func (r *rig) view(device string) station.View {
	r.t.Helper()
	view, err := r.station.State(device, noon.Add(-time.Hour), false)
	if err != nil {
		r.t.Fatal(err)
	}
	return view
}

func (r *rig) jobs() int { return len(r.printer.Jobs()) }

func refused(t *testing.T, err error, want string) {
	t.Helper()
	var rule *order.RuleViolation
	if !errors.As(err, &rule) || !strings.Contains(rule.Message, want) {
		t.Fatalf("want a refusal saying %q, got %v", want, err)
	}
}

func TestARepeatedRequestNeverPrintsTwice(t *testing.T) {
	r := newRig(t)
	first := r.submit("draft-1", "attempt-1")
	if first.Outcome.Status != printer.Accepted || first.Ticket.Number != 1 || first.Replay {
		t.Fatalf("got %+v", first)
	}
	for _, attempt := range []string{"attempt-1", "attempt-2"} {
		again := r.submit("draft-1", attempt)
		if !again.Replay || again.Ticket.ID != first.Ticket.ID || again.Outcome.Status != printer.Accepted {
			t.Fatalf("got %+v", again)
		}
	}
	// The same draft ID carrying something else is not the same order.
	_, err := r.station.Submit(order_(r.tablet, "draft-1", "attempt-3", 5))
	refused(t, err, "already saved differently")
	_, err = r.station.Submit(order_(r.device("other"), "draft-1", "attempt-4", 2))
	refused(t, err, "already saved differently")
	if r.jobs() != 1 || r.view(r.tablet).NextNumber != 2 {
		t.Fatalf("%d jobs, next number %d", r.jobs(), r.view(r.tablet).NextNumber)
	}
}

func TestABlockedPrinterChangesNothing(t *testing.T) {
	r := newRig(t)
	r.printer.SetMode(printer.ModePaperOut)
	_, err := r.station.Submit(order_(r.tablet, "draft-1", "attempt-1", 2))
	refused(t, err, "The printer is out of paper. Nothing changed.")
	view := r.view(r.tablet)
	if view.NextNumber != 1 || view.LastTicket != nil || r.jobs() != 0 {
		t.Fatalf("got %+v", view.Snapshot)
	}
}

func TestAFailedSendCanBeReprintedUnderTheSameNumber(t *testing.T) {
	r := newRig(t)
	r.printer.SetMode(printer.ModeFailsBeforeSend)
	first := r.submit("draft-1", "attempt-1")
	if first.Outcome.Status != printer.Failed || r.jobs() != 0 {
		t.Fatalf("got %+v", first)
	}
	r.printer.SetMode(printer.ModeReady)
	// Pressing Print again only reports the failure: reprinting is explicit.
	if again := r.submit("draft-1", "attempt-2"); again.Outcome.Status != printer.Failed || r.jobs() != 0 {
		t.Fatalf("got %+v", again)
	}
	reprint, err := r.station.Reprint(r.tablet, first.Ticket.ID, "attempt-3", false, true)
	if err != nil {
		t.Fatal(err)
	}
	if reprint.Outcome.Status != printer.Accepted || reprint.Ticket.Number != 1 || !reprint.Attempt.Reprint || r.jobs() != 1 {
		t.Fatalf("got %+v", reprint)
	}
	// The same reprint request again sends nothing.
	again, err := r.station.Reprint(r.tablet, first.Ticket.ID, "attempt-3", false, true)
	if err != nil || !again.Replay || r.jobs() != 1 {
		t.Fatalf("got %+v, %v", again, err)
	}
	_, err = r.station.Reprint(r.device("other"), first.Ticket.ID, "attempt-4", false, false)
	refused(t, err, "no longer saved")
}

func TestAnUnknownOutcomeBlocksUntilChecked(t *testing.T) {
	r := newRig(t)
	r.printer.SetMode(printer.ModeDiesMidSend)
	first := r.submit("draft-1", "attempt-1")
	if first.Outcome.Status != printer.Unknown || !first.Attempt.Unresolved() {
		t.Fatalf("got %+v", first)
	}
	r.printer.SetMode(printer.ModeReady)
	_, err := r.station.Submit(order_(r.tablet, "draft-2", "attempt-2", 2))
	refused(t, err, "Check the printed output first.")
	_, err = r.station.Reprint(r.tablet, first.Ticket.ID, "attempt-3", false, false)
	refused(t, err, "Check the printed output first.")
	refused(t, r.store.ResetNumbers(r.tablet), "Check the printed output first.")
	refused(t, r.store.ResetTally(r.tablet, noon), "Check the printed output first.")
	refused(t, r.store.Acknowledge(r.tablet, "attempt-1", false, noon), "Check the printed output first.")
	if err := r.store.Acknowledge(r.tablet, "attempt-1", true, noon); err != nil {
		t.Fatal(err)
	}
	if second := r.submit("draft-2", "attempt-4"); second.Ticket.Number != 2 {
		t.Fatalf("got %+v", second)
	}
}

func TestARestartMakesAnUnfinishedAttemptUnknown(t *testing.T) {
	r := newRig(t)
	// Saved and claimed, then the power went.
	request := order_(r.tablet, "draft-1", "attempt-1", 2)
	request.Printer = printer.KindSimulated
	if _, err := r.store.Submit(request); err != nil {
		t.Fatal(err)
	}
	if claimed, err := r.store.Claim("attempt-1", noon); !claimed || err != nil {
		t.Fatal(claimed, err)
	}
	if claimed, _ := r.store.Claim("attempt-1", noon); claimed {
		t.Fatal("claimed twice")
	}
	r.open()
	view := r.view(r.tablet)
	if view.LatestAttempt == nil || *view.LatestAttempt.Status != printer.Unknown || r.jobs() != 0 {
		t.Fatalf("got %+v", view.LatestAttempt)
	}
	// A late result for it changes nothing.
	if err := r.store.Finish("attempt-1", printer.Accepted, "", "late", noon); err != nil {
		t.Fatal(err)
	}
	if status := *r.view(r.tablet).LatestAttempt.Status; status != printer.Unknown {
		t.Fatalf("status became %s", status)
	}
}

func TestResolvingALostRequestStopsItArrivingLater(t *testing.T) {
	r := newRig(t)
	attempt, _, err := r.store.Resolve("attempt-1", noon)
	if attempt != nil || err != nil {
		t.Fatal(attempt, err)
	}
	// The delayed request finally reaches the station.
	_, err = r.station.Submit(order_(r.tablet, "draft-1", "attempt-1", 2))
	refused(t, err, "cancelled")
	if r.jobs() != 0 || r.view(r.tablet).NextNumber != 1 {
		t.Fatal("a cancelled request printed or took a number")
	}
	// Pressing Print again is a new attempt, and works.
	if printed := r.submit("draft-1", "attempt-2"); printed.Outcome.Status != printer.Accepted {
		t.Fatalf("got %+v", printed)
	}
	attempt, ticket, err := r.store.Resolve("attempt-2", noon)
	if err != nil || attempt == nil || ticket.Number != 1 {
		t.Fatal(attempt, ticket, err)
	}
}

func TestASecondPrintIsRefusedWhileOneRuns(t *testing.T) {
	r := newRig(t)
	r.printer.SetMode(printer.ModeSlow)
	done := make(chan station.Printed)
	go func() {
		printed, _ := r.station.Submit(order_(r.tablet, "draft-1", "attempt-1", 2))
		done <- printed
	}()
	for !r.view(r.tablet).Printing {
		time.Sleep(5 * time.Millisecond)
	}
	_, err := r.station.Submit(order_(r.device("other"), "draft-2", "attempt-2", 2))
	refused(t, err, "still in progress")
	_, err = r.station.TestPrint(noon, 0)
	refused(t, err, "still in progress")
	if first := <-done; first.Outcome.Status != printer.Accepted || r.jobs() != 1 {
		t.Fatalf("got %+v with %d jobs", first, r.jobs())
	}
}

func TestNumbersAndTallyAreSharedAndLastOrderIsPerTablet(t *testing.T) {
	r := newRig(t)
	other := r.device("other")
	r.submit("draft-1", "attempt-1")
	printed, err := r.station.Submit(order_(other, "draft-2", "attempt-2", 3))
	if err != nil || printed.Ticket.Number != 2 {
		t.Fatal(printed, err)
	}
	mine := r.view(r.tablet)
	if mine.LastTicket.Number != 1 || mine.Today.Tacos != 5 || mine.NextNumber != 3 {
		t.Fatalf("got last %d, today %d, next %d", mine.LastTicket.Number, mine.Today.Tacos, mine.NextNumber)
	}
	if err := r.store.ResetTally(r.tablet, noon); err != nil {
		t.Fatal(err)
	}
	if err := r.store.ResetNumbers(r.tablet); err != nil {
		t.Fatal(err)
	}
	after := r.view(r.tablet)
	if after.Today.Tacos != 0 || after.NextNumber != 1 || after.LastTicket.Number != 1 {
		t.Fatalf("got %+v", after.Snapshot)
	}
}

func TestRecentOrdersAreTheTabletsOwnNewestFirst(t *testing.T) {
	r := newRig(t)
	if recent, err := r.station.Recent(r.tablet); err != nil || recent == nil || len(recent) != 0 {
		t.Fatal(recent, err)
	}
	other := r.device("other")
	if _, err := r.station.Submit(order_(other, "draft-x", "attempt-x", 3)); err != nil {
		t.Fatal(err)
	}
	for i := range 52 {
		r.submit(fmt.Sprintf("draft-%d", i), fmt.Sprintf("attempt-%d", i))
	}
	recent, err := r.station.Recent(r.tablet)
	if err != nil || len(recent) != 50 || recent[0].Ticket.Number != 53 || recent[49].Ticket.Number != 4 {
		t.Fatal(len(recent), err)
	}
}

func TestAnUnknownReprintOfAnOlderOrderNamesThatOrder(t *testing.T) {
	r := newRig(t)
	older := r.submit("draft-1", "attempt-1").Ticket
	r.submit("draft-2", "attempt-2")
	r.printer.SetMode(printer.ModeDiesMidSend)
	if _, err := r.station.Reprint(r.tablet, older.ID, "attempt-3", false, false); err != nil {
		t.Fatal(err)
	}
	view := r.view(r.tablet)
	if !view.LatestAttempt.Unresolved() || view.LatestTicket.ID != older.ID || view.LastTicket.Number != 2 {
		t.Fatalf("got %+v", view.Snapshot)
	}
	recent, err := r.station.Recent(r.tablet)
	if err != nil || len(recent) != 2 || len(recent[1].Attempts) != 2 || len(recent[0].Attempts) != 1 {
		t.Fatal(recent, err)
	}
}

func TestAResultThatCantBeSavedIsKeptAndNeverResent(t *testing.T) {
	r := newRig(t)
	db, err := sql.Open(store.Driver, filepath.ToSlash(r.path))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.Exec(`CREATE TRIGGER broken BEFORE UPDATE OF status ON print_attempt
		BEGIN SELECT RAISE(ABORT, 'disk is broken'); END`); err != nil {
		t.Fatal(err)
	}
	printed := r.submit("draft-1", "attempt-1")
	if printed.Outcome.Status != printer.Accepted || printed.Problem == "" {
		t.Fatalf("got %+v", printed)
	}
	if view := r.view(r.tablet); view.Problem == "" || view.LatestAttempt.Status != nil {
		t.Fatalf("got %+v", view)
	}
	_, err = r.station.Submit(order_(r.tablet, "draft-2", "attempt-2", 2))
	if !errors.Is(err, station.ErrResultUnsaved) {
		t.Fatal(err)
	}
	if _, err := db.Exec("DROP TRIGGER broken"); err != nil {
		t.Fatal(err)
	}
	view := r.view(r.tablet)
	if view.Problem != "" || *view.LatestAttempt.Status != printer.Accepted || r.jobs() != 1 {
		t.Fatalf("got %+v with %d jobs", view.LatestAttempt, r.jobs())
	}
}

func TestOneCodeLetsOneTabletJoin(t *testing.T) {
	r := newRig(t)
	if r.station.Joinable() {
		t.Fatal("open before anyone asked")
	}
	first, err := r.station.PrintCodeInTurn()
	if err != nil || r.jobs() != 1 || !r.station.Joinable() {
		t.Fatal(err, r.jobs())
	}
	second, err := r.station.NewCode()
	if err != nil || r.station.Codes.Redeem(first) || !r.station.Joinable() {
		t.Fatal("the code before still works", err)
	}
	if !r.station.Codes.Redeem(second) || r.station.Joinable() {
		t.Fatal("still open after a tablet joined")
	}
	if err := r.station.PrintCode(); err != nil || !r.station.Joinable() {
		t.Fatal(err)
	}
	r.station.Codes.VoidAll()
	if r.station.Joinable() {
		t.Fatal("still open after it was cancelled")
	}
}

func TestACodeThatDidNotPrintIsVoid(t *testing.T) {
	r := newRig(t)
	r.printer.SetMode(printer.ModeDiesMidSend)
	refused(t, r.station.PrintCode(), "didn't print")
	if r.station.Joinable() || len(r.station.Codes.Outstanding()) != 0 {
		t.Fatal("a code that nobody has still works")
	}
}

func TestTheMenuSurvivesARestart(t *testing.T) {
	r := newRig(t)
	if _, err := r.store.EditMenu(func(m order.Menu) (order.Menu, error) {
		return m.Add(order.Protein, "Lengua", store.NewID())
	}); err != nil {
		t.Fatal(err)
	}
	r.open()
	menu, err := r.store.Menu()
	if err != nil || len(menu.Proteins) != 5 || menu.Proteins[4].Name != "Lengua" || len(menu.Sides) != 2 {
		t.Fatal(menu, err)
	}
}
