//! The web dashboard, in French. Pages are rendered here; htmx sends the forms without leaving the page,
//! and `assets/koun.js` reloads the page content whenever the server announces a change.

mod agenda;
mod captures;
mod connect;
mod fr;
mod home;

use std::{
    collections::HashMap,
    hash::{DefaultHasher, Hash, Hasher},
    sync::LazyLock,
};

pub use agenda::agenda;
use axum::{
    Form,
    extract::{Path, State},
    http::{HeaderMap, StatusCode, Uri, header},
    response::{IntoResponse, Redirect, Response},
};
pub use captures::{capture, captures};
use chrono::{DateTime, FixedOffset, NaiveDate, Utc};
use chrono_tz::Tz;
pub use connect::connect;
pub use home::home;
use maud::{DOCTYPE, Html, html};
use serde::Deserialize;
use uuid::{Uuid, fmt::Hyphenated};

use crate::{
    AppState, actions,
    classify::Item,
    db::{self, CaptureStatus},
    error::AppError,
    items::{Actor, ItemKind, ItemRecord, ItemState},
};

const ASSETS: [(&str, &str, &str); 4] = [
    ("style.css", "text/css; charset=utf-8", include_str!("../../assets/style.css")),
    ("icons.svg", "image/svg+xml", include_str!("../../assets/icons.svg")),
    ("htmx.min.js", "text/javascript; charset=utf-8", include_str!("../../assets/htmx-2.0.11.min.js")),
    ("koun.js", "text/javascript; charset=utf-8", include_str!("../../assets/koun.js")),
];

/// Changes with the assets, so browsers can keep them forever.
static ASSETS_VERSION: LazyLock<String> = LazyLock::new(|| {
    let mut hasher = DefaultHasher::new();
    ASSETS.hash(&mut hasher);
    format!("{:08x}", hasher.finish() as u32)
});

fn asset_url(name: &str) -> String {
    format!("/assets/{name}?v={}", *ASSETS_VERSION)
}

/// Served without login: the login page needs them.
pub async fn asset(Path(name): Path<String>) -> Response {
    match ASSETS.iter().find(|(file, ..)| *file == name) {
        Some((_, mime, content)) => {
            ([(header::CONTENT_TYPE, *mime), (header::CACHE_CONTROL, "public, max-age=31536000, immutable")], *content)
                .into_response()
        }
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

/// An icon of `assets/icons.svg`.
fn icon(name: &str) -> Html {
    icon_with_class(name, "icon")
}

fn icon_with_class(name: &str, class: &str) -> Html {
    Html::from_already_escaped(format!(
        r#"<svg class="{class}" aria-hidden="true"><use href="{}#{name}"/></svg>"#,
        asset_url("icons.svg")
    ))
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Nav {
    Now,
    Agenda,
    Captures,
    Connect,
}

fn head(title: &str) -> Html {
    html! {
        meta charset="utf-8";
        meta name="viewport" content="width=device-width, initial-scale=1";
        title { (title) " · Koun" }
        link rel="stylesheet" href=(asset_url("style.css"));
    }
}

fn brand() -> Html {
    html! { span class="brand-mark" { (icon("mic")) } "Koun" }
}

pub fn page(title: &str, nav: Nav, content: Html) -> Html {
    let link = |href: &str, icon_name: &str, label: &str, target: Nav| {
        html! {
            a class="nav-link" href=(href) aria-current=[(nav == target).then_some("page")] {
                (icon(icon_name)) span class="label" { (label) }
            }
        }
    };
    html! {
        (DOCTYPE)
        html lang="fr" {
            head {
                (head(title))
                // Before the first paint: the agenda's phone layout (drawer, swipes) needs koun.js.
                script { (Html::from_already_escaped(r#"document.documentElement.classList.add("js")"#.to_owned())) }
                script defer src=(asset_url("htmx.min.js")) {}
                script defer src=(asset_url("koun.js")) {}
            }
            body class=[(nav == Nav::Agenda).then_some("wide")] {
                header class="topbar" {
                    div class="topbar-inner" {
                        a class="brand" href="/" { (brand()) }
                        nav {
                            (link("/", "sun", "Maintenant", Nav::Now))
                            (link("/agenda", "event", "Agenda", Nav::Agenda))
                            (link("/captures", "inbox", "Captures", Nav::Captures))
                            (link("/connect", "smartphone", "Connecter l'iPhone", Nav::Connect))
                        }
                    }
                }
                main { (content) }
            }
        }
    }
}

/// A page without the menu or the live updates: the login.
pub fn bare_page(title: &str, content: Html) -> Html {
    html! {
        (DOCTYPE)
        html lang="fr" {
            head { (head(title)) }
            body { (content) }
        }
    }
}

pub fn login_panel(failed: bool) -> Html {
    bare_page(
        "Connexion",
        html! {
            main class="login" {
                form class="login-panel" method="post" action="/login" {
                    div class="brand" { (brand()) }
                    div class="card login-card" {
                        div class="field" {
                            label for="key" { "Clé d'accès" }
                            input class="input" id="key" type="password" name="key" autocomplete="current-password" autofocus required;
                            span class="hint" { "La valeur de " code { "KOUN_API_KEY" } "." }
                        }
                        @if failed {
                            p class="form-error" { (icon("alert")) "Clé incorrecte." }
                        }
                        button class="btn btn-primary" type="submit" { "Entrer" }
                    }
                }
            }
        },
    )
}

/// A form that posts with htmx (the page content then reloads) or, without JavaScript, normally.
fn post_form(action: &str, class: &str, content: Html) -> Html {
    html! {
        form class=(class) method="post" action=(action) hx-post=(action) hx-swap="none" hx-disabled-elt="find button" {
            (content)
        }
    }
}

/// A form with a single button.
fn post_button(action: &str, class: &str, title: &str, content: Html) -> Html {
    post_form(action, "inline", html! { button class=(class) type="submit" title=(title) aria-label=(title) { (content) } })
}

/// Where a form goes once done. With htmx: nowhere, it tells the page to reload its content. Without:
/// back to the page it was sent from.
fn after_form(headers: &HeaderMap, fallback: &str) -> Response {
    if headers.contains_key("hx-request") {
        return (StatusCode::NO_CONTENT, [("hx-trigger", "koun:changed")]).into_response();
    }
    let back = headers
        .get(header::REFERER)
        .and_then(|referer| referer.to_str().ok()?.parse::<Uri>().ok())
        .and_then(|uri| uri.path_and_query().map(|path| path.as_str().to_owned()))
        .unwrap_or_else(|| fallback.to_owned());
    Redirect::to(&back).into_response()
}

pub async fn item_action(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path((id, action)): Path<(i64, String)>,
) -> Result<Response, AppError> {
    let item_state = match action.as_str() {
        "complete" => ItemState::Done,
        "cancel" => ItemState::Cancelled,
        "reopen" => ItemState::Active,
        _ => return Err(AppError::NotFound),
    };
    actions::set_item_state(&state, Actor::User, id, item_state, None).await?;
    Ok(after_form(&headers, "/"))
}

pub async fn retry(State(state): State<AppState>, headers: HeaderMap, Path(id): Path<Uuid>) -> Result<Response, AppError> {
    actions::requeue_capture(&state, id.hyphenated()).await?;
    Ok(after_form(&headers, &format!("/captures/{id}")))
}

pub async fn delete(State(state): State<AppState>, headers: HeaderMap, Path(id): Path<Uuid>) -> Result<Response, AppError> {
    actions::delete_failed_capture(&state, id.hyphenated()).await?;
    // Its page is gone: back to the list.
    if headers.contains_key("hx-request") {
        return Ok((StatusCode::NO_CONTENT, [("hx-redirect", "/captures")]).into_response());
    }
    Ok(Redirect::to("/captures").into_response())
}

pub async fn clear_question(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<Uuid>,
) -> Result<Response, AppError> {
    actions::set_question(&state, Actor::User, id.hyphenated(), None).await?;
    Ok(after_form(&headers, &format!("/captures/{id}")))
}

#[derive(Deserialize)]
pub struct MessageForm {
    text: String,
}

pub async fn message(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<Uuid>,
    Form(form): Form<MessageForm>,
) -> Result<Response, AppError> {
    actions::send_message(&state, id.hyphenated(), &form.text).await?;
    Ok(after_form(&headers, &format!("/captures/{id}")))
}

pub async fn run_review(State(state): State<AppState>, headers: HeaderMap) -> Response {
    state.wake_reviews.notify_one();
    after_form(&headers, "/captures")
}

/// What a page needs to write times: now, in the user's time zone, and when the captures behind the
/// items shown were recorded.
struct Clock {
    tz: Tz,
    utc: DateTime<Utc>,
    now: DateTime<Tz>,
    recorded: HashMap<Hyphenated, DateTime<FixedOffset>>,
}

impl Clock {
    fn new(tz: Tz) -> Self {
        let utc = Utc::now();
        Self { tz, utc, now: utc.with_timezone(&tz), recorded: HashMap::new() }
    }

    /// Looks up when the captures of `records` were recorded.
    async fn load_sources<'a>(
        &mut self,
        pool: &sqlx::SqlitePool,
        records: impl IntoIterator<Item = &'a ItemRecord>,
    ) -> sqlx::Result<()> {
        let ids: Vec<Hyphenated> = records.into_iter().filter_map(|record| record.capture_id).collect();
        self.recorded = db::recorded_times(pool, &ids).await?;
        Ok(())
    }

    fn today(&self) -> NaiveDate {
        self.now.date_naive()
    }

    fn local(&self, at: DateTime<Utc>) -> DateTime<Tz> {
        at.with_timezone(&self.tz)
    }

    /// "09:53", "hier, 09:53"…
    fn moment(&self, at: DateTime<Utc>) -> String {
        fr::moment(self.local(at), self.today())
    }

    /// "HH:MM" now.
    fn time(&self) -> String {
        self.now.format("%H:%M").to_string()
    }

    /// What a task line says besides its kind: where and how long for events, and the message it comes from.
    fn details(&self, record: &ItemRecord) -> Vec<String> {
        let mut details = Vec::new();
        if let Item::Event(event) = &record.item.0 {
            details.extend(event.duration_minutes.map(fr::duration));
            details.extend(event.location.clone());
        }
        let recorded = record.capture_id.and_then(|id| self.recorded.get(&id));
        details.extend(recorded.map(|at| fr::source(at.with_timezone(&self.tz), self.today())));
        details
    }
}

/// CSS class suffix, icon and label of a kind.
fn kind_info(kind: ItemKind) -> (&'static str, &'static str, &'static str) {
    match kind {
        ItemKind::Todo => ("todo", "todo", "À faire"),
        ItemKind::Reminder => ("reminder", "reminder", "Rappel"),
        ItemKind::Event => ("event", "event", "Événement"),
        ItemKind::Note => ("note", "note", "Mémoire"),
        ItemKind::Complex => ("agent", "agent", "Agent"),
    }
}

/// Timed items first, in time order, then the ones for the whole day: they are the ones to fit in.
fn timed_first<'a>(records: impl IntoIterator<Item = &'a ItemRecord>) -> Vec<&'a ItemRecord> {
    let (mut timed, untimed): (Vec<_>, Vec<_>) = records.into_iter().partition(|record| record.due_time.is_some());
    timed.extend(untimed);
    timed
}

/// Active and late: a todo or reminder whose day, or time today, has passed. Events are over, not late.
fn is_late(record: &ItemRecord, clock: &Clock) -> bool {
    let Some(date) = record.due_date else { return false };
    record.state == ItemState::Active
        && matches!(record.kind, ItemKind::Todo | ItemKind::Reminder)
        && (date < clock.today() || date == clock.today() && record.due_time.as_deref().is_some_and(|t| *t <= *clock.time()))
}

/// The time column of a task line.
#[derive(Default)]
struct When {
    text: String,
    sub: Option<String>,
    late: bool,
}

impl When {
    /// Its time on its day: "14:00", or the whole day.
    fn time(record: &ItemRecord) -> Self {
        let text = match (&record.due_time, record.kind) {
            (Some(time), _) => time.clone(),
            (None, ItemKind::Event) => "Toute la journée".to_owned(),
            (None, _) => "Dans la journée".to_owned(),
        };
        Self { text, ..Self::default() }
    }
}

/// One line of a task list: tick, title, kind and details, when, and cancel (or reopen once closed).
fn task_line(record: &ItemRecord, details: &[String], when: When) -> Html {
    let item = &record.item.0;
    let (kind, icon_name, label) = kind_info(record.kind);
    let active = record.state == ItemState::Active;
    let mut class = format!("task kind-{kind}");
    if item.is_important() {
        class.push_str(" important");
    }
    if !active {
        class.push_str(" closed");
    }
    let id = record.id;
    html! {
        li class=(class) {
            @if active && record.kind == ItemKind::Complex {
                // The agent says when it is done.
                span class=(if record.task_ref.is_some() { "tick agent working" } else { "tick agent" })
                    title=(if record.task_ref.is_some() { "Un agent s'en occupe" } else { "En attente d'un agent" }) {
                    (icon("agent"))
                }
            } @else if active {
                (post_button(&format!("/items/{id}/complete"), "tick", "Fait", icon("check")))
            } @else {
                span class="tick" { (icon("check")) }
            }
            div class="task-main" {
                @if let Some(capture_id) = record.capture_id {
                    a class="task-title" href={ "/captures/" (capture_id) } { (item.title()) }
                } @else {
                    span class="task-title" { (item.title()) }
                }
                div class="task-meta" {
                    span class="k" { (icon(icon_name)) (label) }
                    @if active {
                        @if let Some(doubt) = item.doubt() {
                            span class="warn" title=(doubt) { (icon("alert")) "À vérifier" }
                        }
                    }
                    @for detail in details { span { (detail) } }
                }
            }
            div class=(if when.late { "when overdue" } else { "when" }) {
                (when.text)
                @if let Some(sub) = &when.sub { small { (sub) } }
            }
            @if active {
                (post_button(&format!("/items/{id}/cancel"), "dismiss", "Annuler", icon("x")))
            } @else {
                (post_button(&format!("/items/{id}/reopen"), "dismiss", "Rouvrir", icon("undo")))
            }
        }
    }
}

/// The status of a capture, when it is worth a label.
fn status_pill(status: CaptureStatus) -> Html {
    let (class, label) = match status {
        CaptureStatus::Received => ("processing", "Reçu"),
        CaptureStatus::Transcribing => ("processing", "Transcription…"),
        CaptureStatus::Classifying => ("processing", "Analyse…"),
        CaptureStatus::Done => ("done", "Traité"),
        CaptureStatus::NeedsReview => ("review", "À vérifier"),
        CaptureStatus::Failed => ("failed", "Échec"),
    };
    html! { span class={ "pill " (class) } { (label) } }
}

fn is_processing(status: CaptureStatus) -> bool {
    matches!(status, CaptureStatus::Received | CaptureStatus::Transcribing | CaptureStatus::Classifying)
}

fn actor_name(actor: Actor) -> &'static str {
    match actor {
        Actor::Classifier => "Tri rapide",
        Actor::Reviewer => "Relecteur",
        Actor::Agent => "Agent",
        Actor::User => "Vous",
    }
}
