use axum::{
    extract::{Path, State},
    response::Redirect,
};
use chrono::{DateTime, Utc};
use chrono_tz::Tz;
use maud::{DOCTYPE, Html, html};
use uuid::Uuid;

use crate::{
    AppState, actions,
    classify::{Insistence, Item},
    db::{self, CaptureStatus, EventKind},
    error::AppError,
    items::{self, Actor, ChangeAction, ItemChange, ItemKind, ItemRecord, ItemState},
    review::{self, ReviewStatus},
};

const STYLE: &str = r#"
:root { color-scheme: light dark; --muted: #888; --card: #8881; }
body { font-family: system-ui, sans-serif; max-width: 48rem; margin: 0 auto; padding: 1rem; }
a { color: inherit; }
header { display: flex; justify-content: space-between; align-items: baseline; gap: 1rem; }
.capture { display: block; text-decoration: none; background: var(--card); border-radius: .6rem; padding: .7rem .9rem; margin: .5rem 0; }
.meta { color: var(--muted); font-size: .85rem; display: flex; flex-wrap: wrap; gap: .6rem; align-items: center; }
.transcript { margin: .3rem 0 0; }
.badge { font-size: .75rem; padding: .1rem .5rem; border-radius: 1rem; background: #8883; }
.badge.done { background: #2a83; } .badge.needs_review { background: #e903; } .badge.failed { background: #e333; }
.events { list-style: none; padding: 0; }
.events li { border-left: 3px solid #8884; padding: .2rem .7rem; margin: .4rem 0; }
.events li.error { border-color: #e33; } .events li.action { border-color: #2a8; }
pre { font-size: .8rem; overflow-x: auto; white-space: pre-wrap; }
audio { width: 100%; margin: .5rem 0; }
.item { background: var(--card); border-radius: .6rem; padding: .7rem .9rem; margin: .5rem 0; }
.item p { margin: .3rem 0 0; }
.item.done strong, .item.cancelled strong { text-decoration: line-through; opacity: .6; }
.history { margin: .5rem 0 0; padding-left: 1rem; font-size: .85rem; color: var(--muted); }
.actions { display: flex; gap: .4rem; margin-top: .5rem; }
.actions form button { margin: 0; }
.doubt { color: #c80; }
.question { background: #e902; border-radius: .6rem; padding: .7rem .9rem; margin: .8rem 0; }
.review { border-left: 3px solid #48c; padding: .2rem .7rem; margin: .8rem 0; }
form { display: inline; }
form button { font-size: .9rem; padding: .4rem .8rem; margin: .8rem 0; }
.error { color: #e33; }
.login { display: flex; flex-direction: column; gap: .7rem; max-width: 20rem; margin: 4rem auto; }
.login input, .login button { font-size: 1rem; padding: .6rem; }
"#;

pub fn page(title: &str, content: Html) -> Html {
    html! {
        (DOCTYPE)
        html lang="fr" {
            head {
                meta charset="utf-8";
                meta name="viewport" content="width=device-width, initial-scale=1";
                title { (title) " · Koun" }
                style { (Html::from_already_escaped(STYLE.into())) }
            }
            body { (content) }
        }
    }
}

fn status_badge(status: CaptureStatus) -> Html {
    let (class, label) = match status {
        CaptureStatus::Received => ("received", "Reçu"),
        CaptureStatus::Transcribing => ("received", "Transcription…"),
        CaptureStatus::Classifying => ("received", "Analyse…"),
        CaptureStatus::Done => ("done", "✅ Traité"),
        CaptureStatus::NeedsReview => ("needs_review", "⚠️ À vérifier"),
        CaptureStatus::Failed => ("failed", "❌ Échec"),
    };
    html! { span class={ "badge " (class) } { (label) } }
}

fn event_class(kind: EventKind) -> &'static str {
    match kind {
        EventKind::Action => "action",
        EventKind::Error => "error",
        EventKind::Received | EventKind::Transcribed | EventKind::Classified => "",
    }
}

fn local(at: DateTime<Utc>, tz: Tz, format: &str) -> String {
    at.with_timezone(&tz).format(format).to_string()
}

pub async fn index(State(state): State<AppState>) -> Result<Html, AppError> {
    let captures = db::list_captures(&state.pool, 200).await?;
    Ok(page(
        "Captures",
        html! {
            header {
                h1 { "Captures" }
                @if state.reviewer.is_enabled() {
                    form method="post" action="/reviews/run" { button type="submit" { "🔎 Relire maintenant" } }
                }
            }
            @if captures.is_empty() { p class="meta" { "Aucune capture pour l'instant." } }
            @for capture in &captures {
                a class="capture" href={ "/captures/" (capture.id) } {
                    div class="meta" {
                        span { (capture.recorded_at.format("%d/%m %H:%M")) }
                        (status_badge(capture.status))
                        @if capture.question.is_some() { span { "❓ question" } }
                    }
                    @if let Some(transcript) = &capture.transcript {
                        p class="transcript" { (transcript) }
                    }
                    @if let Some(error) = &capture.error {
                        p class="transcript error" { (error) }
                    }
                }
            }
        },
    ))
}

fn actor_label(actor: Actor) -> &'static str {
    match actor {
        Actor::Classifier => "Tri rapide",
        Actor::Reviewer => "Relecteur",
        Actor::Agent => "Agent",
        Actor::User => "Vous",
    }
}

fn action_label(action: ChangeAction) -> &'static str {
    match action {
        ChangeAction::Created => "créé",
        ChangeAction::Updated => "modifié",
        ChangeAction::Completed => "fait",
        ChangeAction::Cancelled => "annulé",
        ChangeAction::Reopened => "rouvert",
    }
}

fn item_details(item: &Item) -> Html {
    html! {
        @match item {
            Item::Todo(todo) => {
                @if let Some(due) = todo.due { p { "Avant le " (due.date.format("%d/%m/%Y")) } }
            }
            Item::Reminder(reminder) => {
                p {
                    "Le " (reminder.at.at.format("%d/%m/%Y à %H:%M"))
                    @match reminder.insistence {
                        Insistence::Low => " · discret",
                        Insistence::Normal => "",
                        Insistence::Important => " · important",
                    }
                }
            }
            Item::Event(event) => {
                p {
                    "Le " (event.date.date.format("%d/%m/%Y"))
                    @if let Some(time) = event.time { " à " (time) }
                    @if let Some(minutes) = event.duration_minutes { " · " (minutes) " min" }
                    @if let Some(location) = &event.location { " · " (location) }
                }
            }
            Item::Note(note) => {
                p { (note.content) }
                @if !note.tags.is_empty() { p class="meta" { "# " (note.tags.join(", ")) } }
            }
            Item::Complex(complex) => { p { (complex.instructions) } }
        }
    }
}

fn item_card(record: &ItemRecord, changes: &[&ItemChange], tz: Tz) -> Html {
    let item = &record.item.0;
    let (icon, label) = match record.kind {
        ItemKind::Todo => ("☑️", "À faire"),
        ItemKind::Reminder => ("🔔", "Rappel"),
        ItemKind::Event => ("📅", "Événement"),
        ItemKind::Note => ("🧠", "Mémoire"),
        ItemKind::Complex => ("🤖", "Tâche pour les agents"),
    };
    let (state_class, state_label) = match record.state {
        ItemState::Active => ("active", None),
        ItemState::Done => ("done", Some("✅ fait")),
        ItemState::Cancelled => ("cancelled", Some("✖ annulé")),
    };
    html! {
        div class={ "item " (state_class) } {
            div class="meta" {
                span { (icon) " " (label) }
                @if let Some(state_label) = state_label { span class="badge" { (state_label) } }
                @if record.user_locked { span title="Modifié par vous : les agents n'y touchent plus" { "🔒" } }
            }
            strong { (item.title()) }
            (item_details(item))
            @if let Some(task_ref) = &record.task_ref { p class="meta" { "Confiée à l'agent : " (task_ref) } }
            @if record.state == ItemState::Active {
                @if let Some(doubt) = item.doubt() { p class="doubt" { "⚠️ " (doubt) } }
            }
            p class="meta" { "« " (item.excerpt()) " »" }
            ul class="history" {
                @for change in changes {
                    li {
                        (local(change.at, tz, "%d/%m %H:%M")) " · " (actor_label(change.actor)) " : " (action_label(change.action))
                        @if let Some(reason) = &change.reason { " — " (reason) }
                    }
                }
            }
            div class="actions" {
                @if record.state == ItemState::Active {
                    form method="post" action={ "/items/" (record.id) "/complete" } { button type="submit" { "✅ Fait" } }
                    form method="post" action={ "/items/" (record.id) "/cancel" } { button type="submit" { "✖ Annuler" } }
                } @else {
                    form method="post" action={ "/items/" (record.id) "/reopen" } { button type="submit" { "↺ Rouvrir" } }
                }
            }
        }
    }
}

pub async fn retry(State(state): State<AppState>, Path(id): Path<Uuid>) -> Result<Redirect, AppError> {
    actions::requeue_capture(&state, id.hyphenated()).await?;
    Ok(Redirect::to(&format!("/captures/{id}")))
}

pub async fn clear_question(State(state): State<AppState>, Path(id): Path<Uuid>) -> Result<Redirect, AppError> {
    actions::set_question(&state, id.hyphenated(), None).await?;
    Ok(Redirect::to(&format!("/captures/{id}")))
}

pub async fn item_action(
    State(state): State<AppState>,
    Path((id, action)): Path<(i64, String)>,
) -> Result<Redirect, AppError> {
    let item_state = match action.as_str() {
        "complete" => ItemState::Done,
        "cancel" => ItemState::Cancelled,
        "reopen" => ItemState::Active,
        _ => return Err(AppError::NotFound),
    };
    let record = actions::set_item_state(&state, Actor::User, id, item_state, None).await?;
    Ok(Redirect::to(&match record.capture_id {
        Some(capture_id) => format!("/captures/{capture_id}"),
        None => "/".to_owned(),
    }))
}

pub async fn run_review(State(state): State<AppState>) -> Redirect {
    state.wake_reviews.notify_one();
    Redirect::to("/")
}

pub async fn detail(State(state): State<AppState>, Path(id): Path<Uuid>) -> Result<Html, AppError> {
    let id = id.hyphenated();
    let tz = state.config.timezone;
    let capture = db::find_capture(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    let records = items::list_for_capture(&state.pool, id).await?;
    let changes = items::list_changes_for_capture(&state.pool, id).await?;
    let events = db::list_events(&state.pool, id).await?;
    let review = match capture.review_id {
        Some(review_id) => review::find(&state.pool, review_id).await?,
        None => None,
    };
    Ok(page(
        "Capture",
        html! {
            header {
                h1 { (capture.recorded_at.format("%d/%m/%Y %H:%M")) }
                a href="/" { "← Retour" }
            }
            (status_badge(capture.status))
            audio controls preload="metadata" src={ "/api/captures/" (capture.id) "/audio" } {}
            @if let Some(transcript) = &capture.transcript {
                h2 { "Transcription" }
                p { (transcript) }
            }
            @if let Some(error) = &capture.error {
                p class="error" { (error) }
            }
            @if let Some(question) = &capture.question {
                div class="question" {
                    strong { "❓ Le relecteur vous demande :" }
                    p { (question) }
                    form method="post" action={ "/captures/" (capture.id) "/question/clear" } {
                        button type="submit" { "C'est réglé" }
                    }
                }
            }
            @if let Some(review) = &review {
                div class="review" {
                    div class="meta" {
                        "🔎 Relecture #" (review.id)
                        @if let Some(reference) = &review.external_ref { " · " (reference) }
                        " · "
                        @match review.status {
                            ReviewStatus::Submitted => "en cours",
                            ReviewStatus::Done => "terminée",
                            ReviewStatus::Failed => "échec",
                        }
                    }
                    @if let Some(summary) = &review.summary { p { (summary) } }
                }
            }
            @if !records.is_empty() {
                h2 { "Éléments" }
                @for record in &records {
                    @let item_changes: Vec<&ItemChange> = changes.iter().filter(|c| c.item_id == record.id).collect();
                    (item_card(record, &item_changes, tz))
                }
            }
            @if matches!(capture.status, CaptureStatus::Done | CaptureStatus::NeedsReview | CaptureStatus::Failed) {
                form method="post" action={ "/captures/" (capture.id) "/retry" } {
                    button type="submit" { "↻ Relancer la transcription et l'analyse" }
                }
            }
            h2 { "Historique" }
            ul class="events" {
                @for event in &events {
                    li class=(event_class(event.kind)) {
                        div class="meta" { (local(event.at, tz, "%d/%m %H:%M:%S")) }
                        div { (event.message) }
                        @if let Some(data) = &event.data {
                            details {
                                summary { "Détails" }
                                pre { (serde_json::to_string_pretty(&data.0).unwrap_or_default()) }
                            }
                        }
                    }
                }
            }
        },
    ))
}
