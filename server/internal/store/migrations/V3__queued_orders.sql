-- Whether the queue was on when the order was sent: only those orders are on it.
ALTER TABLE ticket ADD COLUMN queued INTEGER NOT NULL DEFAULT 0;
-- A queue that is on keeps what it shows.
UPDATE ticket SET queued = (SELECT queue_enabled FROM station WHERE id = 1);
