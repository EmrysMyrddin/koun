use std::{collections::HashMap, path::Path};

use chrono::{DateTime, FixedOffset, Utc};
use serde::Serialize;
use serde_json::Value;
use sqlx::{
    SqliteConnection, SqliteExecutor, SqlitePool,
    sqlite::{SqliteConnectOptions, SqliteJournalMode, SqlitePoolOptions},
    types::Json,
};
use uuid::fmt::Hyphenated;

pub async fn connect(data_dir: &Path) -> anyhow::Result<SqlitePool> {
    let options = SqliteConnectOptions::new()
        .filename(data_dir.join("koun.db"))
        .create_if_missing(true)
        .journal_mode(SqliteJournalMode::Wal)
        .foreign_keys(true);
    let pool = SqlitePoolOptions::new().connect_with(options).await?;
    sqlx::migrate!().run(&pool).await?;
    Ok(pool)
}

/// An empty in-memory database with every migration applied. One connection, kept open: each
/// connection to `:memory:` is a separate database.
#[cfg(test)]
pub async fn test_pool() -> SqlitePool {
    let options = SqliteConnectOptions::new().in_memory(true).foreign_keys(true);
    let pool = SqlitePoolOptions::new()
        .max_connections(1)
        .idle_timeout(None)
        .max_lifetime(None)
        .connect_with(options)
        .await
        .unwrap();
    sqlx::migrate!().run(&pool).await.unwrap();
    pool
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum CaptureStatus {
    Received,
    Transcribing,
    Classifying,
    Done,
    NeedsReview,
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum EventKind {
    Received,
    Transcribed,
    Classified,
    Action,
    Error,
}

#[derive(Debug, Serialize)]
pub struct Capture {
    pub id: Hyphenated,
    pub recorded_at: DateTime<FixedOffset>,
    pub received_at: DateTime<Utc>,
    #[serde(skip)]
    pub audio_file: String,
    pub audio_mime: String,
    pub status: CaptureStatus,
    pub transcript: Option<String>,
    pub error: Option<String>,
    pub review_id: Option<i64>,
    /// A question the reviewer could not settle alone.
    pub question: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct CaptureEvent {
    pub id: i64,
    pub at: DateTime<Utc>,
    pub kind: EventKind,
    pub message: String,
    pub data: Option<Json<Value>>,
}

pub struct NewCapture {
    pub id: Hyphenated,
    pub recorded_at: DateTime<FixedOffset>,
    pub audio_file: String,
    pub audio_mime: String,
}

pub async fn find_capture(executor: impl SqliteExecutor<'_>, id: Hyphenated) -> sqlx::Result<Option<Capture>> {
    sqlx::query_as!(
        Capture,
        r#"SELECT id AS "id: Hyphenated",
                  recorded_at AS "recorded_at: DateTime<FixedOffset>",
                  received_at AS "received_at: DateTime<Utc>",
                  audio_file, audio_mime,
                  status AS "status: CaptureStatus",
                  transcript, error, review_id, question
           FROM captures WHERE id = ?"#,
        id
    )
    .fetch_optional(executor)
    .await
}

pub async fn list_captures(pool: &SqlitePool, limit: i64) -> sqlx::Result<Vec<Capture>> {
    sqlx::query_as!(
        Capture,
        r#"SELECT id AS "id: Hyphenated",
                  recorded_at AS "recorded_at: DateTime<FixedOffset>",
                  received_at AS "received_at: DateTime<Utc>",
                  audio_file, audio_mime,
                  status AS "status: CaptureStatus",
                  transcript, error, review_id, question
           FROM captures ORDER BY datetime(recorded_at) DESC LIMIT ?"#,
        limit
    )
    .fetch_all(pool)
    .await
}

/// Processed captures not yet sent to a reviewer, oldest first.
pub async fn list_unreviewed(executor: impl SqliteExecutor<'_>) -> sqlx::Result<Vec<Capture>> {
    sqlx::query_as!(
        Capture,
        r#"SELECT id AS "id: Hyphenated",
                  recorded_at AS "recorded_at: DateTime<FixedOffset>",
                  received_at AS "received_at: DateTime<Utc>",
                  audio_file, audio_mime,
                  status AS "status: CaptureStatus",
                  transcript, error, review_id, question
           FROM captures
           WHERE review_id IS NULL AND status IN (?, ?)
           ORDER BY datetime(recorded_at)"#,
        CaptureStatus::Done,
        CaptureStatus::NeedsReview,
    )
    .fetch_all(executor)
    .await
}

pub async fn list_review_captures(executor: impl SqliteExecutor<'_>, review_id: i64) -> sqlx::Result<Vec<Capture>> {
    sqlx::query_as!(
        Capture,
        r#"SELECT id AS "id: Hyphenated",
                  recorded_at AS "recorded_at: DateTime<FixedOffset>",
                  received_at AS "received_at: DateTime<Utc>",
                  audio_file, audio_mime,
                  status AS "status: CaptureStatus",
                  transcript, error, review_id, question
           FROM captures WHERE review_id = ? ORDER BY datetime(recorded_at)"#,
        review_id
    )
    .fetch_all(executor)
    .await
}

pub async fn list_events(pool: &SqlitePool, capture_id: Hyphenated) -> sqlx::Result<Vec<CaptureEvent>> {
    sqlx::query_as!(
        CaptureEvent,
        r#"SELECT id AS "id!",
                  at AS "at: DateTime<Utc>",
                  kind AS "kind: EventKind",
                  message,
                  data AS "data: Json<Value>"
           FROM capture_events WHERE capture_id = ? ORDER BY id"#,
        capture_id
    )
    .fetch_all(pool)
    .await
}

/// Returns `false` if a capture with this id already exists (the upload is a retry).
pub async fn insert_capture(pool: &SqlitePool, new: &NewCapture) -> sqlx::Result<bool> {
    let now = Utc::now();
    let mut tx = pool.begin().await?;
    let inserted = sqlx::query!(
        "INSERT INTO captures (id, recorded_at, received_at, audio_file, audio_mime, status)
         VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT (id) DO NOTHING",
        new.id,
        new.recorded_at,
        now,
        new.audio_file,
        new.audio_mime,
        CaptureStatus::Received,
    )
    .execute(&mut *tx)
    .await?
    .rows_affected()
        == 1;
    if inserted {
        add_event(&mut *tx, new.id, EventKind::Received, "Audio reçu", None).await?;
    }
    tx.commit().await?;
    Ok(inserted)
}

pub async fn add_event(
    executor: impl SqliteExecutor<'_>,
    capture_id: Hyphenated,
    kind: EventKind,
    message: &str,
    data: Option<Value>,
) -> sqlx::Result<()> {
    let now = Utc::now();
    let data = data.map(Json);
    sqlx::query!(
        "INSERT INTO capture_events (capture_id, at, kind, message, data) VALUES (?, ?, ?, ?, ?)",
        capture_id,
        now,
        kind,
        message,
        data,
    )
    .execute(executor)
    .await?;
    Ok(())
}

/// Oldest capture waiting to be processed.
pub async fn next_received(pool: &SqlitePool) -> sqlx::Result<Option<Capture>> {
    sqlx::query_as!(
        Capture,
        r#"SELECT id AS "id: Hyphenated",
                  recorded_at AS "recorded_at: DateTime<FixedOffset>",
                  received_at AS "received_at: DateTime<Utc>",
                  audio_file, audio_mime,
                  status AS "status: CaptureStatus",
                  transcript, error, review_id, question
           FROM captures WHERE status = ? ORDER BY received_at LIMIT 1"#,
        CaptureStatus::Received,
    )
    .fetch_optional(pool)
    .await
}

pub async fn set_status(executor: impl SqliteExecutor<'_>, id: Hyphenated, status: CaptureStatus) -> sqlx::Result<()> {
    sqlx::query!("UPDATE captures SET status = ? WHERE id = ?", status, id)
        .execute(executor)
        .await?;
    Ok(())
}

pub async fn set_transcript(pool: &SqlitePool, id: Hyphenated, transcript: &str) -> sqlx::Result<()> {
    sqlx::query!("UPDATE captures SET transcript = ? WHERE id = ?", transcript, id)
        .execute(pool)
        .await?;
    Ok(())
}

pub async fn set_failed(pool: &SqlitePool, id: Hyphenated, error: &str) -> sqlx::Result<()> {
    sqlx::query!(
        "UPDATE captures SET status = ?, error = ? WHERE id = ?",
        CaptureStatus::Failed,
        error,
        id
    )
    .execute(pool)
    .await?;
    Ok(())
}

pub async fn set_question(executor: impl SqliteExecutor<'_>, id: Hyphenated, question: Option<&str>) -> sqlx::Result<bool> {
    let result = sqlx::query!("UPDATE captures SET question = ? WHERE id = ?", question, id)
        .execute(executor)
        .await?;
    Ok(result.rows_affected() == 1)
}

/// A list of ids as a JSON array, for `IN (SELECT value FROM json_each(?))`.
pub fn json_ids(ids: &[Hyphenated]) -> String {
    serde_json::to_string(&ids.iter().map(ToString::to_string).collect::<Vec<_>>()).unwrap_or_default()
}

/// When each of these captures was recorded.
pub async fn recorded_times(
    executor: impl SqliteExecutor<'_>,
    ids: &[Hyphenated],
) -> sqlx::Result<HashMap<Hyphenated, DateTime<FixedOffset>>> {
    let ids = json_ids(ids);
    let rows = sqlx::query!(
        r#"SELECT id AS "id: Hyphenated", recorded_at AS "recorded_at: DateTime<FixedOffset>"
           FROM captures WHERE id IN (SELECT value FROM json_each(?))"#,
        ids
    )
    .fetch_all(executor)
    .await?;
    Ok(rows.into_iter().map(|row| (row.id, row.recorded_at)).collect())
}

/// Captures with an open question, oldest first.
pub async fn list_with_question(executor: impl SqliteExecutor<'_>) -> sqlx::Result<Vec<Capture>> {
    sqlx::query_as!(
        Capture,
        r#"SELECT id AS "id: Hyphenated",
                  recorded_at AS "recorded_at: DateTime<FixedOffset>",
                  received_at AS "received_at: DateTime<Utc>",
                  audio_file, audio_mime,
                  status AS "status: CaptureStatus",
                  transcript, error, review_id, question
           FROM captures WHERE question IS NOT NULL ORDER BY datetime(recorded_at)"#
    )
    .fetch_all(executor)
    .await
}

/// The user's answer to one of the reviewer's questions.
#[derive(Debug, Serialize)]
pub struct Answer {
    pub at: DateTime<Utc>,
    pub question: String,
    pub answer: String,
}

pub async fn list_answers(executor: impl SqliteExecutor<'_>, capture_id: Hyphenated) -> sqlx::Result<Vec<Answer>> {
    sqlx::query_as!(
        Answer,
        r#"SELECT at AS "at: DateTime<Utc>", question, answer
           FROM capture_answers WHERE capture_id = ? ORDER BY id"#,
        capture_id
    )
    .fetch_all(executor)
    .await
}

pub async fn add_answer(
    executor: impl SqliteExecutor<'_>,
    capture_id: Hyphenated,
    question: &str,
    answer: &str,
) -> sqlx::Result<()> {
    let now = Utc::now();
    sqlx::query!(
        "INSERT INTO capture_answers (capture_id, at, question, answer) VALUES (?, ?, ?, ?)",
        capture_id,
        now,
        question,
        answer
    )
    .execute(executor)
    .await?;
    Ok(())
}

/// Puts a reviewed capture back in the reviewer's queue: the next batch takes it again.
pub async fn send_back_to_review(executor: impl SqliteExecutor<'_>, id: Hyphenated) -> sqlx::Result<()> {
    sqlx::query!("UPDATE captures SET review_id = NULL WHERE id = ?", id)
        .execute(executor)
        .await?;
    Ok(())
}

/// Recomputes whether a processed capture needs the user: an open question, an active item with a
/// doubt, or (before review) no item at all.
pub async fn refresh_status(conn: &mut SqliteConnection, id: Hyphenated) -> sqlx::Result<()> {
    let row = sqlx::query!(
        r#"SELECT c.status AS "status: CaptureStatus",
                  c.question,
                  r.status AS "review_status?",
                  (SELECT COUNT(*) FROM items i WHERE i.capture_id = c.id) AS "item_count!: i64",
                  (SELECT COUNT(*) FROM items i
                   WHERE i.capture_id = c.id AND i.state = 'active' AND i.doubt IS NOT NULL) AS "doubt_count!: i64"
           FROM captures c LEFT JOIN reviews r ON r.id = c.review_id
           WHERE c.id = ?"#,
        id
    )
    .fetch_optional(&mut *conn)
    .await?;
    let Some(row) = row else { return Ok(()) };
    if !matches!(row.status, CaptureStatus::Done | CaptureStatus::NeedsReview) {
        return Ok(());
    }
    let reviewed = row.review_status.as_deref() == Some("done");
    let needs_user = row.question.is_some() || row.doubt_count > 0 || (row.item_count == 0 && !reviewed);
    let status = if needs_user { CaptureStatus::NeedsReview } else { CaptureStatus::Done };
    set_status(&mut *conn, id, status).await
}

/// Captures left mid-processing by a crash or restart go back to the queue.
pub async fn requeue_interrupted(pool: &SqlitePool) -> sqlx::Result<u64> {
    let result = sqlx::query!(
        "UPDATE captures SET status = ? WHERE status IN (?, ?)",
        CaptureStatus::Received,
        CaptureStatus::Transcribing,
        CaptureStatus::Classifying,
    )
    .execute(pool)
    .await?;
    Ok(result.rows_affected())
}

/// Deletes a capture whose processing failed, with its history. Returns `false` if there is no failed
/// capture with this id.
pub async fn delete_failed(executor: impl SqliteExecutor<'_>, id: Hyphenated) -> sqlx::Result<bool> {
    let result = sqlx::query!("DELETE FROM captures WHERE id = ? AND status = ?", id, CaptureStatus::Failed)
        .execute(executor)
        .await?;
    Ok(result.rows_affected() == 1)
}

/// Puts a capture back in the queue from scratch: transcript, items and review are recomputed.
/// Returns `false` if the capture does not exist.
pub async fn requeue(conn: &mut SqliteConnection, id: Hyphenated) -> sqlx::Result<bool> {
    let found = sqlx::query!(
        "UPDATE captures SET status = ?, transcript = NULL, error = NULL, review_id = NULL, question = NULL
         WHERE id = ?",
        CaptureStatus::Received,
        id
    )
    .execute(&mut *conn)
    .await?
    .rows_affected()
        == 1;
    sqlx::query!("DELETE FROM items WHERE capture_id = ?", id)
        .execute(&mut *conn)
        .await?;
    Ok(found)
}
