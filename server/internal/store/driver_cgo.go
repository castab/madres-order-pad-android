//go:build android || cgosqlite

package store

// Android ends an app that makes certain system calls, and the SQLite used elsewhere,
// which has no C code, makes one of them. The cgosqlite tag tries this one on Linux.
import _ "github.com/mattn/go-sqlite3"

const (
	// Driver is the name of the SQLite driver in use.
	Driver = "sqlite3"
	// The same settings as in driver.go.
	settings = "?_busy_timeout=5000&_journal_mode=WAL&_synchronous=FULL&_foreign_keys=1"
)
