CREATE TABLE capture_items (
    id         INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    capture_id TEXT NOT NULL REFERENCES captures (id) ON DELETE CASCADE,
    position   INTEGER NOT NULL,
    kind       TEXT NOT NULL CHECK (kind IN ('todo', 'reminder', 'event', 'note', 'complex')),
    item       TEXT NOT NULL,
    doubt      TEXT,
    status     TEXT NOT NULL CHECK (status IN ('pending', 'applied', 'cancelled', 'failed')),
    UNIQUE (capture_id, position)
);
