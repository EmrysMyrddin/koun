//! Live updates: every change to a capture, an item or a review is announced to the clients listening on
//! `/api/events`, which then reload what they show. The event only says what changed, not how.

use std::convert::Infallible;

use axum::{
    extract::State,
    response::{
        IntoResponse, Response,
        sse::{Event, KeepAlive, Sse},
    },
};
use futures_util::stream;
use serde::Serialize;
use tokio::sync::broadcast::error::RecvError;
use uuid::fmt::Hyphenated;

use crate::AppState;

/// Changes waiting for a slow client before it misses some and gets `resync`.
pub const CAPACITY: usize = 256;

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Change {
    /// Its status, transcript, question, answers or journal.
    Capture { id: Hyphenated },
    Item { id: i64, capture_id: Option<Hyphenated> },
    /// A batch started or ended.
    Review { id: i64 },
}

impl Change {
    fn name(&self) -> &'static str {
        match self {
            Self::Capture { .. } => "capture",
            Self::Item { .. } => "item",
            Self::Review { .. } => "review",
        }
    }

    fn to_event(&self) -> Event {
        Event::default()
            .event(self.name())
            .data(serde_json::to_string(self).unwrap_or_default())
    }
}

impl AppState {
    /// Announces a change; nobody listening is fine.
    pub fn notify(&self, change: Change) {
        let _ = self.changes.send(change);
    }
}

/// `text/event-stream` of [`Change`]s, named `capture`, `item` and `review`. A client too slow to keep up
/// gets `resync`: it should reload everything. The stream ends when the server shuts down.
pub async fn stream(State(state): State<AppState>) -> Response {
    let changes = state.changes.subscribe();
    let shutdown = state.shutdown.clone();
    let events = stream::unfold((changes, shutdown), |(mut changes, mut shutdown)| async move {
        let event = tokio::select! {
            _ = shutdown.changed() => return None,
            received = changes.recv() => match received {
                Ok(change) => change.to_event(),
                Err(RecvError::Lagged(_)) => Event::default().event("resync").data("{}"),
                Err(RecvError::Closed) => return None,
            },
        };
        Some((Ok::<_, Infallible>(event), (changes, shutdown)))
    });
    // Tells nginx not to buffer the stream.
    ([("x-accel-buffering", "no")], Sse::new(events).keep_alive(KeepAlive::default())).into_response()
}
