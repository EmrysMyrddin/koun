-- When an item is due, in local time, copied out of the JSON so items can be listed by date: a todo's
-- deadline, when a reminder fires, an event's day and start time. Written by koun on every change.
ALTER TABLE items ADD COLUMN due_date TEXT;
ALTER TABLE items ADD COLUMN due_time TEXT;

-- Dates are stored with their weekday: "vendredi 2027-01-01" and "vendredi 2027-01-01 13:30".
UPDATE items
SET due_date = substr(json_extract(item, '$.due'), instr(json_extract(item, '$.due'), ' ') + 1, 10)
WHERE kind = 'todo' AND json_extract(item, '$.due') IS NOT NULL;

UPDATE items
SET due_date = substr(json_extract(item, '$.at'), instr(json_extract(item, '$.at'), ' ') + 1, 10),
    due_time = substr(json_extract(item, '$.at'), instr(json_extract(item, '$.at'), ' ') + 12, 5)
WHERE kind = 'reminder';

UPDATE items
SET due_date = substr(json_extract(item, '$.date'), instr(json_extract(item, '$.date'), ' ') + 1, 10),
    due_time = json_extract(item, '$.time')
WHERE kind = 'event';

CREATE INDEX items_due ON items (due_date, due_time) WHERE due_date IS NOT NULL;

-- The user's answers to the reviewer's questions. The capture goes back to the reviewer with them.
CREATE TABLE capture_answers (
    id         INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    capture_id TEXT NOT NULL REFERENCES captures (id) ON DELETE CASCADE,
    at         TEXT NOT NULL,
    question   TEXT NOT NULL,
    answer     TEXT NOT NULL
);

CREATE INDEX capture_answers_capture ON capture_answers (capture_id, id);
