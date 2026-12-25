package store

import (
	"database/sql"
	"time"

	"orderpad/internal/order"
)

// recentlyDone is how many finished orders stay in reach of Undo.
const recentlyDone = 8

// Queue is what the queue view shows. Orders sent while it is off never join it.
// While it is off it is empty, but what was on it is there again once it is on.
type Queue struct {
	Enabled bool `json:"enabled"`
	// Open lists the orders still to make, oldest first, from every tablet.
	Open []Saved `json:"open"`
	// Done lists the last few finished, newest first.
	Done []Saved `json:"done"`
}

// Queue reads the queue. since is the start of the tablet's business day.
func (s *Store) Queue(since time.Time) (q Queue, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		q = Queue{Open: []Saved{}, Done: []Saved{}}
		if err := tx.QueryRow("SELECT queue_enabled FROM station WHERE id = 1").Scan(&q.Enabled); err != nil {
			return err
		}
		if !q.Enabled {
			return nil
		}
		var err error
		if q.Open, err = savedWhere(tx, `WHERE queued AND created_at >= ? AND id NOT IN (SELECT ticket_id FROM order_done)
			ORDER BY submission_seq`, since.UnixMilli()); err != nil {
			return err
		}
		q.Done, err = savedWhere(tx, `JOIN order_done ON ticket_id = id WHERE queued AND created_at >= ?
			ORDER BY seq DESC LIMIT ?`, since.UnixMilli(), recentlyDone)
		return err
	})
	return
}

// SetQueueEnabled switches the queue on or off for every tablet.
func (s *Store) SetQueueEnabled(enabled bool) error {
	_, err := s.db.Exec("UPDATE station SET queue_enabled = ? WHERE id = 1", enabled)
	return s.changedIf(err)
}

// MarkDone takes orders off the queue, whichever tablet sent them: all of them
// or none. Those already done stay as they were.
func (s *Store) MarkDone(deviceID string, ticketIDs []string, now time.Time) error {
	return s.changedIf(s.tx(func(tx *sql.Tx) error {
		for _, id := range ticketIDs {
			if err := requireTicket(tx, id); err != nil {
				return err
			}
			if _, err := tx.Exec(`INSERT INTO order_done (ticket_id, done_at, device_id) VALUES (?, ?, ?)
				ON CONFLICT (ticket_id) DO NOTHING`, id, now.UnixMilli(), deviceID); err != nil {
				return err
			}
		}
		return nil
	}))
}

// Reopen puts orders back where they were in the queue: all of them or none.
func (s *Store) Reopen(ticketIDs []string) error {
	return s.changedIf(s.tx(func(tx *sql.Tx) error {
		for _, id := range ticketIDs {
			if err := requireTicket(tx, id); err != nil {
				return err
			}
			if _, err := tx.Exec("DELETE FROM order_done WHERE ticket_id = ?", id); err != nil {
				return err
			}
		}
		return nil
	}))
}

func requireTicket(tx *sql.Tx, id string) error {
	var n int
	if err := tx.QueryRow("SELECT COUNT(*) FROM ticket WHERE id = ?", id).Scan(&n); err != nil {
		return err
	}
	if n == 0 {
		return order.Refuse(orderGone)
	}
	return nil
}
