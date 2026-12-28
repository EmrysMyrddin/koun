//! Changes shared by the API, the dashboard and the worker. Each one runs in a transaction, then
//! refreshes the capture status and brings the vault in line.

use uuid::fmt::Hyphenated;

use crate::{
    AppState,
    classify::Item,
    db::{self, CaptureStatus, EventKind},
    error::AppError,
    items::{self, Actor, ItemRecord, ItemState},
    vault,
};

async fn sync_vault(state: &AppState, item_id: i64) {
    if let Err(error) = vault::sync_item(state, item_id).await {
        tracing::warn!(item_id, error = %format!("{error:#}"), "could not update the vault");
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
        sync_vault(state, id).await;
    }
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
        sync_vault(state, *id).await;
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
    sync_vault(state, id).await;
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
    let record = items::set_state(&mut tx, id, item_state, actor, reason).await?;
    if let Some(capture_id) = record.capture_id {
        db::refresh_status(&mut tx, capture_id).await?;
    }
    tx.commit().await?;
    sync_vault(state, id).await;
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
    Ok(())
}
