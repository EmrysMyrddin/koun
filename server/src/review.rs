//! Second pass: processed captures are grouped into batches and reviewed by a stronger model, which
//! answers with changes. koun checks and applies them like any other change, as the reviewer. A capture
//! the user wrote about is reviewed right away, on its own, and the reviewer replies.

use std::sync::Arc;

use anyhow::Context;
use chrono::{DateTime, Utc};
use schemars::JsonSchema;
use serde::Serialize;
use serde_json::json;
use sqlx::SqliteConnection;
use tokio::sync::Notify;
use uuid::fmt::Hyphenated;

use crate::{
    AppState, actions,
    classify::Item,
    db::{self, Capture, EventKind, Message},
    error::AppError,
    events,
    items::{self, Actor, Author, ItemChange, ItemRecord, ItemState},
    reviewer::{Change, ReviewAnswer},
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, JsonSchema, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum ReviewStatus {
    /// Being reviewed.
    Submitted,
    Done,
    Failed,
}

#[derive(Debug, Serialize, JsonSchema)]
pub struct Review {
    pub id: i64,
    pub created_at: DateTime<Utc>,
    pub status: ReviewStatus,
    pub reviewer: String,
    pub external_ref: Option<String>,
    pub summary: Option<String>,
    pub error: Option<String>,
    pub completed_at: Option<DateTime<Utc>>,
    /// The reviewer's thinking, when it shares it.
    pub reasoning: Option<String>,
    /// The reviewer's answer as written.
    pub output: Option<String>,
}

/// A capture of a review.
#[derive(Serialize, JsonSchema)]
pub struct ReviewCapture {
    #[serde(flatten)]
    pub capture: Capture,
    pub items: Vec<ItemRecord>,
    /// What happened to its items, oldest first.
    pub changes: Vec<ItemChange>,
    /// The conversation with the user, oldest first.
    pub messages: Vec<Message>,
}

impl ReviewCapture {
    /// The user's messages this review is the first to read.
    pub fn new_messages(&self, review_id: i64) -> impl Iterator<Item = &Message> {
        self.messages.iter().filter(move |m| m.author == Actor::User && m.review_id == Some(review_id))
    }
}

/// A review with its captures.
#[derive(Serialize, JsonSchema)]
pub struct ReviewBatch {
    #[serde(flatten)]
    pub review: Review,
    pub captures: Vec<ReviewCapture>,
}

pub async fn find(executor: impl sqlx::SqliteExecutor<'_>, id: i64) -> sqlx::Result<Option<Review>> {
    sqlx::query_as!(
        Review,
        r#"SELECT id AS "id!",
                  created_at AS "created_at: DateTime<Utc>",
                  status AS "status: ReviewStatus",
                  reviewer, external_ref, summary, error,
                  completed_at AS "completed_at: DateTime<Utc>",
                  reasoning, output
           FROM reviews WHERE id = ?"#,
        id
    )
    .fetch_optional(executor)
    .await
}

/// Whether a batch is being reviewed right now.
pub async fn is_running(executor: impl sqlx::SqliteExecutor<'_>) -> sqlx::Result<bool> {
    let running = sqlx::query_scalar!(r#"SELECT COUNT(*) AS "count!: i64" FROM reviews WHERE status = ?"#, ReviewStatus::Submitted)
        .fetch_one(executor)
        .await?;
    Ok(running > 0)
}

pub async fn load_batch(state: &AppState, id: i64) -> Result<ReviewBatch, AppError> {
    let review = find(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    let mut captures = Vec::new();
    for capture in db::list_review_captures(&state.pool, id).await? {
        let items = items::list_for_capture(&state.pool, capture.id).await?;
        let changes = items::list_changes_for_capture(&state.pool, capture.id).await?;
        let messages = db::list_messages(&state.pool, capture.id).await?;
        captures.push(ReviewCapture { capture, items, changes, messages });
    }
    Ok(ReviewBatch { review, captures })
}

/// Which captures a batch takes.
#[derive(Clone, Copy)]
enum Scope {
    /// Those with a message of the user no review has read: the user waits for a reply.
    Messages,
    /// Every processed capture not yet reviewed.
    All,
}

/// Reviews pending captures every `interval`, or right away when `wake` is notified. Captures the user
/// wrote about are reviewed as soon as `replies` is notified, without waiting for the others.
pub async fn run(state: AppState, wake: Arc<Notify>, replies: Arc<Notify>) {
    if !state.reviewer.is_enabled() {
        tracing::info!("no reviewer configured, captures will not be reviewed");
        return;
    }
    if let Err(error) = release_interrupted(&state).await {
        tracing::error!(error = %format!("{error:#}"), "could not release interrupted reviews");
    }
    let mut next_pass = tokio::time::Instant::now();
    loop {
        review_and_log(&state, Scope::Messages).await;
        if tokio::time::Instant::now() >= next_pass {
            review_and_log(&state, Scope::All).await;
            next_pass = tokio::time::Instant::now() + state.config.review.interval;
        }
        tokio::select! {
            () = tokio::time::sleep_until(next_pass) => {}
            () = wake.notified() => next_pass = tokio::time::Instant::now(),
            () = replies.notified() => {}
        }
    }
}

async fn review_and_log(state: &AppState, scope: Scope) {
    match review_pending(state, scope).await {
        Ok(Some(id)) => tracing::info!(review = id, "review done"),
        Ok(None) => {}
        Err(error) => tracing::warn!(error = %format!("{error:#}"), "review failed"),
    }
}

/// Marks a batch as failed and frees its captures so that the next batch picks them up again.
async fn fail(conn: &mut SqliteConnection, id: i64, error: &str) -> sqlx::Result<()> {
    let now = Utc::now();
    sqlx::query!(
        "UPDATE reviews SET status = ?, error = ?, completed_at = ? WHERE id = ?",
        ReviewStatus::Failed,
        error,
        now,
        id
    )
    .execute(&mut *conn)
    .await?;
    sqlx::query!("UPDATE captures SET review_id = NULL WHERE review_id = ?", id)
        .execute(&mut *conn)
        .await?;
    db::release_messages(&mut *conn, id).await?;
    Ok(())
}

/// Reviews run inside this process, so one still in progress at startup was cut short by a restart.
async fn release_interrupted(state: &AppState) -> anyhow::Result<()> {
    let mut tx = state.pool.begin().await?;
    let interrupted = sqlx::query_scalar!(r#"SELECT id AS "id!" FROM reviews WHERE status = ?"#, ReviewStatus::Submitted)
        .fetch_all(&mut *tx)
        .await?;
    for id in interrupted {
        tracing::info!(review = id, "releasing interrupted review");
        fail(&mut tx, id, "interrompue par un redémarrage").await?;
    }
    tx.commit().await?;
    Ok(())
}

/// Claims the captures of `scope` into a new batch, with the user's messages on them.
async fn create_batch(state: &AppState, scope: Scope) -> anyhow::Result<Option<i64>> {
    let mut tx = state.pool.begin().await?;
    let captures = match scope {
        Scope::Messages => db::list_unread(&mut *tx).await?,
        Scope::All => db::list_unreviewed(&mut *tx).await?,
    };
    if captures.is_empty() {
        return Ok(None);
    }
    let now = Utc::now();
    let reviewer = state.reviewer.name();
    let id = sqlx::query!(
        "INSERT INTO reviews (created_at, status, reviewer) VALUES (?, ?, ?)",
        now,
        ReviewStatus::Submitted,
        reviewer
    )
    .execute(&mut *tx)
    .await?
    .last_insert_rowid();
    for capture in &captures {
        sqlx::query!("UPDATE captures SET review_id = ? WHERE id = ?", id, capture.id)
            .execute(&mut *tx)
            .await?;
        db::claim_messages(&mut *tx, capture.id, id).await?;
    }
    tx.commit().await?;
    state.notify(events::Change::Review { id });
    for capture in &captures {
        state.notify(events::Change::Capture { id: capture.id });
    }
    Ok(Some(id))
}

async fn review_pending(state: &AppState, scope: Scope) -> anyhow::Result<Option<i64>> {
    let Some(id) = create_batch(state, scope).await? else { return Ok(None) };
    let started = std::time::Instant::now();
    let result = async {
        let batch = load_batch(state, id).await.map_err(|e| anyhow::anyhow!("{e}"))?;
        let answer = state.reviewer.review(&state.llm, state.config.timezone, &batch).await?;
        sqlx::query!("UPDATE reviews SET reasoning = ?, output = ? WHERE id = ?", answer.reasoning, answer.raw, id)
            .execute(&state.pool)
            .await?;
        apply(state, &batch, answer.value).await
    }
    .await;
    match result {
        Ok(()) => {
            tracing::info!(review = id, seconds = started.elapsed().as_secs(), "review applied");
            state.wake_tasks.notify_one();
            Ok(Some(id))
        }
        Err(error) => {
            let message = format!("{error:#}");
            let mut conn = state.pool.acquire().await?;
            fail(&mut conn, id, &message).await?;
            state.notify(events::Change::Review { id });
            Err(error).context(format!("review {id}"))
        }
    }
}

/// What a reviewer change does, for the capture's history.
fn describe(change: &Change) -> String {
    match change {
        Change::Replace { item_id, reason, .. } => format!("élément {item_id} corrigé — {reason}"),
        Change::Cancel { item_id, reason } => format!("élément {item_id} annulé — {reason}"),
        Change::Add { reason, item } => format!("ajouté : {} — {reason}", item.title()),
    }
}

enum Outcome {
    Applied,
    /// A replacement identical to the current item: nothing to record.
    Unchanged,
}

async fn apply_change(state: &AppState, entry: &ReviewCapture, author: Author, change: Change) -> Result<Outcome, AppError> {
    let now = entry.capture.recorded_at.with_timezone(&state.config.timezone).naive_local();
    let owned = |item_id: i64| {
        entry
            .items
            .iter()
            .any(|record| record.id == item_id)
            .then_some(())
            .ok_or_else(|| AppError::BadRequest(format!("l'élément {item_id} n'appartient pas à cette capture")))
    };
    match change {
        Change::Replace { item_id, reason, mut item } => {
            owned(item_id)?;
            item.check(now);
            let current = entry.items.iter().find(|record| record.id == item_id).map(|record| &record.item.0);
            if current.is_some_and(|current| serde_json::to_value(current).ok() == serde_json::to_value(&item).ok()) {
                return Ok(Outcome::Unchanged);
            }
            actions::update_item(state, author, item_id, &item, Some(&reason)).await?;
        }
        Change::Cancel { item_id, reason } => {
            owned(item_id)?;
            actions::set_item_state(state, author, item_id, ItemState::Cancelled, Some(&reason)).await?;
        }
        Change::Add { reason, mut item } => {
            item.check(now);
            actions::create_items(state, Actor::Reviewer, entry.capture.id, &[item], Some(&reason)).await?;
        }
    }
    Ok(Outcome::Applied)
}

/// Applies the reviewer's answer. A refused change (item locked by the user, wrong id…) is recorded
/// on the capture and does not stop the others.
async fn apply(state: &AppState, batch: &ReviewBatch, answer: ReviewAnswer) -> anyhow::Result<()> {
    for capture_review in answer.captures {
        let entry = capture_review
            .capture_id
            .parse::<uuid::Uuid>()
            .ok()
            .map(uuid::Uuid::hyphenated)
            .and_then(|id: Hyphenated| batch.captures.iter().find(|entry| entry.capture.id == id));
        let Some(entry) = entry else {
            tracing::warn!(capture = %capture_review.capture_id, "the reviewer answered about a capture outside the batch");
            continue;
        };
        // The user wrote about it: the reviewer acts on their request, even on what they locked.
        let author = Author { actor: Actor::Reviewer, asked_by_user: entry.new_messages(batch.review.id).next().is_some() };
        let mut applied = Vec::new();
        let mut refused = Vec::new();
        for change in capture_review.changes {
            let description = describe(&change);
            match apply_change(state, entry, author, change).await {
                Ok(Outcome::Applied) => applied.push(description),
                Ok(Outcome::Unchanged) => {}
                Err(error) => refused.push(format!("{description} : refusé ({error})")),
            }
        }
        if let Some(reply) = capture_review.reply.as_deref().map(str::trim).filter(|r| !r.is_empty()) {
            db::add_message(&state.pool, entry.capture.id, Actor::Reviewer, false, reply, Some(batch.review.id)).await?;
        }
        if let Some(question) = capture_review.question.as_deref().filter(|q| !q.trim().is_empty()) {
            let mut conn = state.pool.acquire().await?;
            actions::record_question(&mut conn, Actor::Reviewer, entry.capture.id, Some(question), Some(batch.review.id))
                .await
                .map_err(|e| anyhow::anyhow!("{e}"))?;
        }
        if !applied.is_empty() || !refused.is_empty() {
            let message = match (applied.len(), refused.len()) {
                (n, 0) => format!("Relecture : {n} modification{}", if n > 1 { "s" } else { "" }),
                (n, r) => format!("Relecture : {n} modification{}, {r} refusée{}", if n > 1 { "s" } else { "" }, if r > 1 { "s" } else { "" }),
            };
            let kind = if refused.is_empty() { EventKind::Action } else { EventKind::Error };
            db::add_event(&state.pool, entry.capture.id, kind, &message, Some(json!({ "applied": applied, "refused": refused })))
                .await?;
        }
    }
    complete(state, batch.review.id, &answer.summary).await.map_err(|e| anyhow::anyhow!("{e}"))
}

/// Closes a batch and recomputes the status of its captures.
async fn complete(state: &AppState, id: i64, summary: &str) -> Result<(), AppError> {
    let mut tx = state.pool.begin().await?;
    let now = Utc::now();
    sqlx::query!(
        "UPDATE reviews SET status = ?, summary = ?, completed_at = ? WHERE id = ? AND status = ?",
        ReviewStatus::Done,
        summary,
        now,
        id,
        ReviewStatus::Submitted,
    )
    .execute(&mut *tx)
    .await?;
    let captures = db::list_review_captures(&mut *tx, id).await?;
    for capture in &captures {
        db::add_event(&mut *tx, capture.id, EventKind::Action, &format!("Relecture terminée : {summary}"), None).await?;
        db::refresh_status(&mut tx, capture.id).await?;
    }
    tx.commit().await?;
    state.notify(events::Change::Review { id });
    for capture in captures {
        state.notify(events::Change::Capture { id: capture.id });
    }
    Ok(())
}

/// The JSON schema of one item, for agents that want to validate before sending.
pub fn item_schema() -> serde_json::Value {
    crate::classify::strict_schema::<Item>()
}
