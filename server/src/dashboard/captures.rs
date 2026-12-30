//! "Captures": what needs attention, the messages as a timeline, and the detail of one message.

use std::collections::HashMap;

use axum::extract::{Path, State};
use chrono::{DateTime, NaiveDate, Utc};
use maud::{Html, html};
use serde_json::Value;
use uuid::{Uuid, fmt::Hyphenated};

use super::{Clock, Nav, actor_name, fr, icon, icon_with_class, is_processing, kind_info, page, post_button, post_form, status_pill};
use crate::{
    AppState,
    classify::{Insistence, Item},
    db::{self, Capture, CaptureEvent, CaptureStatus, EventKind, Message},
    error::AppError,
    items::{self, Actor, ChangeAction, ItemChange, ItemKind, ItemRecord, ItemState},
    review::{self, Review, ReviewStatus},
};

/// Item chips shown under a message in the timeline; the others are counted.
const CHIPS: usize = 3;

fn recorded(capture: &Capture) -> DateTime<Utc> {
    capture.recorded_at.with_timezone(&Utc)
}

pub async fn captures(State(state): State<AppState>) -> Result<Html, AppError> {
    let clock = Clock::new(state.config.timezone);
    let list = db::list_captures(&state.pool, 200).await?;
    let ids: Vec<Hyphenated> = list.iter().map(|capture| capture.id).collect();
    let records = items::list_for_captures(&state.pool, &ids).await?;
    let mut by_capture: HashMap<Hyphenated, Vec<&ItemRecord>> = HashMap::new();
    for record in &records {
        if let Some(capture_id) = record.capture_id {
            by_capture.entry(capture_id).or_default().push(record);
        }
    }
    let reviewer = state.reviewer.is_enabled();
    let waiting = if reviewer { db::list_unreviewed(&state.pool).await?.len() } else { 0 };
    let running = reviewer && review::is_running(&state.pool).await?;
    let interval = state.config.review.interval.as_secs() / 60;

    // Oldest first: the longest waiting.
    let failed: Vec<&Capture> = list.iter().rev().filter(|c| c.status == CaptureStatus::Failed).collect();
    let questions: Vec<&Capture> = list.iter().rev().filter(|c| c.question.is_some()).collect();
    let review_bar = running || waiting > 0;

    let mut days: Vec<(NaiveDate, Vec<&Capture>)> = Vec::new();
    for capture in &list {
        let date = clock.local(recorded(capture)).date_naive();
        match days.last_mut() {
            Some((day, captures)) if *day == date => captures.push(capture),
            _ => days.push((date, vec![capture])),
        }
    }

    let content = html! {
        div class="page-head" {
            h1 { "Captures" }
            p class="subtitle" { "Vos messages vocaux et ce que Koun en a fait." }
        }
        @if review_bar || !failed.is_empty() || !questions.is_empty() {
            div class="overview" {
                @if review_bar {
                    div class="review-bar" {
                        @if running {
                            (icon_with_class("loader", "icon spin"))
                            div class="text" { "Le relecteur relit les messages…" }
                        } @else {
                            (icon("sparkles"))
                            div class="text" {
                                strong { (waiting) (if waiting > 1 { " captures" } else { " capture" }) }
                                (if waiting > 1 { " attendent" } else { " attend" }) " le relecteur."
                                span class="hint" { "Il passe toutes les " (interval) " minutes." }
                            }
                            (post_button("/reviews/run", "btn btn-sm", "Relire maintenant", html! { "Relire maintenant" }))
                        }
                    }
                }
                @for capture in &failed {
                    a class="attention failed" href={ "/captures/" (capture.id) } {
                        div class="kicker" { (icon("alert")) "Échec du traitement" time { (clock.moment(recorded(capture))) } }
                        p class="attention-text" { (capture.error.as_deref().unwrap_or("Erreur inconnue")) }
                    }
                }
                @for capture in &questions {
                    a class="attention" href={ "/captures/" (capture.id) } {
                        div class="kicker" { (icon("question")) "Le relecteur demande" time { (clock.moment(recorded(capture))) } }
                        p class="attention-text" { (capture.question.as_deref().unwrap_or_default()) }
                    }
                }
            }
        }
        div class="history-head" {
            h2 { "Historique" }
            span class="hint" { (list.len()) (if list.len() > 1 { " messages" } else { " message" }) }
        }
        @if list.is_empty() {
            p class="empty" { "Aucun message pour l'instant." }
        } @else {
            ol class="tl" {
                @for (date, captures) in &days {
                    li class="tl-day" { (fr::capitalize(&fr::relative_day(*date, clock.today()))) }
                    @for capture in captures {
                        (timeline_entry(capture, by_capture.get(&capture.id).map_or(&[][..], Vec::as_slice), &clock))
                    }
                }
            }
        }
    };
    Ok(page("Captures", Nav::Captures, content))
}

fn timeline_entry(capture: &Capture, records: &[&ItemRecord], clock: &Clock) -> Html {
    let dot = match capture.status {
        CaptureStatus::Done => "done",
        CaptureStatus::NeedsReview => "review",
        CaptureStatus::Failed => "failed",
        CaptureStatus::Received | CaptureStatus::Transcribing | CaptureStatus::Classifying => "processing",
    };
    let shown: Vec<&&ItemRecord> = records.iter().filter(|record| record.state != ItemState::Cancelled).collect();
    html! {
        li class={ "tl-entry " (dot) } {
            time { (clock.local(recorded(capture)).format("%H:%M")) }
            a class="tl-card" href={ "/captures/" (capture.id) } {
                @if capture.status != CaptureStatus::Done { (status_pill(capture.status)) }
                (entry_text(capture))
                @if !shown.is_empty() {
                    div class="chips" {
                        @for record in shown.iter().take(CHIPS) {
                            @let (kind, icon_name, _) = kind_info(record.kind);
                            span class={ "chip kind-" (kind) @if record.state == ItemState::Done { " closed" } } {
                                (icon(icon_name)) span { (record.item.title()) }
                            }
                        }
                        @if shown.len() > CHIPS {
                            span class="chip more" { span { "+" (shown.len() - CHIPS) } }
                        }
                    }
                }
            }
        }
    }
}

fn entry_text(capture: &Capture) -> Html {
    let pending = |text: &str| html! { p class="entry-text pending" { (text) } };
    match capture.status {
        CaptureStatus::Received => pending("En attente de transcription…"),
        CaptureStatus::Transcribing => pending("Transcription en cours…"),
        CaptureStatus::Classifying => html! {
            p class="entry-text" { (capture.transcript.as_deref().unwrap_or_default()) }
        },
        CaptureStatus::Failed => html! { p class="entry-text error" { (capture.error.as_deref().unwrap_or("Erreur inconnue")) } },
        CaptureStatus::Done | CaptureStatus::NeedsReview => match capture.transcript.as_deref().filter(|t| !t.trim().is_empty()) {
            Some(transcript) => html! { p class="entry-text" { (transcript) } },
            None => pending("Aucune parole détectée."),
        },
    }
}

/// Everything a capture's page shows.
struct Detail {
    capture: Capture,
    records: Vec<ItemRecord>,
    changes: Vec<ItemChange>,
    events: Vec<CaptureEvent>,
    messages: Vec<Message>,
    review: Option<Review>,
    /// How many captures the review covered, this one included.
    batch_size: usize,
    reviewer: bool,
}

pub async fn capture(State(state): State<AppState>, Path(id): Path<Uuid>) -> Result<Html, AppError> {
    let id = id.hyphenated();
    let clock = Clock::new(state.config.timezone);
    let capture = db::find_capture(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    let review = match capture.review_id {
        Some(review_id) => review::find(&state.pool, review_id).await?,
        None => None,
    };
    let batch_size = match &review {
        Some(review) => db::list_review_captures(&state.pool, review.id).await?.len(),
        None => 0,
    };
    let detail = Detail {
        records: items::list_for_capture(&state.pool, id).await?,
        changes: items::list_changes_for_capture(&state.pool, id).await?,
        events: db::list_events(&state.pool, id).await?,
        messages: db::list_messages(&state.pool, id).await?,
        capture,
        review,
        batch_size,
        reviewer: state.reviewer.is_enabled(),
    };
    let recorded = clock.local(recorded(&detail.capture));
    let title = format!("Capture du {}", recorded.format("%d/%m à %H:%M"));
    Ok(page(&title, Nav::Captures, detail_content(&detail, &clock)))
}

fn detail_content(detail: &Detail, clock: &Clock) -> Html {
    let capture = &detail.capture;
    let recorded = clock.local(recorded(capture));
    let heading = format!("{}, {}", fr::capitalize(&fr::long_date(recorded.date_naive(), clock.today())), recorded.format("%H:%M"));
    html! {
        a class="back" href="/captures" { (icon("back")) "Captures" }
        div class="detail-head" {
            h1 { (heading) }
            div class="detail-meta" {
                (status_pill(capture.status))
                span class="fact" { (icon("clock")) "Reçu à " (clock.local(capture.received_at).format("%H:%M")) }
                @if let Some(review) = detail.review.as_ref().filter(|r| r.status == ReviewStatus::Done) {
                    @if let Some(at) = review.completed_at {
                        span class="fact" { (icon("sparkles")) "Relu " (clock.moment(at)) }
                    }
                }
            }
        }
        @if is_processing(capture.status) { (steps(capture.status, detail.reviewer)) }
        @if capture.status == CaptureStatus::Failed {
            section class="callout danger" {
                div class="callout-title" { (icon("alert")) "Le traitement a échoué" }
                p class="callout-body small" { (capture.error.as_deref().unwrap_or("Erreur inconnue")) }
                div class="callout-actions" {
                    (post_button(&format!("/captures/{}/retry", capture.id), "btn btn-primary", "Relancer", html! { (icon("refresh")) "Relancer" }))
                    @let delete = format!("/captures/{}/delete", capture.id);
                    form class="inline" method="post" action=(delete) hx-post=(delete) hx-swap="none" hx-disabled-elt="find button"
                        hx-confirm="Supprimer ce message et son audio ? Ce n'est pas réversible." {
                        button class="btn btn-cancel" type="submit" { (icon("trash")) "Supprimer" }
                    }
                    span class="hint" {
                        "Relancer garde l'audio. Supprimer, si le message ne contient rien d'utile."
                        @if detail.reviewer { " Ou écrivez plus bas ce que vous vouliez dire : le relecteur s'en charge." }
                    }
                }
            }
        }
        @if let Some(question) = &capture.question { (question_callout(capture.id, question)) }

        h2 class="section-title" { "Message" }
        div class="card" {
            div class="player" {
                audio controls preload="metadata" src={ "/api/captures/" (capture.id) "/audio" } {}
            }
            (transcript(capture))
            @if let Some(review) = &detail.review {
                @if let Some(summary) = &review.summary {
                    div class="review-note" {
                        (icon("sparkles"))
                        div { span class="who" { "Relecture du lot #" (review.id) } (summary) }
                    }
                }
            }
        }

        @if !detail.records.is_empty() {
            h2 class="section-title" { "Ce que Koun en a fait " span class="count" { (detail.records.len()) } }
            div class="items" {
                @for record in &detail.records {
                    @let changes: Vec<&ItemChange> = detail.changes.iter().filter(|c| c.item_id == record.id).collect();
                    (item_card(record, &changes, clock))
                }
            }
        }

        (conversation(detail, clock))

        h2 class="section-title" { "Coulisses" }
        div class="analyses" {
            @if let Some(event) = detail.events.iter().rev().find(|e| e.kind == EventKind::Classified && e.data.is_some()) {
                (fast_pass(event, clock))
            }
            @if let Some(review) = &detail.review { (review_pass(review, detail, clock)) }
            (journal(&detail.events, clock))
            @if !is_processing(capture.status) {
                div class="card more-actions" {
                    span class="hint" { "Retranscrire l'audio et refaire les deux analyses depuis le début." }
                    (post_button(&format!("/captures/{}/retry", capture.id), "btn btn-sm", "Relancer", html! { (icon("refresh")) "Relancer" }))
                }
            }
        }
    }
}

/// Where the first pass is: received, transcription, analysis, then review.
fn steps(status: CaptureStatus, reviewer: bool) -> Html {
    let current = match status {
        CaptureStatus::Classifying => 2,
        _ => 1,
    };
    let mut names = vec!["Reçu", "Transcription", "Analyse"];
    if reviewer {
        names.push("Relecture");
    }
    html! {
        ol class="steps" aria-label="Traitement" style={ "grid-template-columns: repeat(" (names.len()) ", 1fr)" } {
            @for (index, name) in names.iter().enumerate() {
                li class=(match index.cmp(&current) {
                    std::cmp::Ordering::Less => "step done",
                    std::cmp::Ordering::Equal => "step current",
                    std::cmp::Ordering::Greater => "step",
                }) { (name) }
            }
        }
    }
}

fn transcript(capture: &Capture) -> Html {
    match capture.transcript.as_deref() {
        Some(text) if !text.trim().is_empty() => html! { p class="transcript" { (text) } },
        Some(_) => html! { p class="transcript pending" { "Aucune parole détectée." } },
        None if is_processing(capture.status) => html! { p class="transcript pending" { "La transcription arrive dans quelques secondes…" } },
        None if capture.error.is_some() => html! { p class="transcript pending" { "Pas de transcription : le traitement a échoué." } },
        None => html! { p class="transcript pending" { "Pas encore de transcription." } },
    }
}

fn question_callout(capture_id: Hyphenated, question: &str) -> Html {
    html! {
        section class="callout" {
            div class="callout-title" { (icon("question")) "Le relecteur vous demande" }
            p class="callout-body" { (question) }
            // The answer is a message to the reviewer, which reads it right away.
            (post_form(&format!("/captures/{capture_id}/message"), "answer", html! {
                textarea class="input" name="text" rows="2" placeholder="Votre réponse… (par exemple « le 8 »)" aria-label="Votre réponse" required {}
                div class="answer-actions" {
                    button class="btn btn-primary" type="submit" { (icon("send")) "Répondre" }
                }
            }))
            div class="answer-skip" {
                (post_button(&format!("/captures/{capture_id}/question/clear"), "btn-link", "Ignorer la question", html! { "Ignorer la question" }))
            }
        }
    }
}

/// The conversation with the reviewer, and the field to write to it: a correction, a detail, a request.
fn conversation(detail: &Detail, clock: &Clock) -> Html {
    let capture = &detail.capture;
    let open = detail.reviewer;
    if !open && detail.messages.is_empty() {
        return Html::default();
    }
    // The user's last message, not answered yet: waiting for the review, or being read.
    let waiting = detail.messages.last().is_some_and(|last| {
        last.author == Actor::User
            && (last.review_id.is_none()
                || detail.review.as_ref().is_some_and(|r| r.status == ReviewStatus::Submitted && Some(r.id) == last.review_id))
    });
    html! {
        h2 class="section-title" { "Échanges avec le relecteur" }
        div class="card conversation" {
            @if detail.messages.is_empty() {
                p class="hint" {
                    "Une erreur, un détail en plus, autre chose à faire ? Écrivez-le ici : le relecteur reprend le message "
                    "avec tout son historique, corrige et vous répond."
                }
            } @else {
                div class="exchange" {
                    @for message in &detail.messages {
                        @let mine = message.author == Actor::User;
                        div class=(if mine { "msg a" } else { "msg q" }) {
                            p { (message.text) }
                            small {
                                (if mine { "Vous" } else { actor_name(message.author) })
                                @if message.question { " · question" }
                                " · " (clock.moment(message.at))
                            }
                        }
                    }
                }
            }
            @if waiting {
                p class="thinking" {
                    (icon_with_class("loader", "icon spin"))
                    @if is_processing(capture.status) { "Le relecteur lira votre message une fois le traitement fini…" }
                    @else { "Le relecteur lit votre message…" }
                }
            }
            @if open {
                (post_form(&format!("/captures/{}/message", capture.id), "answer", html! {
                    textarea class="input" name="text" rows="2" placeholder="Corriger, préciser, demander autre chose…"
                        aria-label="Votre message au relecteur" required {}
                    div class="answer-actions" {
                        button class="btn btn-primary" type="submit" { (icon("send")) "Envoyer" }
                    }
                }))
            }
        }
    }
}

fn item_card(record: &ItemRecord, changes: &[&ItemChange], clock: &Clock) -> Html {
    let item = &record.item.0;
    let (kind, icon_name, label) = kind_info(record.kind);
    let label = if record.kind == ItemKind::Complex { "Tâche pour un agent" } else { label };
    let active = record.state == ItemState::Active;
    let id = record.id;
    html! {
        article class={ "item kind-" (kind) @if !active { " closed" } } {
            div class="item-icon" { (icon(icon_name)) }
            div class="item-body" {
                div class="item-kind" {
                    (label)
                    @if item.is_important() { span class="tag important" { (icon("zap")) "Important" } }
                    @match record.state {
                        ItemState::Done => span class="tag done" { (icon("check")) "Fait" },
                        ItemState::Cancelled => span class="tag" { (icon("x")) "Annulé" },
                        ItemState::Active => {},
                    }
                    @if record.user_locked {
                        span class="tag" title="Vous l'avez modifié : les agents n'y touchent plus" { (icon("lock")) "Vous" }
                    }
                    @if let Some(task_ref) = &record.task_ref { span class="tag" { (task_ref) } }
                }
                h3 class="item-title" { (item.title()) }
                (item_facts(item, clock))
                @match item {
                    Item::Note(note) => p class="item-content" { (note.content) },
                    Item::Complex(task) => p class="item-content" { (task.instructions) },
                    _ => {},
                }
                @if active {
                    @if let Some(doubt) = item.doubt() { div class="doubt" { (icon("alert")) span { (doubt) } } }
                }
                @if !item.excerpt().trim().is_empty() { p class="excerpt" { "« " (item.excerpt()) " »" } }
                div class="item-foot" {
                    details class="disclosure" id={ "history-" (id) } {
                        summary { (icon_with_class("chevron", "icon chev")) "Historique · " (changes.len()) }
                        ol class="timeline" {
                            @for change in changes { (change_line(change, clock)) }
                        }
                    }
                    div class="item-actions" {
                        @if active {
                            @if record.kind != ItemKind::Complex {
                                (post_button(&format!("/items/{id}/complete"), "btn btn-sm btn-done", "Fait", html! { (icon("check")) "Fait" }))
                            }
                            (post_button(&format!("/items/{id}/cancel"), "btn btn-sm btn-cancel", "Annuler", html! { (icon("x")) "Annuler" }))
                        } @else {
                            (post_button(&format!("/items/{id}/reopen"), "btn btn-sm", "Rouvrir", html! { (icon("undo")) "Rouvrir" }))
                        }
                    }
                }
            }
        }
    }
}

fn item_facts(item: &Item, clock: &Clock) -> Html {
    let today = clock.today();
    html! {
        div class="item-facts" {
            @match item {
                Item::Todo(todo) => {
                    @if let Some(due) = todo.due {
                        span class="fact" { (icon("clock")) "Pour le " strong { (fr::weekday_date(due.date, today)) } }
                    }
                }
                Item::Reminder(reminder) => {
                    span class="fact" {
                        (icon("clock"))
                        strong { (fr::weekday_date(reminder.at.at.date(), today)) " à " (reminder.at.at.format("%H:%M")) }
                    }
                    @if matches!(reminder.insistence, Insistence::Low) { span class="fact" { "discret, sans notification" } }
                }
                Item::Event(event) => {
                    span class="fact" {
                        (icon("event"))
                        strong { (fr::weekday_date(event.date.date, today)) @if let Some(time) = event.time { " à " (time) } }
                    }
                    @if let Some(minutes) = event.duration_minutes { span class="fact" { (icon("clock")) (fr::duration(minutes)) } }
                    @if let Some(location) = &event.location { span class="fact" { (icon("pin")) (location) } }
                }
                Item::Note(note) => {
                    @if !note.tags.is_empty() { span class="fact" { (icon("tag")) (note.tags.join(", ")) } }
                }
                Item::Complex(_) => {}
            }
        }
    }
}

fn change_line(change: &ItemChange, clock: &Clock) -> Html {
    let class = match change.actor {
        Actor::User => "actor-user",
        Actor::Agent => "actor-agent",
        Actor::Reviewer => "actor-reviewer",
        Actor::Classifier => "actor-classifier",
    };
    let verb = match change.action {
        ChangeAction::Created => "créé",
        ChangeAction::Updated => "modifié",
        ChangeAction::Completed => "marqué fait",
        ChangeAction::Cancelled => "annulé",
        ChangeAction::Reopened => "rouvert",
    };
    let auxiliary = if change.actor == Actor::User { "avez" } else { "a" };
    html! {
        li class=(class) {
            div class="line" {
                span class="who" { (actor_name(change.actor)) }
                span { (auxiliary) " " (verb) }
                time { (clock.moment(change.at)) }
            }
            @if let Some(reason) = &change.reason { p class="reason" { (reason) } }
        }
    }
}

/// A model's raw answer, pretty when it is JSON.
fn raw(value: &Value) -> String {
    let parsed = value.as_str().and_then(|text| serde_json::from_str::<Value>(text).ok());
    match (parsed, value) {
        (Some(json), _) => serde_json::to_string_pretty(&json).unwrap_or_default(),
        (None, Value::String(text)) => text.clone(),
        (None, other) => serde_json::to_string_pretty(other).unwrap_or_default(),
    }
}

fn reasoning_block(reasoning: Option<&str>) -> Html {
    html! {
        div {
            h4 { "Raisonnement" }
            @match reasoning.filter(|r| !r.trim().is_empty()) {
                Some(reasoning) => div class="thought" { (reasoning.trim()) },
                None => p class="note" { "Le modèle n'a pas partagé son raisonnement." },
            }
        }
    }
}

fn raw_block(output: Option<String>) -> Html {
    let Some(output) = output.filter(|o| !o.trim().is_empty()) else { return Html::default() };
    html! {
        details class="disclosure raw-answer" {
            summary { (icon_with_class("chevron", "icon chev")) "Réponse brute du modèle" }
            pre class="raw" { (output) }
        }
    }
}

fn fast_pass(event: &CaptureEvent, clock: &Clock) -> Html {
    let data = event.data.as_ref().map(|data| &data.0);
    let reasoning = data.and_then(|d| d.get("reasoning")).and_then(Value::as_str);
    let output = data.and_then(|d| d.get("model_output")).map(raw);
    html! {
        details class="analysis fast" id="analysis-fast" {
            summary {
                span class="analysis-icon" { (icon("zap")) }
                span {
                    span class="analysis-title" { "Tri rapide" }
                    span class="analysis-sub" { (clock.moment(event.at)) " · " (event.message) }
                }
                (icon_with_class("chevron", "icon chev"))
            }
            div class="analysis-body" {
                (reasoning_block(reasoning))
                (raw_block(output))
            }
        }
    }
}

/// What the reviewer changed on this capture, from the event its review left.
fn review_outcome(review: &Review, detail: &Detail) -> (Vec<String>, Vec<String>) {
    let strings = |value: Option<&Value>| -> Vec<String> {
        value.and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(str::to_owned).collect()
    };
    let Some(data) = detail
        .events
        .iter()
        .rev()
        .filter(|event| event.at >= review.created_at)
        .find_map(|event| event.data.as_ref().filter(|data| data.0.get("applied").is_some()))
    else {
        return (Vec::new(), Vec::new());
    };
    // "élément 72 corrigé — …" reads better with the item's title.
    let named = |text: String| {
        detail.records.iter().fold(text, |text, record| {
            text.replace(&format!("élément {} ", record.id), &format!("« {} » ", record.item.title()))
        })
    };
    let applied = strings(data.0.get("applied")).into_iter().map(named).collect();
    let refused = strings(data.0.get("refused")).into_iter().map(named).collect();
    (applied, refused)
}

fn review_pass(review: &Review, detail: &Detail, clock: &Clock) -> Html {
    let others = detail.batch_size.saturating_sub(1);
    let (applied, refused) = review_outcome(review, detail);
    html! {
        details class="analysis review" id="analysis-review" open {
            summary {
                span class="analysis-icon" { (icon("brain")) }
                span {
                    span class="analysis-title" { "Relecture" }
                    span class="analysis-sub" {
                        "lot #" (review.id) " · " (clock.moment(review.completed_at.unwrap_or(review.created_at)))
                        @match review.status {
                            ReviewStatus::Submitted => " · en cours…",
                            ReviewStatus::Failed => " · échec",
                            ReviewStatus::Done => "",
                        }
                        @if others > 0 { " · avec " (others) (if others > 1 { " autres messages" } else { " autre message" }) }
                    }
                }
                (icon_with_class("chevron", "icon chev"))
            }
            div class="analysis-body" {
                @if let Some(error) = &review.error { p class="form-error" { (icon("alert")) (error) } }
                @if review.status == ReviewStatus::Done {
                    div {
                        h4 { "Ce qu'il a changé" }
                        @if applied.is_empty() && refused.is_empty() {
                            p class="note" { "Rien : tout était juste." }
                        } @else {
                            ul class="changes" {
                                @for change in &applied { li { (icon_with_class("check", "icon ok")) span { (change) } } }
                                @for change in &refused { li { (icon_with_class("lock", "icon no")) span { (change) } } }
                            }
                        }
                    }
                }
                @if review.status != ReviewStatus::Submitted {
                    (reasoning_block(review.reasoning.as_deref()))
                    (raw_block(review.output.as_deref().map(|output| raw(&Value::String(output.to_owned())))))
                }
            }
        }
    }
}

fn journal(events: &[CaptureEvent], clock: &Clock) -> Html {
    html! {
        details class="analysis log" id="journal" {
            summary {
                span class="analysis-icon" { (icon("history")) }
                span {
                    span class="analysis-title" { "Journal" }
                    span class="analysis-sub" { (events.len()) (if events.len() > 1 { " événements" } else { " événement" }) }
                }
                (icon_with_class("chevron", "icon chev"))
            }
            div class="analysis-body journal" {
                ol class="timeline" {
                    @for event in events {
                        li class=(match event.kind {
                            EventKind::Error => "ev-error",
                            EventKind::Action => "ev-action",
                            EventKind::Received | EventKind::Transcribed | EventKind::Classified => "",
                        }) {
                            div class="line" {
                                span { (event.message) }
                                time { (clock.local(event.at).format("%d/%m %H:%M:%S")) }
                            }
                            // The first pass's data is shown above.
                            @if event.kind != EventKind::Classified {
                                @if let Some(data) = &event.data {
                                    details class="disclosure" {
                                        summary { "Détails" }
                                        pre { (serde_json::to_string_pretty(&data.0).unwrap_or_default()) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
