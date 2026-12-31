use std::collections::HashMap;

use axum::{
    Extension, Json,
    body::Body,
    extract::{Multipart, Path, Query, State},
    http::{Request, StatusCode},
    response::{IntoResponse, Response},
};
use chrono::{DateTime, FixedOffset, NaiveDate, Utc};
use schemars::JsonSchema;
use serde::{Deserialize, Serialize};
use tower::ServiceExt;
use tower_http::services::ServeFile;
use uuid::{Uuid, fmt::Hyphenated};

use crate::{
    AppState, actions,
    classify::Item,
    db::{self, Capture, CaptureEvent, Message, NewCapture},
    error::AppError,
    events::Change,
    items::{self, Actor, ItemChange, ItemRecord, ItemState},
    now::{self, Now},
    review::{self, ReviewBatch},
};

#[derive(Debug, Clone, Copy)]
enum AudioFormat {
    M4a,
    Wav,
    Mp3,
    Ogg,
    Webm,
}

impl AudioFormat {
    fn from_mime(mime: &str) -> Option<Self> {
        match mime {
            "audio/mp4" | "audio/m4a" | "audio/x-m4a" | "audio/aac" => Some(Self::M4a),
            "audio/wav" | "audio/x-wav" | "audio/wave" => Some(Self::Wav),
            "audio/mpeg" | "audio/mp3" => Some(Self::Mp3),
            "audio/ogg" => Some(Self::Ogg),
            "audio/webm" => Some(Self::Webm),
            _ => None,
        }
    }

    fn from_file_name(name: &str) -> Option<Self> {
        match name.rsplit_once('.')?.1.to_ascii_lowercase().as_str() {
            "m4a" | "mp4" | "aac" => Some(Self::M4a),
            "wav" => Some(Self::Wav),
            "mp3" => Some(Self::Mp3),
            "ogg" | "opus" => Some(Self::Ogg),
            "webm" => Some(Self::Webm),
            _ => None,
        }
    }

    fn extension(self) -> &'static str {
        match self {
            Self::M4a => "m4a",
            Self::Wav => "wav",
            Self::Mp3 => "mp3",
            Self::Ogg => "ogg",
            Self::Webm => "webm",
        }
    }

    fn mime(self) -> &'static str {
        match self {
            Self::M4a => "audio/mp4",
            Self::Wav => "audio/wav",
            Self::Mp3 => "audio/mpeg",
            Self::Ogg => "audio/ogg",
            Self::Webm => "audio/webm",
        }
    }
}

fn parse_id(raw: &str) -> Result<Hyphenated, AppError> {
    Uuid::parse_str(raw)
        .map(Uuid::hyphenated)
        .map_err(|_| AppError::BadRequest("id must be a UUID".into()))
}

/// Multipart fields: `id` (UUID chosen by the client), `recorded_at` (RFC 3339 with offset), `audio` (file).
/// Uploading the same `id` twice is a no-op, so clients can retry freely.
pub async fn create_capture(
    State(state): State<AppState>,
    mut multipart: Multipart,
) -> Result<(StatusCode, Json<Capture>), AppError> {
    let mut id = None;
    let mut recorded_at = None;
    let mut audio = None;

    while let Some(field) = multipart.next_field().await? {
        match field.name() {
            Some("id") => {
                let text = field.text().await?;
                id = Some(parse_id(text.trim())?);
            }
            Some("recorded_at") => {
                let text = field.text().await?;
                let parsed = DateTime::<FixedOffset>::parse_from_rfc3339(text.trim()).map_err(|_| {
                    AppError::BadRequest("recorded_at must be RFC 3339, e.g. 2026-12-28T14:30:00+01:00".into())
                })?;
                recorded_at = Some(parsed);
            }
            Some("audio") => {
                let format = field
                    .content_type()
                    .and_then(AudioFormat::from_mime)
                    .or_else(|| field.file_name().and_then(AudioFormat::from_file_name))
                    .ok_or_else(|| AppError::BadRequest("unsupported audio format".into()))?;
                let bytes = field.bytes().await?;
                if bytes.is_empty() {
                    return Err(AppError::BadRequest("audio is empty".into()));
                }
                audio = Some((format, bytes));
            }
            _ => {}
        }
    }

    let id = id.ok_or_else(|| AppError::BadRequest("missing field: id".into()))?;
    let recorded_at = recorded_at.ok_or_else(|| AppError::BadRequest("missing field: recorded_at".into()))?;
    let (format, bytes) = audio.ok_or_else(|| AppError::BadRequest("missing field: audio".into()))?;

    if let Some(existing) = db::find_capture(&state.pool, id).await? {
        return Ok((StatusCode::OK, Json(existing)));
    }

    let audio_file = format!("{id}.{}", format.extension());
    let audio_dir = state.config.audio_dir();
    let partial = audio_dir.join(format!("{audio_file}.{}.part", Uuid::new_v4()));
    tokio::fs::write(&partial, &bytes).await?;
    tokio::fs::rename(&partial, audio_dir.join(&audio_file)).await?;

    let new = NewCapture {
        id,
        recorded_at,
        audio_file,
        audio_mime: format.mime().into(),
    };
    let inserted = db::insert_capture(&state.pool, &new).await?;
    let capture = db::find_capture(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    if inserted {
        tracing::info!(%id, "capture received");
        state.wake_worker.notify_one();
        state.notify(Change::Capture { id });
    }
    let status = if inserted { StatusCode::CREATED } else { StatusCode::OK };
    Ok((status, Json(capture)))
}

/// A capture with its items.
#[derive(Serialize, JsonSchema)]
#[schemars(rename = "CaptureSummary")]
pub struct CaptureEntry {
    #[serde(flatten)]
    capture: Capture,
    items: Vec<ItemRecord>,
}

/// The latest captures, most recent first, each with its items.
pub async fn list_captures(State(state): State<AppState>) -> Result<Json<Vec<CaptureEntry>>, AppError> {
    let captures = db::list_captures(&state.pool, 200).await?;
    let ids: Vec<Hyphenated> = captures.iter().map(|capture| capture.id).collect();
    let mut by_capture: HashMap<Hyphenated, Vec<ItemRecord>> = HashMap::new();
    for record in items::list_for_captures(&state.pool, &ids).await? {
        if let Some(capture_id) = record.capture_id {
            by_capture.entry(capture_id).or_default().push(record);
        }
    }
    let entries = captures
        .into_iter()
        .map(|capture| {
            let items = by_capture.remove(&capture.id).unwrap_or_default();
            CaptureEntry { capture, items }
        })
        .collect();
    Ok(Json(entries))
}

/// A capture with its items and its history, each oldest first.
#[derive(Serialize, JsonSchema)]
pub struct CaptureDetail {
    #[serde(flatten)]
    capture: Capture,
    items: Vec<ItemRecord>,
    /// History of the items.
    changes: Vec<ItemChange>,
    /// History of the capture.
    events: Vec<CaptureEvent>,
    /// The conversation with the reviewer.
    messages: Vec<Message>,
}

pub async fn get_capture(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<CaptureDetail>, AppError> {
    let id = parse_id(&id)?;
    let capture = db::find_capture(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    let items = items::list_for_capture(&state.pool, id).await?;
    let changes = items::list_changes_for_capture(&state.pool, id).await?;
    let events = db::list_events(&state.pool, id).await?;
    let messages = db::list_messages(&state.pool, id).await?;
    Ok(Json(CaptureDetail { capture, items, changes, events, messages }))
}

/// Transcribes and classifies the capture again, replacing its previous items.
/// Only the user deletes, and only a capture whose processing failed.
pub async fn delete_capture(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(id): Path<String>,
) -> Result<StatusCode, AppError> {
    if actor != Actor::User {
        return Err(AppError::Forbidden("only the user deletes a capture".into()));
    }
    actions::delete_failed_capture(&state, parse_id(&id)?).await?;
    Ok(StatusCode::NO_CONTENT)
}

pub async fn retry_capture(State(state): State<AppState>, Path(id): Path<String>) -> Result<StatusCode, AppError> {
    actions::requeue_capture(&state, parse_id(&id)?).await?;
    Ok(StatusCode::ACCEPTED)
}

#[derive(Deserialize, JsonSchema)]
pub struct ItemInput {
    item: Item,
    /// Why, for the item's history.
    #[schemars(skip_serializing_if = "Option::is_none")]
    reason: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
pub struct ReasonInput {
    /// Why, for the item's history.
    #[schemars(skip_serializing_if = "Option::is_none")]
    reason: Option<String>,
}

#[derive(Serialize, JsonSchema)]
#[schemars(rename = "CreatedItem")]
pub struct Created {
    id: i64,
}

pub async fn create_item(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(capture_id): Path<String>,
    Json(input): Json<ItemInput>,
) -> Result<(StatusCode, Json<Created>), AppError> {
    let capture_id = parse_id(&capture_id)?;
    let ids = actions::create_items(&state, actor, capture_id, &[input.item], input.reason.as_deref()).await?;
    Ok((StatusCode::CREATED, Json(Created { id: ids[0] })))
}

pub async fn update_item(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(id): Path<i64>,
    Json(input): Json<ItemInput>,
) -> Result<Json<ItemRecord>, AppError> {
    Ok(Json(actions::update_item(&state, actor, id, &input.item, input.reason.as_deref()).await?))
}

async fn change_state(
    state: &AppState,
    actor: Actor,
    id: i64,
    item_state: ItemState,
    input: ReasonInput,
) -> Result<Json<ItemRecord>, AppError> {
    Ok(Json(actions::set_item_state(state, actor, id, item_state, input.reason.as_deref()).await?))
}

pub async fn complete_item(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(id): Path<i64>,
    Json(input): Json<ReasonInput>,
) -> Result<Json<ItemRecord>, AppError> {
    change_state(&state, actor, id, ItemState::Done, input).await
}

pub async fn cancel_item(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(id): Path<i64>,
    Json(input): Json<ReasonInput>,
) -> Result<Json<ItemRecord>, AppError> {
    change_state(&state, actor, id, ItemState::Cancelled, input).await
}

pub async fn reopen_item(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(id): Path<i64>,
    Json(input): Json<ReasonInput>,
) -> Result<Json<ItemRecord>, AppError> {
    change_state(&state, actor, id, ItemState::Active, input).await
}

#[derive(Deserialize, JsonSchema)]
pub struct QuestionInput {
    /// `null` clears the question.
    #[schemars(skip_serializing_if = "Option::is_none")]
    question: Option<String>,
}

/// Sets the question the user must answer on a capture; `null` clears it.
pub async fn set_question(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(capture_id): Path<String>,
    Json(input): Json<QuestionInput>,
) -> Result<StatusCode, AppError> {
    actions::set_question(&state, actor, parse_id(&capture_id)?, input.question.as_deref()).await?;
    Ok(StatusCode::NO_CONTENT)
}

#[derive(Deserialize, JsonSchema)]
pub struct MessageInput {
    text: String,
}

/// The user writes to the reviewer about a capture, which reads it right away and replies.
pub async fn send_message(
    State(state): State<AppState>,
    Extension(actor): Extension<Actor>,
    Path(capture_id): Path<String>,
    Json(input): Json<MessageInput>,
) -> Result<StatusCode, AppError> {
    if actor != Actor::User {
        return Err(AppError::Forbidden("only the user writes to the reviewer".into()));
    }
    actions::send_message(&state, parse_id(&capture_id)?, &input.text).await?;
    Ok(StatusCode::ACCEPTED)
}

/// What is left to do, grouped by when.
pub async fn now(State(state): State<AppState>) -> Result<Json<Now>, AppError> {
    Ok(Json(now::load(&state.pool, state.config.timezone, Utc::now()).await?))
}

/// Longest range `GET /api/items` serves.
const MAX_RANGE_DAYS: i64 = 366;

#[derive(Deserialize, JsonSchema)]
#[schemars(inline)]
pub struct Range {
    /// First day.
    from: NaiveDate,
    /// Last day, included.
    to: NaiveDate,
}

/// Items with a date between `from` and `to` included (`YYYY-MM-DD`), active or done.
pub async fn list_items(
    State(state): State<AppState>,
    Query(range): Query<Range>,
) -> Result<Json<Vec<ItemRecord>>, AppError> {
    let days = (range.to - range.from).num_days();
    if !(0..MAX_RANGE_DAYS).contains(&days) {
        return Err(AppError::BadRequest(format!(
            "`to` must be on or after `from`, at most {MAX_RANGE_DAYS} days later"
        )));
    }
    Ok(Json(items::list_due_between(&state.pool, range.from, range.to).await?))
}

pub async fn get_review(State(state): State<AppState>, Path(id): Path<i64>) -> Result<Json<ReviewBatch>, AppError> {
    Ok(Json(review::load_batch(&state, id).await?))
}

#[derive(Serialize, JsonSchema)]
pub struct ReviewerStatus {
    /// Whether a reviewer is configured at all.
    enabled: bool,
    /// Captures waiting for the next batch.
    waiting: usize,
    /// Whether a batch is being reviewed right now.
    running: bool,
    /// Time between two batches.
    interval_minutes: u64,
}

pub async fn reviewer_status(State(state): State<AppState>) -> Result<Json<ReviewerStatus>, AppError> {
    let enabled = state.reviewer.is_enabled();
    Ok(Json(ReviewerStatus {
        enabled,
        waiting: if enabled { db::list_unreviewed(&state.pool).await?.len() } else { 0 },
        running: enabled && review::is_running(&state.pool).await?,
        interval_minutes: state.config.review.interval.as_secs() / 60,
    }))
}

/// Reviews the pending captures now instead of waiting for the next batch.
pub async fn run_review(State(state): State<AppState>) -> StatusCode {
    state.wake_reviews.notify_one();
    StatusCode::ACCEPTED
}

/// The JSON schema of an item.
#[derive(Serialize, JsonSchema)]
#[schemars(with = "serde_json::Map<String, serde_json::Value>")]
pub struct ItemSchema(serde_json::Value);

pub async fn item_schema() -> Json<ItemSchema> {
    Json(ItemSchema(review::item_schema()))
}

/// Served through `ServeFile` because Safari only plays audio from servers that support range requests.
pub async fn get_audio(
    State(state): State<AppState>,
    Path(id): Path<String>,
    request: Request<Body>,
) -> Result<Response, AppError> {
    let id = parse_id(&id)?;
    let capture = db::find_capture(&state.pool, id).await?.ok_or(AppError::NotFound)?;
    let path = state.config.audio_dir().join(&capture.audio_file);
    let Ok(response) = ServeFile::new(path).oneshot(request).await;
    Ok(response.into_response())
}
