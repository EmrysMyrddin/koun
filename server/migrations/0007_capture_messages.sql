-- The conversation on a capture: the user's messages, and the questions and replies of the reviewer (or
-- of an agent). A message from the user sends the capture back to the reviewer, which reads it with the
-- whole history and replies. Replaces capture_answers, whose answers become messages.
CREATE TABLE capture_messages (
    id         INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    capture_id TEXT NOT NULL REFERENCES captures (id) ON DELETE CASCADE,
    at         TEXT NOT NULL,
    author     TEXT NOT NULL CHECK (author IN ('user', 'reviewer', 'agent', 'classifier')),
    -- Asks the user something (the capture's open question, when it is the last one).
    question   BOOLEAN NOT NULL DEFAULT FALSE,
    text       TEXT NOT NULL,
    -- The user's messages: the review that read it, NULL until then. The others: the review that wrote it.
    review_id  INTEGER REFERENCES reviews (id) ON DELETE SET NULL
);

CREATE INDEX capture_messages_capture ON capture_messages (capture_id, id);
CREATE INDEX capture_messages_unread ON capture_messages (capture_id) WHERE author = 'user' AND review_id IS NULL;

-- Each answer: the question, then the answer, read by the capture's review if it came after.
INSERT INTO capture_messages (capture_id, at, author, question, text, review_id)
SELECT capture_id, at, author, question, text, review_id FROM (
    SELECT a.id AS n, 0 AS part, a.capture_id, a.at, 'reviewer' AS author, TRUE AS question, a.question AS text,
           NULL AS review_id
    FROM capture_answers a
    UNION ALL
    SELECT a.id, 1, a.capture_id, a.at, 'user', FALSE, a.answer,
           (SELECT r.id FROM captures c JOIN reviews r ON r.id = c.review_id
            WHERE c.id = a.capture_id AND r.created_at >= a.at)
    FROM capture_answers a
)
ORDER BY n, part;

-- The questions still open.
INSERT INTO capture_messages (capture_id, at, author, question, text, review_id)
SELECT c.id, COALESCE(r.completed_at, c.received_at), 'reviewer', TRUE, c.question, c.review_id
FROM captures c LEFT JOIN reviews r ON r.id = c.review_id
WHERE c.question IS NOT NULL
ORDER BY datetime(c.recorded_at);

DROP TABLE capture_answers;
