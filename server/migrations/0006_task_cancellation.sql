-- Set when someone other than the agent closes an agent task: its task in the runner (a Paperclip issue)
-- must be cancelled, so that the agent stops. Cleared once it is.
ALTER TABLE items ADD COLUMN task_cancel_pending BOOLEAN NOT NULL DEFAULT FALSE;
