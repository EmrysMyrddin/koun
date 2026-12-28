-- Agent tasks (complex items) are handed to a task runner such as Paperclip; this is its reference.
ALTER TABLE items ADD COLUMN task_ref TEXT;

-- The reviewer is now called directly: keep what it thought and answered.
ALTER TABLE reviews ADD COLUMN reasoning TEXT;
ALTER TABLE reviews ADD COLUMN output TEXT;

-- Agents executing tasks get their own actor. SQLite cannot alter a CHECK constraint: rebuild the table.
CREATE TABLE item_changes_new (
    id      INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    item_id INTEGER NOT NULL REFERENCES items (id) ON DELETE CASCADE,
    at      TEXT NOT NULL,
    actor   TEXT NOT NULL CHECK (actor IN ('classifier', 'reviewer', 'agent', 'user')),
    action  TEXT NOT NULL CHECK (action IN ('created', 'updated', 'completed', 'cancelled', 'reopened')),
    item    TEXT,
    reason  TEXT
);

INSERT INTO item_changes_new (id, item_id, at, actor, action, item, reason)
SELECT id, item_id, at, actor, action, item, reason FROM item_changes;

DROP TABLE item_changes;
ALTER TABLE item_changes_new RENAME TO item_changes;
CREATE INDEX item_changes_item ON item_changes (item_id, id);
