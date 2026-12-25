package store

import (
	"database/sql"
	"io/fs"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"testing/fstest"
	"time"

	"orderpad/internal/order"
)

func text(content string) *fstest.MapFile { return &fstest.MapFile{Data: []byte(content)} }

// files copies the real migrations, so a test can change them.
func files(t *testing.T) fstest.MapFS {
	t.Helper()
	out := fstest.MapFS{}
	entries, err := fs.ReadDir(embedded(), ".")
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		content, err := fs.ReadFile(embedded(), e.Name())
		if err != nil {
			t.Fatal(err)
		}
		out[e.Name()] = &fstest.MapFile{Data: content}
	}
	return out
}

func raw(t *testing.T, path string) *sql.DB {
	t.Helper()
	db, err := sql.Open("sqlite", filepath.ToSlash(path)+"?_pragma=foreign_keys(1)")
	if err != nil {
		t.Fatal(err)
	}
	db.SetMaxOpenConns(1)
	t.Cleanup(func() { db.Close() })
	return db
}

func must(t *testing.T, db *sql.DB, statement string, args ...any) {
	t.Helper()
	if _, err := db.Exec(statement, args...); err != nil {
		t.Fatal(err)
	}
}

// before writes a database as the program without migrations left it, with an
// order in it.
func before(t *testing.T) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "station.db")
	db := raw(t, path)
	must(t, db, string(files(t)["V1__initial.sql"].Data))
	must(t, db, "PRAGMA user_version = 1")
	must(t, db, "UPDATE station SET last_number = 7")
	must(t, db, "INSERT INTO menu_choice VALUES ('m1', 'PROTEIN', 'Lengua', 'lengua', 0)")
	must(t, db, "INSERT INTO device VALUES ('d1', 'Counter', x'01', 1, 1, NULL)")
	must(t, db, `INSERT INTO ticket VALUES ('t1', 7, 1, 'draft', x'02', 'd1', 1000,
		'{"schema":1,"id":"t1","number":7,"createdAtMillis":1000,"plates":[{"lines":[{"protein":"Asada","quantity":2,"without":[]}],"sides":[]}]}')`)
	must(t, db, `INSERT INTO print_attempt (id, seq, ticket_id, device_id, created_at, reprint, customer_copy, printer_kind, status)
		VALUES ('a1', 1, 't1', 'd1', 1000, 0, 0, 'NETWORK', 'accepted')`)
	db.Close()
	return path
}

// contents reads every row the old program wrote.
func contents(t *testing.T, path string) map[string][]string {
	t.Helper()
	db := raw(t, path)
	defer db.Close()
	out := map[string][]string{}
	for table, columns := range map[string]string{
		"station":       "id || '|' || last_number || '|' || tally_reset_seq",
		"menu_choice":   "id || '|' || category || '|' || name || '|' || name_key || '|' || position",
		"device":        "id || '|' || name || '|' || hex(token_hash) || '|' || created_at",
		"ticket":        "id || '|' || number || '|' || submission_seq || '|' || source_draft_id || '|' || json",
		"print_attempt": "id || '|' || seq || '|' || ticket_id || '|' || status",
	} {
		rows, err := db.Query("SELECT " + columns + " FROM " + table + " ORDER BY 1")
		if err != nil {
			t.Fatal(err)
		}
		for rows.Next() {
			var row string
			if err := rows.Scan(&row); err != nil {
				t.Fatal(err)
			}
			out[table] = append(out[table], row)
		}
		rows.Close()
	}
	return out
}

func version(t *testing.T, path string) (n int) {
	t.Helper()
	db := raw(t, path)
	defer db.Close()
	if err := db.QueryRow("PRAGMA user_version").Scan(&n); err != nil {
		t.Fatal(err)
	}
	return
}

func fails(t *testing.T, err error, want string) {
	t.Helper()
	if err == nil || !strings.Contains(err.Error(), want) {
		t.Fatalf("want an error saying %q, got %v", want, err)
	}
}

// openWith opens the database as a program with other migrations would.
func openWith(t *testing.T, path string, migrations fs.FS) (Upgrade, error) {
	t.Helper()
	s := &Store{db: raw(t, path)}
	defer s.Close()
	err := s.migrate(path, migrations)
	return s.Upgrade, err
}

func TestANewDatabaseGetsEveryMigrationAndTheMenu(t *testing.T) {
	path := filepath.Join(t.TempDir(), "station.db")
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	menu, err := s.Menu()
	if err != nil || len(menu.Proteins) != len(order.SeedProteins) || len(menu.Sides) != len(order.SeedSides) {
		t.Fatal(menu, err)
	}
	if s.Upgrade != (Upgrade{From: 0, To: 3}) {
		t.Fatalf("got %+v", s.Upgrade)
	}
	s.Close()
	again, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer again.Close()
	if after, _ := again.Menu(); !reflect.DeepEqual(after, menu) || again.Upgrade.From != again.Upgrade.To {
		t.Fatalf("a second start changed something: %+v", again.Upgrade)
	}
}

func TestAnOlderDatabaseKeepsEverything(t *testing.T) {
	path := before(t)
	want := contents(t, path)
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	if got := contents(t, path); !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
	var kinds string
	if err := s.db.QueryRow("SELECT group_concat(version || type, ' ') FROM schema_history").Scan(&kinds); err != nil ||
		kinds != "1baseline 2sql 3sql" {
		t.Fatal(kinds, err)
	}
	// The order it held was sent before there was a queue to be on.
	if err := s.SetQueueEnabled(true); err != nil {
		t.Fatal(err)
	}
	if q, err := s.Queue(time.UnixMilli(0)); err != nil || !q.Enabled || len(q.Open) != 0 {
		t.Fatal(q, err)
	}
	// The copy is the old database, which the old program still opens.
	if s.Upgrade.Backup != strings.TrimSuffix(path, ".db")+"-before-v3.db" || version(t, s.Upgrade.Backup) != 1 {
		t.Fatalf("got %+v", s.Upgrade)
	}
	if got := contents(t, s.Upgrade.Backup); !reflect.DeepEqual(got, want) {
		t.Fatalf("the backup has %v", got)
	}
}

func TestAQueueKeepsItsOrdersThroughTheUpgrade(t *testing.T) {
	for enabled, want := range map[int]int{0: 0, 1: 1} {
		path := before(t)
		earlier := files(t)
		delete(earlier, "V3__queued_orders.sql")
		if _, err := openWith(t, path, earlier); err != nil {
			t.Fatal(err)
		}
		db := raw(t, path)
		must(t, db, "UPDATE station SET queue_enabled = ?", enabled)
		db.Close()
		s, err := Open(path)
		if err != nil {
			t.Fatal(err)
		}
		defer s.Close()
		if err := s.SetQueueEnabled(true); err != nil {
			t.Fatal(err)
		}
		if q, err := s.Queue(time.UnixMilli(0)); err != nil || len(q.Open) != want {
			t.Fatalf("queue %d: got %v %v", enabled, q, err)
		}
	}
}

func TestAFailedMigrationChangesNothing(t *testing.T) {
	for name, broken := range map[string]string{
		"bad SQL":           "CREATE TABLE extra (id INTEGER); DELETE FROM menu_choice; SELECT * FROM missing;",
		"lost parent":       "PRAGMA defer_foreign_keys = ON; DELETE FROM ticket;",
		"undeferred parent": "DELETE FROM ticket;",
	} {
		t.Run(name, func(t *testing.T) {
			path := before(t)
			want := contents(t, path)
			migrations := files(t)
			migrations["V4__broken.sql"] = text(broken)
			_, err := openWith(t, path, migrations)
			fails(t, err, "nothing was changed")
			if got := contents(t, path); !reflect.DeepEqual(got, want) || version(t, path) != 1 {
				t.Fatalf("version %d, got %v", version(t, path), got)
			}
			// Once fixed, the same database upgrades, and replaces the earlier copy.
			if _, err := openWith(t, path, files(t)); err != nil {
				t.Fatal(err)
			}
			if version(t, path) != 3 {
				t.Fatal("not upgraded")
			}
		})
	}
}

func TestAChangedOrMissingMigrationIsRefused(t *testing.T) {
	path := before(t)
	if _, err := openWith(t, path, files(t)); err != nil {
		t.Fatal(err)
	}
	edited := files(t)
	edited["V2__order_queue.sql"] = text("-- something else")
	_, err := openWith(t, path, edited)
	fails(t, err, "migration 2 (order queue) was changed after it ran")

	missing := files(t)
	delete(missing, "V3__queued_orders.sql")
	_, err = openWith(t, path, missing)
	fails(t, err, "the database is at version 3, but this program only knows version 2")

	// How the file was checked out doesn't matter.
	windows := files(t)
	for name, f := range windows {
		windows[name] = text(strings.ReplaceAll(string(f.Data), "\n", "\r\n"))
	}
	if _, err := openWith(t, path, windows); err != nil {
		t.Fatal(err)
	}
}

func TestMigrationNamesMustRunInSequence(t *testing.T) {
	for name, want := range map[string]string{
		"V5__skips_four.sql":    "out of sequence",
		"V2__same_number.sql":   "out of sequence",
		"V03__leading.sql":      "not named like",
		"V3_one_underscore.sql": "not named like",
		"notes.txt":             "not named like",
	} {
		migrations := files(t)
		migrations[name] = text("SELECT 1;")
		_, err := readMigrations(migrations)
		fails(t, err, want)
	}
}

func TestAnUnfamiliarDatabaseIsLeftAlone(t *testing.T) {
	path := before(t)
	db := raw(t, path)
	must(t, db, "ALTER TABLE ticket ADD COLUMN extra TEXT")
	db.Close()
	want := contents(t, path)
	_, err := openWith(t, path, files(t))
	fails(t, err, "its tables differ")
	if got := contents(t, path); !reflect.DeepEqual(got, want) || version(t, path) != 1 {
		t.Fatalf("got %v", got)
	}

	newer := before(t)
	db = raw(t, newer)
	must(t, db, "PRAGMA user_version = 99")
	db.Close()
	_, err = openWith(t, newer, files(t))
	fails(t, err, "the database is at version 99")
	for _, p := range []string{path, newer} {
		if left, _ := filepath.Glob(strings.TrimSuffix(p, ".db") + "-before-*"); len(left) != 0 {
			t.Fatalf("copied a database it refused: %v", left)
		}
	}
}

func TestNoUpgradeWithoutABackup(t *testing.T) {
	path := before(t)
	// A folder in the way: the copy can't take its name.
	blocked := strings.TrimSuffix(path, ".db") + "-before-v3.db"
	if err := os.MkdirAll(filepath.Join(blocked, "x"), 0o700); err != nil {
		t.Fatal(err)
	}
	_, err := openWith(t, path, files(t))
	fails(t, err, "the backup before upgrading failed")
	if version(t, path) != 1 {
		t.Fatal("upgraded anyway")
	}
	if err := os.RemoveAll(blocked); err != nil {
		t.Fatal(err)
	}
	if _, err := openWith(t, path, files(t)); err != nil || version(t, path) != 3 {
		t.Fatal(err)
	}
}
