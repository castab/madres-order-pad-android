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
INSERT INTO station (id, last_number, tally_reset_seq) VALUES (1, 0, 0);
