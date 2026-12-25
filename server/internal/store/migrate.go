package store

import (
	"crypto/sha256"
	"database/sql"
	"embed"
	"encoding/hex"
	"errors"
	"fmt"
	"io/fs"
	"maps"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// The schema is the numbered files in migrations, applied in order, in the
// manner of Flyway. To change it, add the next file: V3__what_it_does.sql. Never
// edit or remove one that has run anywhere, or the station refuses to start.
//
// Everything pending runs in one transaction with foreign keys enforced, so a
// migration can't change PRAGMA foreign_keys or run VACUUM.
//
//go:embed migrations
var migrationFiles embed.FS

func embedded() fs.FS {
	sub, err := fs.Sub(migrationFiles, "migrations")
	if err != nil {
		panic(err)
	}
	return sub
}

const historyTable = `CREATE TABLE schema_history (
	version INTEGER PRIMARY KEY,
	description TEXT NOT NULL,
	-- "sql" when it ran here, "baseline" when the database already had it.
	type TEXT NOT NULL,
	checksum TEXT NOT NULL,
	installed_at INTEGER NOT NULL,
	execution_ms INTEGER NOT NULL
)`

// Upgrade is what opening a database did to its schema. Both versions are the
// same when nothing was pending, and From is 0 for a new database.
type Upgrade struct {
	From, To int
	// Backup is the copy made before an existing database was changed.
	Backup string
}

type migration struct {
	version     int
	description string
	checksum    string
	sql         string
}

var migrationName = regexp.MustCompile(`^V([1-9][0-9]*)__([a-z0-9_]+)\.sql$`)

// readMigrations returns the files in order. Numbers run from 1 without gaps, so
// one can't slip in behind others that already ran.
func readMigrations(files fs.FS) ([]migration, error) {
	entries, err := fs.ReadDir(files, ".")
	if err != nil {
		return nil, err
	}
	out := make([]migration, len(entries))
	for _, entry := range entries {
		parts := migrationName.FindStringSubmatch(entry.Name())
		if parts == nil {
			return nil, fmt.Errorf("%s is not named like V2__what_it_does.sql", entry.Name())
		}
		version, err := strconv.Atoi(parts[1])
		if err != nil || version > len(out) || out[version-1].version != 0 {
			return nil, fmt.Errorf("migration %s is out of sequence", entry.Name())
		}
		content, err := fs.ReadFile(files, entry.Name())
		if err != nil {
			return nil, err
		}
		// The same file must count as the same whichever system checked it out.
		text := strings.ReplaceAll(string(content), "\r\n", "\n")
		sum := sha256.Sum256([]byte(text))
		out[version-1] = migration{
			version:     version,
			description: strings.ReplaceAll(parts[2], "_", " "),
			checksum:    hex.EncodeToString(sum[:]),
			sql:         text,
		}
	}
	return out, nil
}

// migrate checks what has been applied and applies the rest, all of it or none.
func (s *Store) migrate(path string, files fs.FS) error {
	migrations, err := readMigrations(files)
	if err != nil {
		return err
	}
	var from int
	if err := s.db.QueryRow("PRAGMA user_version").Scan(&from); err != nil {
		return err
	}
	// Never guess at, or destroy, data written by a newer version.
	if from > len(migrations) {
		return fmt.Errorf("the database is at version %d, but this program only knows version %d", from, len(migrations))
	}
	s.Upgrade = Upgrade{From: from, To: len(migrations)}

	// Checked first, so that a database this program refuses isn't even copied.
	if from > 0 {
		if err := s.tx(func(tx *sql.Tx) error { return validate(tx, from, migrations) }); err != nil {
			return err
		}
		if from < len(migrations) {
			if s.Upgrade.Backup, err = s.backupBefore(path, len(migrations)); err != nil {
				return fmt.Errorf("the backup before upgrading failed, so nothing was changed: %w", err)
			}
		}
	}

	return s.tx(func(tx *sql.Tx) error {
		if from == 0 {
			if _, err := tx.Exec(historyTable); err != nil {
				return err
			}
		}
		for _, m := range migrations[from:] {
			started := time.Now()
			if _, err := tx.Exec(m.sql); err != nil {
				return fmt.Errorf("migration %d (%s) failed, so nothing was changed: %w", m.version, m.description, err)
			}
			if err := record(tx, m, "sql", time.Since(started)); err != nil {
				return err
			}
		}
		if from == len(migrations) {
			return nil
		}
		if from == 0 {
			if err := seed(tx); err != nil {
				return err
			}
		}
		if err := checkReferences(tx); err != nil {
			return err
		}
		_, err := tx.Exec(fmt.Sprintf("PRAGMA user_version = %d", len(migrations)))
		return err
	})
}

// validate compares an existing database's history with the files. A database
// from before the history was kept is recognized and gets one.
func validate(tx *sql.Tx, version int, migrations []migration) error {
	var tables int
	if err := tx.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'schema_history'").
		Scan(&tables); err != nil {
		return err
	}
	if tables == 0 {
		return baseline(tx, version, migrations[0])
	}

	rows, err := tx.Query("SELECT version, checksum FROM schema_history ORDER BY version")
	if err != nil {
		return err
	}
	defer rows.Close()
	next := 1
	for ; rows.Next(); next++ {
		var applied int
		var checksum string
		if err := rows.Scan(&applied, &checksum); err != nil {
			return err
		}
		if applied != next || applied > version {
			return errors.New("the database's schema history doesn't match its version")
		}
		if m := migrations[applied-1]; m.checksum != checksum {
			return fmt.Errorf("migration %d (%s) was changed after it ran on this database", m.version, m.description)
		}
	}
	if err := rows.Err(); err != nil {
		return err
	}
	if next != version+1 {
		return errors.New("the database's schema history doesn't match its version")
	}
	return nil
}

// baseline gives a version 1 database made before migrations existed its
// history, provided it really has the version 1 schema.
func baseline(tx *sql.Tx, version int, first migration) error {
	if version != 1 {
		return fmt.Errorf("the database is at version %d but has no schema history", version)
	}
	found, err := schemaOf(tx)
	if err != nil {
		return err
	}
	fresh, err := sql.Open("sqlite", ":memory:")
	if err != nil {
		return err
	}
	defer fresh.Close()
	model, err := fresh.Begin()
	if err != nil {
		return err
	}
	defer model.Rollback()
	if _, err := model.Exec(first.sql); err != nil {
		return err
	}
	want, err := schemaOf(model)
	if err != nil {
		return err
	}
	if !maps.Equal(found, want) {
		return errors.New("the database says it is version 1 but its tables differ, so it was left alone")
	}
	if _, err := tx.Exec(historyTable); err != nil {
		return err
	}
	return record(tx, first, "baseline", 0)
}

// schemaOf returns every definition by name, ignoring how it was spaced.
func schemaOf(tx *sql.Tx) (map[string]string, error) {
	rows, err := tx.Query("SELECT type || ' ' || name, COALESCE(sql, '') FROM sqlite_master")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]string{}
	for rows.Next() {
		var name, definition string
		if err := rows.Scan(&name, &definition); err != nil {
			return nil, err
		}
		out[name] = strings.Join(strings.Fields(definition), " ")
	}
	return out, rows.Err()
}

func record(tx *sql.Tx, m migration, kind string, took time.Duration) error {
	_, err := tx.Exec(`INSERT INTO schema_history (version, description, type, checksum, installed_at, execution_ms)
		VALUES (?, ?, ?, ?, ?, ?)`, m.version, m.description, kind, m.checksum, time.Now().UnixMilli(), took.Milliseconds())
	return err
}

func checkReferences(tx *sql.Tx) error {
	rows, err := tx.Query("PRAGMA foreign_key_check")
	if err != nil {
		return err
	}
	defer rows.Close()
	if rows.Next() {
		return errors.New("the upgrade left records pointing at nothing, so nothing was changed")
	}
	return rows.Err()
}

// backupBefore copies the database beside itself: station-before-v2.db. The copy
// gets that name only once it is complete.
func (s *Store) backupBefore(path string, version int) (string, error) {
	final := fmt.Sprintf("%s-before-v%d.db", strings.TrimSuffix(path, ".db"), version)
	partial := final + ".new"
	if err := os.Remove(partial); err != nil && !errors.Is(err, os.ErrNotExist) {
		return "", err
	}
	if err := s.Backup(partial); err != nil {
		return "", err
	}
	if err := os.Chmod(partial, 0o600); err != nil {
		return "", err
	}
	return final, os.Rename(partial, final)
}
