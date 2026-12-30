use axum::{
    Form,
    extract::{Request, State},
    http::{StatusCode, header},
    middleware::Next,
    response::{IntoResponse, Redirect, Response},
};
use axum_extra::extract::cookie::{Cookie, CookieJar, SameSite};
use maud::Html;
use serde::Deserialize;

use crate::{AppState, dashboard::login_panel, items::Actor};

const COOKIE_NAME: &str = "koun_key";

fn key_matches(state: &AppState, candidate: &str) -> bool {
    constant_time_eq::constant_time_eq(candidate.as_bytes(), state.config.api_key.as_bytes())
}

/// Who a key belongs to. The actor recorded on every change comes from here.
fn actor_for(state: &AppState, key: &str) -> Option<Actor> {
    if key_matches(state, key) {
        return Some(Actor::User);
    }
    let agent_key = state.config.agent_api_key.as_deref()?;
    constant_time_eq::constant_time_eq(key.as_bytes(), agent_key.as_bytes()).then_some(Actor::Agent)
}

/// Accepts `Authorization: Bearer <key>` (app, agents, curl) or the login cookie (dashboard), and
/// makes the [`Actor`] available to handlers. The agent key only opens the API.
pub async fn require_key(State(state): State<AppState>, jar: CookieJar, mut request: Request, next: Next) -> Response {
    let bearer = request
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.strip_prefix("Bearer "));
    let cookie = jar.get(COOKIE_NAME).map(Cookie::value);
    let is_api = request.uri().path().starts_with("/api/");
    match bearer.or(cookie).and_then(|key| actor_for(&state, key)) {
        Some(Actor::Agent) if !is_api => StatusCode::FORBIDDEN.into_response(),
        Some(actor) => {
            request.extensions_mut().insert(actor);
            next.run(request).await
        }
        None if is_api => StatusCode::UNAUTHORIZED.into_response(),
        None => Redirect::to("/login").into_response(),
    }
}

pub async fn login_page() -> Html {
    login_panel(false)
}

#[derive(Deserialize)]
pub struct LoginForm {
    key: String,
}

pub async fn login(State(state): State<AppState>, jar: CookieJar, Form(form): Form<LoginForm>) -> Response {
    if !key_matches(&state, &form.key) {
        return (StatusCode::UNAUTHORIZED, login_panel(true)).into_response();
    }
    let cookie = Cookie::build((COOKIE_NAME, form.key))
        .path("/")
        .http_only(true)
        .same_site(SameSite::Strict)
        .permanent();
    (jar.add(cookie), Redirect::to("/")).into_response()
}
