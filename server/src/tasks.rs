//! Hands the tasks for agents (complex items, created by the reviewer) to a task runner. The agent
//! reports back through koun's API with its own key. A task closed in koun by someone else (the user, the
//! reviewer) is cancelled in the runner, which stops the agent. To plug in another runner, add a variant
//! here and in [`TaskRunnerConfig`].

use std::{sync::Arc, time::Duration};

use anyhow::bail;
use tokio::sync::Notify;

use crate::{
    AppState,
    classify::{self, Item},
    config::TaskRunnerConfig,
    db::{self, Capture, EventKind},
    events::Change,
    items::{self, ItemRecord},
    paperclip::Paperclip,
};

pub enum TaskRunner {
    None,
    Paperclip(Paperclip),
}

impl TaskRunner {
    pub fn new(config: &TaskRunnerConfig) -> anyhow::Result<Self> {
        Ok(match config {
            TaskRunnerConfig::None => Self::None,
            TaskRunnerConfig::Paperclip(config) => Self::Paperclip(Paperclip::new(config)?),
        })
    }

    pub fn name(&self) -> &'static str {
        match self {
            Self::None => "aucun",
            Self::Paperclip(_) => "Paperclip",
        }
    }

    pub fn is_enabled(&self) -> bool {
        !matches!(self, Self::None)
    }

    /// Returns the runner's reference for the task.
    async fn dispatch(&self, title: &str, brief: &str) -> anyhow::Result<String> {
        match self {
            Self::None => bail!("no task runner is configured"),
            Self::Paperclip(paperclip) => paperclip.create_issue(title, brief).await,
        }
    }

    /// Cancels the task `reference` gave, and stops its agent. A task already closed or gone is fine.
    async fn cancel(&self, reference: &str) -> anyhow::Result<()> {
        match self {
            Self::None => Ok(()),
            Self::Paperclip(paperclip) => paperclip.cancel_issue(reference).await,
        }
    }
}

/// Dispatches new tasks and cancels the closed ones every minute, or right away when `wake` is notified.
pub async fn run(state: AppState, wake: Arc<Notify>) {
    if !state.task_runner.is_enabled() {
        tracing::info!("no task runner configured, agent tasks stay in koun");
        return;
    }
    loop {
        if let Err(error) = cancel_pending(&state).await {
            tracing::warn!(error = %format!("{error:#}"), "could not cancel agent tasks");
        }
        if let Err(error) = dispatch_pending(&state).await {
            tracing::warn!(error = %format!("{error:#}"), "could not dispatch agent tasks");
        }
        let _ = tokio::time::timeout(Duration::from_secs(60), wake.notified()).await;
    }
}

async fn dispatch_pending(state: &AppState) -> anyhow::Result<()> {
    for record in items::list_undispatched_tasks(&state.pool).await? {
        let Item::Complex(task) = &record.item.0 else { continue };
        let capture = match record.capture_id {
            Some(capture_id) => db::find_capture(&state.pool, capture_id).await?,
            None => None,
        };
        let brief = brief(state, &record, capture.as_ref());
        // Stop at the first failure: the next round retries in order.
        let reference = state.task_runner.dispatch(&task.title, &brief).await?;
        items::set_task_ref(&state.pool, record.id, &reference).await?;
        tracing::info!(item = record.id, %reference, "agent task dispatched");
        if let Some(capture) = &capture {
            let message = format!("Tâche confiée à {} ({reference}) : {}", state.task_runner.name(), task.title);
            db::add_event(&state.pool, capture.id, EventKind::Action, &message, None).await?;
        }
        state.notify(Change::Item { id: record.id, capture_id: record.capture_id });
        if let Some(capture_id) = record.capture_id {
            state.notify(Change::Capture { id: capture_id });
        }
    }
    Ok(())
}

async fn cancel_pending(state: &AppState) -> anyhow::Result<()> {
    for record in items::list_tasks_to_cancel(&state.pool).await? {
        let Some(reference) = &record.task_ref else { continue };
        // Stop at the first failure: the next round retries.
        state.task_runner.cancel(reference).await?;
        items::task_cancelled(&state.pool, record.id).await?;
        tracing::info!(item = record.id, %reference, "agent task cancelled");
        if let Some(capture_id) = record.capture_id {
            let message = format!("Tâche annulée dans {} ({reference}) : {}", state.task_runner.name(), record.item.0.title());
            db::add_event(&state.pool, capture_id, EventKind::Action, &message, None).await?;
        }
        state.notify(Change::Item { id: record.id, capture_id: record.capture_id });
        if let Some(capture_id) = record.capture_id {
            state.notify(Change::Capture { id: capture_id });
        }
    }
    Ok(())
}

/// The task text: what to do, the context it comes from, and how to report back. Self-contained,
/// since the agent never hears the audio.
fn brief(state: &AppState, record: &ItemRecord, capture: Option<&Capture>) -> String {
    let Item::Complex(task) = &record.item.0 else { return String::new() };
    let url = &state.config.public_url;
    let item_id = record.id;
    let mut out = format!("{}\n\n## Contexte\n\n", task.instructions);
    if let Some(capture) = capture {
        let recorded = capture.recorded_at.with_timezone(&state.config.timezone);
        let transcript = capture.transcript.as_deref().unwrap_or("").split_whitespace().collect::<Vec<_>>().join(" ");
        out.push_str(&format!(
            "Message vocal enregistré le {} {} à {}. Transcription complète :\n\n> {transcript}\n\n",
            classify::weekday_fr(chrono::Datelike::weekday(&recorded)),
            recorded.format("%Y-%m-%d"),
            recorded.format("%H:%M"),
        ));
    }
    out.push_str(&format!("Passage concerné : « {} »\n", task.excerpt));
    out.push_str(&format!(
        r#"
## Rendre compte dans koun

Cette tâche est l'élément {item_id} de koun. Requêtes vers `{url}`, avec l'en-tête `Authorization: Bearer $KOUN_AGENT_KEY` et un corps JSON :

- C'est fait : `POST /api/items/{item_id}/complete` avec `{{"reason": "<ce qui a été fait, en une phrase>"}}`.
- Impossible ou plus nécessaire : `POST /api/items/{item_id}/cancel` avec `{{"reason": "…"}}`.
"#
    ));
    if let Some(capture) = capture {
        let capture_id = capture.id;
        out.push_str(&format!(
            r#"- Une question pour l'utilisateur : `POST /api/captures/{capture_id}/question` avec `{{"question": "…"}}`.
- Un rappel, une tâche ou une note qui en découle : `POST /api/captures/{capture_id}/items` avec `{{"item": <élément>, "reason": "…"}}` (schéma : `GET /api/schema/item`).
"#
        ));
    }
    out.push_str("\nPuis termine cette tâche avec un résumé d'une ligne.\n");
    out
}
