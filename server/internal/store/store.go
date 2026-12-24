// Package store keeps every durable rule of the station, each as one
// transaction. It is a port of the Android app's OrderStore without the draft:
// orders being built live only on the tablet. No printer I/O happens here, so no
// transaction is ever held open while printing.
package store

import (
	"context"
	"crypto/rand"
	"database/sql"
	"errors"
	"fmt"
	"path/filepath"

	_ "modernc.org/sqlite"

	"orderpad/internal/order"
)

// Store is the station's database.
type Store struct{ db *sql.DB }

const schema = `
CREATE TABLE station (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	last_number INTEGER NOT NULL,
	-- Tickets submitted up to this sequence are outside the Today tally.
	tally_reset_seq INTEGER NOT NULL,
	tally_reset_at INTEGER
);
CREATE TABLE device (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	token_hash BLOB NOT NULL UNIQUE,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL,
	revoked_at INTEGER
);
CREATE TABLE menu_choice (
	id TEXT PRIMARY KEY,
	category TEXT NOT NULL,
	name TEXT NOT NULL,
	name_key TEXT NOT NULL,
	position INTEGER NOT NULL,
	UNIQUE (category, name_key)
);
CREATE TABLE ticket (
	id TEXT PRIMARY KEY,
	number INTEGER NOT NULL,
	submission_seq INTEGER NOT NULL UNIQUE,
	source_draft_id TEXT NOT NULL UNIQUE,
	content_hash BLOB NOT NULL,
	device_id TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	json TEXT NOT NULL
);
CREATE INDEX ticket_device ON ticket (device_id, submission_seq);
CREATE TABLE print_attempt (
	id TEXT PRIMARY KEY,
	seq INTEGER NOT NULL UNIQUE,
	ticket_id TEXT NOT NULL REFERENCES ticket (id),
	device_id TEXT NOT NULL,
	created_at INTEGER NOT NULL,
	reprint INTEGER NOT NULL,
	customer_copy INTEGER NOT NULL,
	printer_kind TEXT NOT NULL,
	-- Set once, immediately before the only send this attempt may ever make.
	claimed_at INTEGER,
	-- NULL while pending, then exactly one of accepted, failed or unknown.
	status TEXT,
	code TEXT,
	message TEXT,
	completed_at INTEGER,
	acknowledged_at INTEGER
);
CREATE INDEX attempt_ticket ON print_attempt (ticket_id);
CREATE INDEX attempt_device ON print_attempt (device_id, seq);
CREATE INDEX attempt_pending ON print_attempt (seq) WHERE status IS NULL;
-- Attempts a tablet gave up waiting for before the station ever saw them.
CREATE TABLE voided_attempt (id TEXT PRIMARY KEY, voided_at INTEGER NOT NULL);
`

// NewID returns a random UUID.
func NewID() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic(err)
	}
	b[6] = b[6]&0x0F | 0x40
	b[8] = b[8]&0x3F | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[:4], b[4:6], b[6:8], b[8:10], b[10:])
}

// Open opens or creates the database and seeds a new one. Existing data is left
// exactly as it is.
func Open(path string) (*Store, error) {
	// FULL synchronous: a committed order number survives a power cut.
	dsn := filepath.ToSlash(path) +
		"?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=foreign_keys(1)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	// One connection: every transaction is serialized, which this load never notices.
	db.SetMaxOpenConns(1)
	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		db.Close()
		return nil, fmt.Errorf("opening %s: %w", path, err)
	}
	return s, nil
}

// Close releases the database.
func (s *Store) Close() error { return s.db.Close() }

const schemaVersion = 1

func (s *Store) migrate() error {
	return s.tx(func(tx *sql.Tx) error {
		var version int
		if err := tx.QueryRow("PRAGMA user_version").Scan(&version); err != nil {
			return err
		}
		switch version {
		case schemaVersion:
			return nil
		case 0:
		default:
			// Never guess at, or destroy, data written by a different version.
			return fmt.Errorf("database version %d is not supported", version)
		}
		if _, err := tx.Exec(schema); err != nil {
			return err
		}
		if _, err := tx.Exec("INSERT INTO station (id, last_number, tally_reset_seq) VALUES (1, 0, 0)"); err != nil {
			return err
		}
		var menu order.Menu
		var err error
		for _, name := range order.SeedProteins {
			if menu, err = menu.Add(order.Protein, name, NewID()); err != nil {
				return err
			}
		}
		for _, name := range order.SeedSides {
			if menu, err = menu.Add(order.Side, name, NewID()); err != nil {
				return err
			}
		}
		if err := saveMenu(tx, menu); err != nil {
			return err
		}
		_, err = tx.Exec(fmt.Sprintf("PRAGMA user_version = %d", schemaVersion))
		return err
	})
}

func (s *Store) tx(work func(*sql.Tx) error) error {
	tx, err := s.db.BeginTx(context.Background(), nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := work(tx); err != nil {
		return err
	}
	return tx.Commit()
}

// Backup writes a consistent copy of the database to a new file.
func (s *Store) Backup(path string) error {
	_, err := s.db.Exec("VACUUM INTO ?", path)
	return err
}

func readMenu(tx *sql.Tx) (order.Menu, error) {
	var menu order.Menu
	rows, err := tx.Query("SELECT id, category, name FROM menu_choice ORDER BY category, position")
	if err != nil {
		return menu, err
	}
	defer rows.Close()
	for rows.Next() {
		var c order.Choice
		if err := rows.Scan(&c.ID, &c.Category, &c.Name); err != nil {
			return menu, err
		}
		if c.Category == order.Protein {
			menu.Proteins = append(menu.Proteins, c)
		} else {
			menu.Sides = append(menu.Sides, c)
		}
	}
	return menu, rows.Err()
}

func saveMenu(tx *sql.Tx, menu order.Menu) error {
	if _, err := tx.Exec("DELETE FROM menu_choice"); err != nil {
		return err
	}
	for _, list := range [][]order.Choice{menu.Proteins, menu.Sides} {
		for position, c := range list {
			_, err := tx.Exec("INSERT INTO menu_choice (id, category, name, name_key, position) VALUES (?, ?, ?, ?, ?)",
				c.ID, c.Category, c.Name, order.NameKey(c.Name), position)
			if err != nil {
				return err
			}
		}
	}
	return nil
}

// Menu reads the current menu.
func (s *Store) Menu() (menu order.Menu, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		menu, err = readMenu(tx)
		return err
	})
	return
}

// EditMenu applies one menu change, or nothing if it is refused.
func (s *Store) EditMenu(change func(order.Menu) (order.Menu, error)) (menu order.Menu, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		current, err := readMenu(tx)
		if err != nil {
			return err
		}
		if menu, err = change(current); err != nil {
			return err
		}
		return saveMenu(tx, menu)
	})
	return
}

// absent turns "no such row" into a nil result.
func absent(err error) bool { return errors.Is(err, sql.ErrNoRows) }
