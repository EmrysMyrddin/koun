-- Items become first-class: they outlive the classification, change over time and keep a history.
CREATE TABLE items (
    id          INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    capture_id  TEXT REFERENCES captures (id) ON DELETE SET NULL,
    kind        TEXT NOT NULL CHECK (kind IN ('todo', 'reminder', 'event', 'note', 'complex')),
    item        TEXT NOT NULL,
    doubt       TEXT,
    state       TEXT NOT NULL CHECK (state IN ('active', 'done', 'cancelled')),
    -- Set when the user changed the item: agents can no longer modify it.
    user_locked INTEGER NOT NULL DEFAULT 0 CHECK (user_locked IN (0, 1)),
    vault_path  TEXT,
    created_at  TEXT NOT NULL,
    updated_at  TEXT NOT NULL
);

INSERT INTO items (id, capture_id, kind, item, doubt, state, created_at, updated_at)
SELECT ci.id, ci.capture_id, ci.kind, ci.item, ci.doubt,
       CASE ci.status WHEN 'cancelled' THEN 'cancelled' ELSE 'active' END,
       c.received_at, c.received_at
FROM capture_items ci JOIN captures c ON c.id = ci.capture_id;

DROP TABLE capture_items;

CREATE INDEX items_capture ON items (capture_id, id);

CREATE TABLE item_changes (
    id      INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    item_id INTEGER NOT NULL REFERENCES items (id) ON DELETE CASCADE,
    at      TEXT NOT NULL,
    actor   TEXT NOT NULL CHECK (actor IN ('classifier', 'reviewer', 'user')),
    action  TEXT NOT NULL CHECK (action IN ('created', 'updated', 'completed', 'cancelled', 'reopened')),
    -- The item after the change, for created and updated.
    item    TEXT,
    reason  TEXT
);

INSERT INTO item_changes (item_id, at, actor, action, item)
SELECT id, created_at, 'classifier', 'created', item FROM items;

CREATE INDEX item_changes_item ON item_changes (item_id, id);

CREATE TABLE reviews (
    id           INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    created_at   TEXT NOT NULL,
    status       TEXT NOT NULL CHECK (status IN ('submitted', 'done', 'failed')),
    reviewer     TEXT NOT NULL,
    external_ref TEXT,
    summary      TEXT,
    error        TEXT,
    completed_at TEXT
);

ALTER TABLE captures ADD COLUMN review_id INTEGER REFERENCES reviews (id) ON DELETE SET NULL;
-- A question the reviewer could not settle alone; cleared by the user.
ALTER TABLE captures ADD COLUMN question TEXT;
