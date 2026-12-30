use std::{sync::Arc, time::Duration};

use anyhow::Context;
use serde_json::json;
use tokio::sync::Notify;

use crate::{
    AppState, actions,
    classify::{self, Classification, Item},
    db::{self, Capture, CaptureStatus, EventKind},
    events::Change,
};

/// Processes captures one at a time, oldest first. `wake` is notified when new work arrives;
/// the periodic check is only a safety net.
pub async fn run(state: AppState, wake: Arc<Notify>) {
    match db::requeue_interrupted(&state.pool).await {
        Ok(0) => {}
        Ok(count) => tracing::info!(count, "requeued interrupted captures"),
        Err(error) => tracing::error!(%error, "could not requeue interrupted captures"),
    }
    loop {
        match db::next_received(&state.pool).await {
            Ok(Some(capture)) => process(&state, capture).await,
            Ok(None) => {
                let _ = tokio::time::timeout(Duration::from_secs(60), wake.notified()).await;
            }
            Err(error) => {
                tracing::error!(%error, "could not read the queue");
                tokio::time::sleep(Duration::from_secs(10)).await;
            }
        }
    }
}

async fn process(state: &AppState, capture: Capture) {
    let id = capture.id;
    tracing::info!(%id, "processing capture");
    let result = try_process(state, &capture).await;
    // The user may have written about it meanwhile.
    state.wake_replies.notify_one();
    if let Err(error) = result {
        let message = format!("{error:#}");
        tracing::warn!(%id, error = %message, "capture failed");
        let saved = async {
            db::add_event(&state.pool, id, EventKind::Error, &message, None).await?;
            db::set_failed(&state.pool, id, &message).await
        };
        if let Err(db_error) = saved.await {
            // Without this the capture would stay in progress and be retried forever.
            tracing::error!(%id, %db_error, "could not mark capture as failed");
            tokio::time::sleep(Duration::from_secs(10)).await;
        }
        state.notify(Change::Capture { id });
    }
}

async fn try_process(state: &AppState, capture: &Capture) -> anyhow::Result<()> {
    let id = capture.id;
    let pool = &state.pool;

    db::set_status(pool, id, CaptureStatus::Transcribing).await?;
    state.notify(Change::Capture { id });
    let audio = state.config.audio_dir().join(&capture.audio_file);
    let transcript = state.llm.transcribe(&audio, &capture.audio_mime).await?;
    db::set_transcript(pool, id, &transcript).await?;
    db::add_event(pool, id, EventKind::Transcribed, "Transcription terminée", None).await?;
    state.notify(Change::Capture { id });

    if transcript.is_empty() {
        db::add_event(pool, id, EventKind::Classified, "Aucune parole détectée", None).await?;
        db::set_status(pool, id, CaptureStatus::NeedsReview).await?;
        state.notify(Change::Capture { id });
        return Ok(());
    }

    db::set_status(pool, id, CaptureStatus::Classifying).await?;
    state.notify(Change::Capture { id });
    let now = capture.recorded_at.with_timezone(&state.config.timezone);
    let prompt = classify::user_prompt(&transcript, now);
    let answer = state
        .llm
        .chat_json::<Classification>(&state.llm.classify_options(), classify::SYSTEM_PROMPT, &prompt, classify::schema())
        .await
        .context("classification failed")?;

    let mut items: Vec<Item> = answer.value.items.into_iter().map(Item::from).collect();
    for item in &mut items {
        item.check(now.naive_local());
    }

    let summary = match items.len() {
        0 => "Rien à faire trouvé".to_owned(),
        1 => "1 élément trouvé".to_owned(),
        n => format!("{n} éléments trouvés"),
    };
    let titles: Vec<_> = items.iter().map(Item::title).collect();
    let model_output = serde_json::from_str(&answer.raw).unwrap_or(serde_json::Value::String(answer.raw));
    db::add_event(
        pool,
        id,
        EventKind::Classified,
        &summary,
        Some(json!({ "items": titles, "reasoning": answer.reasoning, "model_output": model_output })),
    )
    .await?;
    actions::save_classification(state, id, &items).await?;
    tracing::info!(%id, items = items.len(), "capture classified");
    Ok(())
}
