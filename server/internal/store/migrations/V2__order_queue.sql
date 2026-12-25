-- Whether tablets show the order queue. One setting for the whole station.
ALTER TABLE station ADD COLUMN queue_enabled INTEGER NOT NULL DEFAULT 0;
-- Orders someone marked done. Undo removes the row; the ticket never changes.
CREATE TABLE order_done (
	seq INTEGER PRIMARY KEY,
	ticket_id TEXT NOT NULL UNIQUE REFERENCES ticket (id),
	done_at INTEGER NOT NULL,
	device_id TEXT NOT NULL
);
CREATE INDEX ticket_created ON ticket (created_at);
