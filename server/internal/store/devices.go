package store

import (
	"database/sql"
	"time"
)

// Device is a paired tablet.
type Device struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	CreatedAt  int64  `json:"createdAt"`
	LastSeenAt int64  `json:"lastSeenAt"`
}

// Writing on every request would wear its storage for nothing.
const seenResolution = time.Hour

// AddDevice records a newly paired tablet. Only the token's hash is kept.
func (s *Store) AddDevice(name string, tokenHash []byte, now time.Time) (string, error) {
	id := NewID()
	_, err := s.db.Exec("INSERT INTO device (id, name, token_hash, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?)",
		id, name, tokenHash, now.UnixMilli(), now.UnixMilli())
	return id, s.changedIf(err)
}

// DeviceByToken returns the ID of the unrevoked device holding the token, or "".
func (s *Store) DeviceByToken(tokenHash []byte, now time.Time) (string, error) {
	var id string
	var seen int64
	err := s.db.QueryRow("SELECT id, last_seen_at FROM device WHERE token_hash = ? AND revoked_at IS NULL", tokenHash).
		Scan(&id, &seen)
	if absent(err) {
		return "", nil
	}
	if err != nil {
		return "", err
	}
	if now.Sub(time.UnixMilli(seen)).Abs() > seenResolution {
		if _, err := s.db.Exec("UPDATE device SET last_seen_at = ? WHERE id = ?", now.UnixMilli(), id); err != nil {
			return "", err
		}
	}
	return id, nil
}

// Devices lists the tablets that can still sign in.
func (s *Store) Devices() ([]Device, error) {
	rows, err := s.db.Query(`SELECT id, name, created_at, last_seen_at FROM device
		WHERE revoked_at IS NULL ORDER BY created_at`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Device{}
	for rows.Next() {
		var d Device
		if err := rows.Scan(&d.ID, &d.Name, &d.CreatedAt, &d.LastSeenAt); err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

// Revoke signs a device out, or every device when id is "all". Its orders stay.
func (s *Store) Revoke(id string, now time.Time) (int64, error) {
	var result sql.Result
	var err error
	if id == "all" {
		result, err = s.db.Exec("UPDATE device SET revoked_at = ? WHERE revoked_at IS NULL", now.UnixMilli())
	} else {
		result, err = s.db.Exec("UPDATE device SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL", now.UnixMilli(), id)
	}
	if err != nil {
		return 0, err
	}
	s.changed()
	return result.RowsAffected()
}
