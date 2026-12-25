package store

import (
	"bytes"
	"database/sql"
	"encoding/json"
	"time"

	"orderpad/internal/order"
	"orderpad/internal/printer"
	"orderpad/internal/ticket"
)

const (
	inProgress   = "A print is still in progress."
	checkFirst   = "Check the printed output first."
	orderGone    = "That order is no longer saved."
	cancelled    = "That print request was cancelled. Press Print again."
	savedAlready = "This order was already saved differently. Check the last order before printing again."
	interrupted  = "The station restarted before the outcome was saved. The ticket may have printed."
)

// Attempt is one try at printing a ticket.
type Attempt struct {
	ID              string `json:"id"`
	TicketID        string `json:"ticketId"`
	CreatedAtMillis int64  `json:"createdAtMillis"`
	Reprint         bool   `json:"reprint"`
	CustomerCopy    bool   `json:"customerCopy"`
	// Status is nil while the outcome is still pending.
	Status       *printer.Status `json:"status"`
	Code         *string         `json:"code"`
	Message      *string         `json:"message"`
	Acknowledged bool            `json:"acknowledged"`
}

// Unresolved means paper may or may not exist and nobody has checked yet.
func (a Attempt) Unresolved() bool {
	return a.Status != nil && *a.Status == printer.Unknown && !a.Acknowledged
}

// Pending is a committed attempt that still has to be claimed and sent, once.
type Pending struct {
	AttemptID    string
	Ticket       order.Ticket
	Reprint      bool
	CustomerCopy bool
}

const attemptColumns = "id, ticket_id, created_at, reprint, customer_copy, status, code, message, acknowledged_at"

type scanner interface{ Scan(...any) error }

func scanAttempt(row scanner) (Attempt, error) {
	var a Attempt
	var acknowledged sql.NullInt64
	err := row.Scan(&a.ID, &a.TicketID, &a.CreatedAtMillis, &a.Reprint, &a.CustomerCopy,
		&a.Status, &a.Code, &a.Message, &acknowledged)
	a.Acknowledged = acknowledged.Valid
	return a, err
}

func oneAttempt(tx *sql.Tx, where string, args ...any) (*Attempt, error) {
	a, err := scanAttempt(tx.QueryRow("SELECT "+attemptColumns+" FROM print_attempt "+where, args...))
	if absent(err) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &a, nil
}

func latestAttempt(tx *sql.Tx, deviceID string) (*Attempt, error) {
	return oneAttempt(tx, "WHERE device_id = ? ORDER BY seq DESC LIMIT 1", deviceID)
}

func attemptsFor(tx *sql.Tx, ticketID string) ([]Attempt, error) {
	rows, err := tx.Query("SELECT "+attemptColumns+" FROM print_attempt WHERE ticket_id = ? ORDER BY seq", ticketID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Attempt{}
	for rows.Next() {
		a, err := scanAttempt(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return out, rows.Err()
}

func decodeTicket(data string) (order.Ticket, error) {
	var t order.Ticket
	err := json.Unmarshal([]byte(data), &t)
	return t, err
}

func oneTicket(tx *sql.Tx, where string, args ...any) (*order.Ticket, error) {
	var data string
	err := tx.QueryRow("SELECT json FROM ticket "+where, args...).Scan(&data)
	if absent(err) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	t, err := decodeTicket(data)
	return &t, err
}

func ticketsWhere(tx *sql.Tx, where string, args ...any) ([]order.Ticket, error) {
	rows, err := tx.Query("SELECT json FROM ticket "+where, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var tickets []order.Ticket
	for rows.Next() {
		var data string
		if err := rows.Scan(&data); err != nil {
			return nil, err
		}
		t, err := decodeTicket(data)
		if err != nil {
			return nil, err
		}
		tickets = append(tickets, t)
	}
	return tickets, rows.Err()
}

func requireNothingPending(tx *sql.Tx) error {
	var pending int
	if err := tx.QueryRow("SELECT COUNT(*) FROM print_attempt WHERE status IS NULL").Scan(&pending); err != nil {
		return err
	}
	if pending > 0 {
		return order.Refuse(inProgress)
	}
	return nil
}

func requireSettled(tx *sql.Tx, deviceID string) error {
	if err := requireNothingPending(tx); err != nil {
		return err
	}
	latest, err := latestAttempt(tx, deviceID)
	if err != nil {
		return err
	}
	if latest != nil && latest.Unresolved() {
		return order.Refuse(checkFirst)
	}
	return nil
}

func acknowledgeIfChecked(tx *sql.Tx, deviceID string, checked bool, now time.Time) error {
	latest, err := latestAttempt(tx, deviceID)
	if err != nil || latest == nil || !latest.Unresolved() {
		return err
	}
	if !checked {
		return order.Refuse(checkFirst)
	}
	_, err = tx.Exec("UPDATE print_attempt SET acknowledged_at = ? WHERE id = ?", now.UnixMilli(), latest.ID)
	return err
}

func voided(tx *sql.Tx, attemptID string) error {
	var n int
	if err := tx.QueryRow("SELECT COUNT(*) FROM voided_attempt WHERE id = ?", attemptID).Scan(&n); err != nil {
		return err
	}
	if n > 0 {
		return order.Refuse(cancelled)
	}
	return nil
}

func newAttempt(tx *sql.Tx, id string, t order.Ticket, deviceID string, reprint, customerCopy bool,
	kind printer.Kind, now time.Time) (Pending, error) {
	_, err := tx.Exec(`INSERT INTO print_attempt
		(id, seq, ticket_id, device_id, created_at, reprint, customer_copy, printer_kind)
		VALUES (?, (SELECT COALESCE(MAX(seq), 0) + 1 FROM print_attempt), ?, ?, ?, ?, ?, ?)`,
		id, t.ID, deviceID, now.UnixMilli(), reprint, customerCopy, kind)
	return Pending{AttemptID: id, Ticket: t, Reprint: reprint, CustomerCopy: customerCopy}, err
}

// Recover runs once at start, before anything can be sent: an attempt still
// pending belongs to a process that died, so its outcome is unknown.
func (s *Store) Recover(now time.Time) (count int64, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		result, err := tx.Exec(`UPDATE print_attempt SET status = ?, code = ?, message = ?, completed_at = ?
			WHERE status IS NULL`, printer.Unknown, printer.CodeInterrupted, interrupted, now.UnixMilli())
		if err != nil {
			return err
		}
		count, err = result.RowsAffected()
		return err
	})
	return
}

// Snapshot is what one device sees.
type Snapshot struct {
	Menu               order.Menu    `json:"menu"`
	NextNumber         int64         `json:"nextNumber"`
	LastTicket         *order.Ticket `json:"lastTicket"`
	LastTicketAttempts []Attempt     `json:"lastTicketAttempts"`
	LatestAttempt      *Attempt      `json:"latestAttempt"`
	// LatestTicket is what LatestAttempt printed: a reprint may be of an order
	// older than LastTicket.
	LatestTicket *order.Ticket `json:"latestTicket"`
	Today        order.Tally   `json:"today"`
}

// Snapshot reads the menu, numbering and station-wide tally, with this
// device's own last order. since is the start of the tablet's business day.
func (s *Store) Snapshot(deviceID string, since time.Time) (snap Snapshot, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		var last, resetSeq int64
		if err := tx.QueryRow("SELECT last_number, tally_reset_seq FROM station WHERE id = 1").
			Scan(&last, &resetSeq); err != nil {
			return err
		}
		snap.NextNumber = last + 1
		var err error
		if snap.Menu, err = readMenu(tx); err != nil {
			return err
		}
		if snap.LastTicket, err = oneTicket(tx,
			"WHERE device_id = ? ORDER BY submission_seq DESC LIMIT 1", deviceID); err != nil {
			return err
		}
		snap.LastTicketAttempts = []Attempt{}
		if snap.LastTicket != nil {
			if snap.LastTicketAttempts, err = attemptsFor(tx, snap.LastTicket.ID); err != nil {
				return err
			}
		}
		if snap.LatestAttempt, err = latestAttempt(tx, deviceID); err != nil {
			return err
		}
		if snap.LatestAttempt != nil {
			if snap.LatestTicket, err = oneTicket(tx, "WHERE id = ?", snap.LatestAttempt.TicketID); err != nil {
				return err
			}
		}
		tickets, err := ticketsWhere(tx, "WHERE submission_seq > ? AND created_at >= ? ORDER BY submission_seq",
			resetSeq, since.UnixMilli())
		if err != nil {
			return err
		}
		snap.Today = order.TallyOf(tickets)
		return nil
	})
	return
}

// Saved is a stored order with its attempts.
type Saved struct {
	Ticket   order.Ticket `json:"ticket"`
	Attempts []Attempt    `json:"attempts"`
}

// Recent lists the device's own latest orders, newest first.
func (s *Store) Recent(deviceID string, limit int) (recent []Saved, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		var err error
		recent, err = savedWhere(tx, "WHERE device_id = ? ORDER BY submission_seq DESC LIMIT ?", deviceID, limit)
		return err
	})
	return
}

func savedWhere(tx *sql.Tx, where string, args ...any) ([]Saved, error) {
	tickets, err := ticketsWhere(tx, where, args...)
	if err != nil {
		return nil, err
	}
	out := []Saved{}
	for _, t := range tickets {
		attempts, err := attemptsFor(tx, t.ID)
		if err != nil {
			return nil, err
		}
		out = append(out, Saved{Ticket: t, Attempts: attempts})
	}
	return out, nil
}

// NextNumber is the number the next order would get.
func (s *Store) NextNumber() (next int64, err error) {
	err = s.db.QueryRow("SELECT last_number + 1 FROM station WHERE id = 1").Scan(&next)
	return
}

// Ticket reads one of the device's own orders.
func (s *Store) Ticket(deviceID, ticketID string) (t order.Ticket, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		found, err := oneTicket(tx, "WHERE id = ? AND device_id = ?", ticketID, deviceID)
		if err != nil {
			return err
		}
		if found == nil {
			return order.Refuse(orderGone)
		}
		t = *found
		return nil
	})
	return
}

// NewOrder is a submission from a tablet.
type NewOrder struct {
	DeviceID, DraftID, AttemptID string
	// ContentHash identifies exactly what was submitted, to tell a repeat of
	// the same request from a different order under the same draft ID.
	ContentHash  []byte
	CustomerName *string
	Plates       []order.Plate
	CustomerCopy bool
	Now          time.Time
	ZoneID       string
	UTCOffset    int
	Printer      printer.Kind
}

// Replay returns the saved order for a draft that was already submitted, or
// nil when it wasn't. A different order under the same draft ID is refused.
func (s *Store) Replay(o NewOrder) (saved *Saved, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		saved, err = replay(tx, o)
		return err
	})
	return
}

func replay(tx *sql.Tx, o NewOrder) (*Saved, error) {
	var data, deviceID, ticketID string
	var hash []byte
	err := tx.QueryRow("SELECT id, json, device_id, content_hash FROM ticket WHERE source_draft_id = ?", o.DraftID).
		Scan(&ticketID, &data, &deviceID, &hash)
	if absent(err) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	if deviceID != o.DeviceID || !bytes.Equal(hash, o.ContentHash) {
		return nil, order.Refuse(savedAlready)
	}
	t, err := decodeTicket(data)
	if err != nil {
		return nil, err
	}
	attempts, err := attemptsFor(tx, ticketID)
	if err != nil {
		return nil, err
	}
	return &Saved{Ticket: t, Attempts: attempts}, nil
}

// Submit commits number, ticket and pending attempt together or not at all.
func (s *Store) Submit(o NewOrder) (pending Pending, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		if err := voided(tx, o.AttemptID); err != nil {
			return err
		}
		if err := requireSettled(tx, o.DeviceID); err != nil {
			return err
		}
		if saved, err := replay(tx, o); err != nil || saved != nil {
			// The caller checks Replay first, so this is a lost race.
			if err == nil {
				err = order.Refuse(inProgress)
			}
			return err
		}
		menu, err := readMenu(tx)
		if err != nil {
			return err
		}
		plates, err := order.PrintablePlates(o.Plates, menu)
		if err != nil {
			return err
		}
		var last int64
		if err := tx.QueryRow("SELECT last_number FROM station WHERE id = 1").Scan(&last); err != nil {
			return err
		}
		t := order.Ticket{
			Schema: order.TicketSchema, ID: NewID(), Number: last + 1,
			CreatedAtMillis: o.Now.UnixMilli(), ZoneID: o.ZoneID, UTCOffsetSeconds: o.UTCOffset,
			CustomerName: o.CustomerName, Plates: plates,
		}
		if err := ticket.RequirePrintable(t); err != nil {
			return err
		}
		data, err := json.Marshal(t)
		if err != nil {
			return err
		}
		if _, err := tx.Exec(`INSERT INTO ticket
			(id, number, submission_seq, source_draft_id, content_hash, device_id, created_at, json, queued)
			VALUES (?, ?, (SELECT COALESCE(MAX(submission_seq), 0) + 1 FROM ticket), ?, ?, ?, ?, ?,
				(SELECT queue_enabled FROM station WHERE id = 1))`,
			t.ID, t.Number, o.DraftID, o.ContentHash, o.DeviceID, t.CreatedAtMillis, string(data)); err != nil {
			return err
		}
		if _, err := tx.Exec("UPDATE station SET last_number = ? WHERE id = 1", t.Number); err != nil {
			return err
		}
		pending, err = newAttempt(tx, o.AttemptID, t, o.DeviceID, false, o.CustomerCopy, o.Printer, o.Now)
		return err
	})
	return pending, s.changedIf(err)
}

// AttemptByID returns one of the device's own attempts and its ticket, or nil
// when the station has none by that ID.
func (s *Store) AttemptByID(deviceID, attemptID string) (attempt *Attempt, t *order.Ticket, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		attempt, t, err = attemptByID(tx, deviceID, attemptID)
		return err
	})
	return
}

func attemptByID(tx *sql.Tx, deviceID, attemptID string) (*Attempt, *order.Ticket, error) {
	a, err := oneAttempt(tx, "WHERE id = ? AND device_id = ?", attemptID, deviceID)
	if err != nil || a == nil {
		return nil, nil, err
	}
	t, err := oneTicket(tx, "WHERE id = ?", a.TicketID)
	return a, t, err
}

// Resolve answers a tablet that lost the reply to a print request. When the
// station never saw the attempt, it is voided in the same transaction, so a
// request still on its way can't print after the tablet was told it didn't.
//
// It looks past the device: a tablet that signed in again while waiting is a
// new device, and must not be told an order it sent never arrived. The attempt
// ID is random and known only to its sender.
func (s *Store) Resolve(attemptID string, now time.Time) (attempt *Attempt, t *order.Ticket, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		if attempt, err = oneAttempt(tx, "WHERE id = ?", attemptID); err != nil {
			return err
		}
		if attempt != nil {
			t, err = oneTicket(tx, "WHERE id = ?", attempt.TicketID)
			return err
		}
		_, err = tx.Exec("INSERT OR IGNORE INTO voided_attempt (id, voided_at) VALUES (?, ?)", attemptID, now.UnixMilli())
		return err
	})
	return
}

// Reprint adds an attempt for the same immutable ticket: never a new number or
// tally count.
func (s *Store) Reprint(deviceID, ticketID, attemptID string, checked, customerCopy bool,
	kind printer.Kind, now time.Time) (pending Pending, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		if err := voided(tx, attemptID); err != nil {
			return err
		}
		if err := requireNothingPending(tx); err != nil {
			return err
		}
		if err := acknowledgeIfChecked(tx, deviceID, checked, now); err != nil {
			return err
		}
		t, err := oneTicket(tx, "WHERE id = ? AND device_id = ?", ticketID, deviceID)
		if err != nil {
			return err
		}
		if t == nil {
			return order.Refuse(orderGone)
		}
		pending, err = newAttempt(tx, attemptID, *t, deviceID, true, customerCopy, kind, now)
		return err
	})
	return
}

// Claim is true exactly once per attempt; only the winner may send.
func (s *Store) Claim(attemptID string, now time.Time) (bool, error) {
	result, err := s.db.Exec("UPDATE print_attempt SET claimed_at = ? WHERE id = ? AND claimed_at IS NULL AND status IS NULL",
		now.UnixMilli(), attemptID)
	if err != nil {
		return false, err
	}
	n, err := result.RowsAffected()
	return n == 1, err
}

// Finish records the one terminal result. A second or late result changes
// nothing.
func (s *Store) Finish(attemptID string, status printer.Status, code, message string, now time.Time) error {
	_, err := s.db.Exec(`UPDATE print_attempt SET status = ?, code = NULLIF(?, ''), message = ?, completed_at = ?
		WHERE id = ? AND status IS NULL`, status, code, message, now.UnixMilli(), attemptID)
	return s.changedIf(err)
}

// Acknowledge clears the device's unknown outcome after staff checked the
// paper. Acknowledging something already settled does nothing.
func (s *Store) Acknowledge(deviceID, attemptID string, checked bool, now time.Time) error {
	return s.tx(func(tx *sql.Tx) error {
		if err := requireNothingPending(tx); err != nil {
			return err
		}
		latest, err := latestAttempt(tx, deviceID)
		if err != nil || latest == nil || latest.ID != attemptID {
			return err
		}
		return acknowledgeIfChecked(tx, deviceID, checked, now)
	})
}

// ResetTally starts Today over.
func (s *Store) ResetTally(deviceID string, now time.Time) error {
	return s.tx(func(tx *sql.Tx) error {
		if err := requireSettled(tx, deviceID); err != nil {
			return err
		}
		_, err := tx.Exec(`UPDATE station SET tally_reset_at = ?,
			tally_reset_seq = (SELECT COALESCE(MAX(submission_seq), 0) FROM ticket) WHERE id = 1`, now.UnixMilli())
		return err
	})
}

// ResetNumbers makes the next order #0001.
func (s *Store) ResetNumbers(deviceID string) error {
	return s.tx(func(tx *sql.Tx) error {
		if err := requireSettled(tx, deviceID); err != nil {
			return err
		}
		_, err := tx.Exec("UPDATE station SET last_number = 0 WHERE id = 1")
		return err
	})
}
