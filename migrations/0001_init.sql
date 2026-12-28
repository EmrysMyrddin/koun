CREATE TABLE captures (
    id          TEXT PRIMARY KEY NOT NULL,
    recorded_at TEXT NOT NULL,
    received_at TEXT NOT NULL,
    audio_file  TEXT NOT NULL,
    audio_mime  TEXT NOT NULL,
    status      TEXT NOT NULL CHECK (status IN ('received', 'transcribing', 'classifying', 'done', 'needs_review', 'failed')),
    transcript  TEXT,
    error       TEXT
);

CREATE INDEX captures_recorded_at ON captures (datetime(recorded_at) DESC);

CREATE TABLE capture_events (
    id         INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    capture_id TEXT NOT NULL REFERENCES captures (id) ON DELETE CASCADE,
    at         TEXT NOT NULL,
    kind       TEXT NOT NULL CHECK (kind IN ('received', 'transcribed', 'classified', 'action', 'error')),
    message    TEXT NOT NULL,
    data       TEXT
);

CREATE INDEX capture_events_capture ON capture_events (capture_id, id);
