//go:build !android && !cgosqlite

package store

import _ "modernc.org/sqlite"

const (
	// Driver is the name of the SQLite driver in use.
	Driver = "sqlite"
	// FULL synchronous: a committed order number survives a power cut.
	settings = "?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=foreign_keys(1)"
)
