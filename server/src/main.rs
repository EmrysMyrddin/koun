mod actions;
mod api;
mod auth;
mod classify;
mod config;
mod dashboard;
mod db;
mod error;
mod events;
mod items;
mod llm;
mod now;
mod paperclip;
mod review;
mod reviewer;
mod tasks;
mod vault;
mod worker;

use std::sync::Arc;

use axum::{
    Router,
    extract::DefaultBodyLimit,
    middleware,
    routing::{get, post, put},
};
use sqlx::SqlitePool;
use tokio::sync::{Notify, broadcast, watch};
use tracing_subscriber::EnvFilter;

use crate::{config::Config, events::Change, llm::LlmClient, reviewer::Reviewer, tasks::TaskRunner};

const MAX_UPLOAD_BYTES: usize = 50 * 1024 * 1024;

#[derive(Clone)]
pub struct AppState {
    pub pool: SqlitePool,
    pub config: Arc<Config>,
    pub llm: LlmClient,
    pub reviewer: Arc<Reviewer>,
    pub task_runner: Arc<TaskRunner>,
    /// Wakes the worker when a capture is added or requeued.
    pub wake_worker: Arc<Notify>,
    /// Reviews pending captures without waiting for the next batch.
    pub wake_reviews: Arc<Notify>,
    /// Reviews the captures the user just wrote about.
    pub wake_replies: Arc<Notify>,
    /// Dispatches new agent tasks, and cancels the ones closed in koun.
    pub wake_tasks: Arc<Notify>,
    /// Announces changes to the clients following `/api/events`.
    pub changes: broadcast::Sender<Change>,
    /// Changes when the server stops, to end the event streams that would otherwise keep it running.
    pub shutdown: watch::Receiver<()>,
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    dotenvy::dotenv().ok();
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::try_from_default_env().unwrap_or_else(|_| "koun=info,tower_http=info".into()))
        .init();

    let config = Config::from_env()?;
    tokio::fs::create_dir_all(config.audio_dir()).await?;
    let pool = db::connect(&config.data_dir).await?;
    let bind = config.bind;
    let llm = LlmClient::new(config.llm.clone())?;
    let reviewer = Reviewer::new(&config.review.reviewer);
    let task_runner = TaskRunner::new(&config.tasks)?;
    let (shutdown_tx, shutdown) = watch::channel(());
    let state = AppState {
        pool,
        config: Arc::new(config),
        llm,
        reviewer: Arc::new(reviewer),
        task_runner: Arc::new(task_runner),
        wake_worker: Arc::new(Notify::new()),
        wake_reviews: Arc::new(Notify::new()),
        wake_replies: Arc::new(Notify::new()),
        wake_tasks: Arc::new(Notify::new()),
        changes: broadcast::channel(events::CAPACITY).0,
        shutdown,
    };
    tokio::spawn(worker::run(state.clone(), state.wake_worker.clone()));
    tokio::spawn(review::run(state.clone(), state.wake_reviews.clone(), state.wake_replies.clone()));
    tokio::spawn(tasks::run(state.clone(), state.wake_tasks.clone()));

    let api = Router::new()
        .route("/captures", get(api::list_captures).post(api::create_capture))
        .route("/captures/{id}", get(api::get_capture).delete(api::delete_capture))
        .route("/captures/{id}/audio", get(api::get_audio))
        .route("/captures/{id}/retry", post(api::retry_capture))
        .route("/captures/{id}/items", post(api::create_item))
        .route("/captures/{id}/question", post(api::set_question))
        .route("/captures/{id}/messages", post(api::send_message))
        .route("/items", get(api::list_items))
        .route("/items/{id}", put(api::update_item))
        .route("/items/{id}/complete", post(api::complete_item))
        .route("/items/{id}/cancel", post(api::cancel_item))
        .route("/items/{id}/reopen", post(api::reopen_item))
        .route("/reviews/run", post(api::run_review))
        .route("/reviewer", get(api::reviewer_status))
        .route("/reviews/{id}", get(api::get_review))
        .route("/now", get(api::now))
        .route("/events", get(events::stream))
        .route("/schema/item", get(api::item_schema));

    let protected = Router::new()
        .route("/", get(dashboard::home))
        .route("/agenda", get(dashboard::agenda))
        .route("/captures", get(dashboard::captures))
        .route("/captures/{id}", get(dashboard::capture))
        .route("/captures/{id}/retry", post(dashboard::retry))
        .route("/captures/{id}/delete", post(dashboard::delete))
        .route("/captures/{id}/question/clear", post(dashboard::clear_question))
        .route("/captures/{id}/message", post(dashboard::message))
        .route("/items/{id}/{action}", post(dashboard::item_action))
        .route("/reviews/run", post(dashboard::run_review))
        .route("/connect", get(dashboard::connect))
        .nest("/api", api)
        .layer(middleware::from_fn_with_state(state.clone(), auth::require_key));

    let app = Router::new()
        .route("/login", get(auth::login_page).post(auth::login))
        .route("/assets/{name}", get(dashboard::asset))
        .merge(protected)
        .layer(DefaultBodyLimit::max(MAX_UPLOAD_BYTES))
        .with_state(state);

    let listener = tokio::net::TcpListener::bind(bind).await?;
    tracing::info!("listening on http://{bind}");
    axum::serve(listener, app)
        .with_graceful_shutdown(async move {
            shutdown_signal().await;
            let _ = shutdown_tx.send(());
        })
        .await?;
    Ok(())
}

async fn shutdown_signal() {
    let ctrl_c = tokio::signal::ctrl_c();
    let mut terminate = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        .expect("failed to install SIGTERM handler");
    tokio::select! {
        _ = ctrl_c => {},
        _ = terminate.recv() => {},
    }
}
