//! Changes shared by the API, the dashboard and the worker. Each one runs in a transaction, then
//! refreshes the capture status, brings the vault in line and announces the change.

use sqlx::SqliteConnection;
use uuid::fmt::Hyphenated;

use crate::{
    AppState,
    classify::Item,
    db::{self, CaptureStatus, EventKind},
    error::AppError,
    events::Change,
    items::{self, Actor, ItemKind, ItemRecord, ItemState},
    vault,
};

async fn sync_vault(state: &AppState, item_id: i64) {
    if let Err(error) = vault::sync_item(state, item_id).await {
        tracing::warn!(item_id, error = %format!("{error:#}"), "could not update the vault");
    }
}

/// After an item changed: the vault, then the clients. Its capture's status may have changed too.
async fn item_changed(state: &AppState, id: i64, capture_id: Option<Hyphenated>) {
    sync_vault(state, id).await;
    state.notify(Change::Item { id, capture_id });
    if let Some(capture_id) = capture_id {
        state.notify(Change::Capture { id: capture_id });
    }
}

/// Stores the classifier's items and ends the processing of the capture, in one transaction so
/// that the review never sees a processed capture without its items.
pub async fn save_classification(state: &AppState, capture_id: Hyphenated, new_items: &[Item]) -> Result<(), AppError> {
    let mut tx = state.pool.begin().await?;
    let mut ids = Vec::with_capacity(new_items.len());
    for item in new_items {
        ids.push(items::create(&mut tx, Some(capture_id), item, Actor::Classifier, None).await?);
    }
    db::set_status(&mut *tx, capture_id, CaptureStatus::Done).await?;
    db::refresh_status(&mut tx, capture_id).await?;
    tx.commit().await?;
    for id in ids {
        item_changed(state, id, Some(capture_id)).await;
    }
    state.notify(Change::Capture { id: capture_id });
    Ok(())
}

pub async fn create_items(
    state: &AppState,
    actor: Actor,
    capture_id: Hyphenated,
    new_items: &[Item],
    reason: Option<&str>,
) -> Result<Vec<i64>, AppError> {
    let mut tx = state.pool.begin().await?;
    db::find_capture(&mut *tx, capture_id).await?.ok_or(AppError::NotFound)?;
    let mut ids = Vec::with_capacity(new_items.len());
    for item in new_items {
        ids.push(items::create(&mut tx, Some(capture_id), item, actor, reason).await?);
    }
    db::refresh_status(&mut tx, capture_id).await?;
    tx.commit().await?;
    for id in &ids {
        item_changed(state, *id, Some(capture_id)).await;
    }
    Ok(ids)
}

pub async fn update_item(
    state: &AppState,
    actor: Actor,
    id: i64,
    item: &Item,
    reason: Option<&str>,
) -> Result<ItemRecord, AppError> {
    let mut tx = state.pool.begin().await?;
    let record = items::update(&mut tx, id, item, actor, reason).await?;
    if let Some(capture_id) = record.capture_id {
        db::refresh_status(&mut tx, capture_id).await?;
    }
    tx.commit().await?;
    item_changed(state, id, record.capture_id).await;
    Ok(record)
}

pub async fn set_item_state(
    state: &AppState,
    actor: Actor,
    id: i64,
    item_state: ItemState,
    reason: Option<&str>,
) -> Result<ItemRecord, AppError> {
    let mut tx = state.pool.begin().await?;
    let before = items::find(&mut *tx, id).await?.ok_or(AppError::NotFound)?.state;
    let record = items::set_state(&mut tx, id, item_state, actor, reason).await?;
    // An agent task closed by someone else: the agent stops. Reopened: it gets it back.
    let task_changed = record.kind == ItemKind::Complex && actor != Actor::Agent && before != record.state;
    if task_changed {
        match record.state {
            ItemState::Active => items::task_reopened(&mut *tx, id).await?,
            ItemState::Done | ItemState::Cancelled => items::request_task_cancel(&mut *tx, id).await?,
        }
    }
    if let Some(capture_id) = record.capture_id {
        db::refresh_status(&mut tx, capture_id).await?;
    }
    tx.commit().await?;
    if task_changed {
        state.wake_tasks.notify_one();
    }
    item_changed(state, id, record.capture_id).await;
    Ok(record)
}

/// Sets or clears the question for the user on a capture.
pub async fn set_question(state: &AppState, capture_id: Hyphenated, question: Option<&str>) -> Result<(), AppError> {
    let question = question.map(str::trim).filter(|q| !q.is_empty());
    let mut tx = state.pool.begin().await?;
    if !db::set_question(&mut *tx, capture_id, question).await? {
        return Err(AppError::NotFound);
    }
    let message = match question {
        Some(question) => format!("Question : {question}"),
        None => "Question réglée".to_owned(),
    };
    db::add_event(&mut *tx, capture_id, EventKind::Action, &message, None).await?;
    db::refresh_status(&mut tx, capture_id).await?;
    tx.commit().await?;
    state.notify(Change::Capture { id: capture_id });
    Ok(())
}

/// Answers the reviewer's open question. The question is closed and the capture goes back to the
/// reviewer, which rereads it with the answer at its next pass.
pub async fn answer_question(state: &AppState, capture_id: Hyphenated, answer: &str) -> Result<(), AppError> {
    let mut tx = state.pool.begin().await?;
    record_answer(&mut tx, capture_id, answer).await?;
    tx.commit().await?;
    state.notify(Change::Capture { id: capture_id });
    Ok(())
}

async fn record_answer(conn: &mut SqliteConnection, capture_id: Hyphenated, answer: &str) -> Result<(), AppError> {
    let answer = answer.trim();
    if answer.is_empty() {
        return Err(AppError::BadRequest("the answer is empty".into()));
    }
    let capture = db::find_capture(&mut *conn, capture_id).await?.ok_or(AppError::NotFound)?;
    let question = capture
        .question
        .ok_or_else(|| AppError::Conflict("this capture has no open question".into()))?;
    db::add_answer(&mut *conn, capture_id, &question, answer).await?;
    db::set_question(&mut *conn, capture_id, None).await?;
    db::send_back_to_review(&mut *conn, capture_id).await?;
    db::add_event(&mut *conn, capture_id, EventKind::Action, &format!("Réponse : {answer}"), None).await?;
    db::refresh_status(conn, capture_id).await?;
    Ok(())
}

/// Deletes a capture whose processing failed (an empty recording…), with its audio. The others keep what
/// was made of them, and cannot be deleted.
pub async fn delete_failed_capture(state: &AppState, id: Hyphenated) -> Result<(), AppError> {
    let capture = db::find_capture(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    if !db::delete_failed(&state.pool, id).await? {
        return Err(AppError::Conflict("only a capture whose processing failed can be deleted".into()));
    }
    let audio = state.config.audio_dir().join(&capture.audio_file);
    match tokio::fs::remove_file(&audio).await {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            tracing::warn!(capture = %id, error = %error, "could not remove the audio of a deleted capture");
        }
        _ => {}
    }
    tracing::info!(capture = %id, "failed capture deleted");
    state.notify(Change::Capture { id });
    Ok(())
}

/// Transcribes and classifies the capture again, dropping its items and their vault files.
pub async fn requeue_capture(state: &AppState, id: Hyphenated) -> Result<(), AppError> {
    let mut tx = state.pool.begin().await?;
    let old_files: Vec<String> = items::list_for_capture(&mut *tx, id)
        .await?
        .into_iter()
        .filter_map(|record| record.vault_path)
        .collect();
    if !db::requeue(&mut tx, id).await? {
        return Err(AppError::NotFound);
    }
    db::add_event(&mut *tx, id, EventKind::Received, "Relancé manuellement", None).await?;
    tx.commit().await?;
    if let Some(vault_dir) = &state.config.vault_dir {
        for relative in old_files {
            if let Err(error) = vault::remove_if_present(&vault_dir.join(relative)).await {
                tracing::warn!(error = %format!("{error:#}"), "could not remove a note");
            }
        }
    }
    state.wake_worker.notify_one();
    state.notify(Change::Capture { id });
    Ok(())
}

#[cfg(test)]
mod tests {
    use chrono::Utc;

    use super::*;
    use crate::db::NewCapture;

    #[tokio::test]
    async fn an_answer_closes_the_question_and_sends_the_capture_back_to_review() {
        let pool = db::test_pool().await;
        let id = uuid::Uuid::new_v4().hyphenated();
        let new = NewCapture {
            id,
            recorded_at: Utc::now().fixed_offset(),
            audio_file: "a.m4a".into(),
            audio_mime: "audio/mp4".into(),
        };
        db::insert_capture(&pool, &new).await.unwrap();
        let mut conn = pool.acquire().await.unwrap();

        let error = record_answer(&mut conn, id, "le 8").await.unwrap_err();
        assert!(matches!(error, AppError::Conflict(_)), "no question yet: {error}");

        let review = sqlx::query!("INSERT INTO reviews (created_at, status, reviewer) VALUES ('2026-12-29', 'done', 'x')")
            .execute(&mut *conn)
            .await
            .unwrap()
            .last_insert_rowid();
        sqlx::query!("UPDATE captures SET status = 'needs_review', review_id = ?, question = 'Le 1er ou le 8 ?' WHERE id = ?", review, id)
            .execute(&mut *conn)
            .await
            .unwrap();
        assert!(matches!(record_answer(&mut conn, id, "  ").await, Err(AppError::BadRequest(_))));

        record_answer(&mut conn, id, " le 8 ").await.unwrap();
        let capture = db::find_capture(&mut *conn, id).await.unwrap().unwrap();
        assert_eq!(capture.question, None);
        assert_eq!(capture.review_id, None);
        let unreviewed = db::list_unreviewed(&mut *conn).await.unwrap();
        assert_eq!(unreviewed.iter().map(|c| c.id).collect::<Vec<_>>(), [id]);
        let answers = db::list_answers(&mut *conn, id).await.unwrap();
        assert_eq!(answers.len(), 1);
        assert_eq!((answers[0].question.as_str(), answers[0].answer.as_str()), ("Le 1er ou le 8 ?", "le 8"));
    }

    #[tokio::test]
    async fn only_a_failed_capture_is_deleted_with_its_history() {
        let pool = db::test_pool().await;
        let id = uuid::Uuid::new_v4().hyphenated();
        let new = NewCapture {
            id,
            recorded_at: Utc::now().fixed_offset(),
            audio_file: "a.m4a".into(),
            audio_mime: "audio/mp4".into(),
        };
        db::insert_capture(&pool, &new).await.unwrap();
        db::add_event(&pool, id, EventKind::Received, "Reçu", None).await.unwrap();

        assert!(!db::delete_failed(&pool, id).await.unwrap(), "still to process");
        db::set_status(&pool, id, CaptureStatus::Failed).await.unwrap();
        assert!(db::delete_failed(&pool, id).await.unwrap());
        assert!(db::find_capture(&pool, id).await.unwrap().is_none());
        let events = sqlx::query_scalar!("SELECT COUNT(*) FROM capture_events WHERE capture_id = ?", id)
            .fetch_one(&pool)
            .await
            .unwrap();
        assert_eq!(events, 0);
    }
}
