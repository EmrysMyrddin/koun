//! "Connecter l'iPhone": a QR code that configures the app.

use anyhow::Context;
use axum::{extract::State, http::HeaderMap};
use maud::{Html, html};
use qrcode::{QrCode, render::svg};

use super::{Nav, icon, page};
use crate::{AppState, error::AppError};

/// The app opens `koun://setup?url=…&key=…`, scanned in the app or with the Camera. The server URL is
/// the one this page was opened with, so open it with the address the phone will use.
pub async fn connect(State(state): State<AppState>, headers: HeaderMap) -> Result<Html, AppError> {
    let header = |name: &str| headers.get(name).and_then(|value| value.to_str().ok());
    let host = header("x-forwarded-host")
        .or(header("host"))
        .ok_or_else(|| AppError::BadRequest("Host header missing".into()))?;
    let scheme = header("x-forwarded-proto").unwrap_or("http");
    let server_url = format!("{scheme}://{host}");
    let setup = reqwest::Url::parse_with_params(
        "koun://setup",
        [("url", server_url.as_str()), ("key", state.config.api_key.as_str())],
    )
    .context("building the setup link")?;
    let qr = QrCode::new(setup.as_str())
        .context("encoding the QR code")?
        .render::<svg::Color>()
        .min_dimensions(260, 260)
        .build();
    // Drop the XML declaration, and let the stylesheet size it.
    let qr = qr.get(qr.find("<svg").unwrap_or(0)..).unwrap_or_default().replacen("<svg", r#"<svg class="code""#, 1);
    let loopback = host.starts_with("localhost") || host.starts_with("127.") || host.starts_with("[::1]");

    let content = html! {
        div class="page-head" {
            h1 { "Connecter l'iPhone" }
            p class="subtitle" { "Un code à scanner, et l'app connaît l'adresse du serveur et la clé." }
        }
        @if loopback {
            section class="callout top" {
                div class="callout-title" { (icon("alert")) "Adresse injoignable depuis l'iPhone" }
                p class="callout-body small" {
                    "Cette page est ouverte avec " code { (server_url) } ". Ouvrez le tableau de bord avec l'adresse "
                    "que l'iPhone utilisera (IP du réseau local, Tailscale…), puis revenez ici."
                }
            }
        }
        div class="card connect" {
            ol {
                li {
                    strong { "Ouvrez Koun sur l'iPhone" }
                    span { "Touchez « Scanner le code du tableau de bord » (Captures ou Réglages). L'appareil photo de l'iPhone marche aussi." }
                }
                li {
                    strong { "Visez le code" }
                    span { "L'app enregistre l'adresse et la clé, puis teste la connexion." }
                }
                li {
                    strong { "Autorisez le réseau local" }
                    span { "Si iOS le demande, touchez « Autoriser »." }
                }
                li {
                    strong { "Adresse du serveur" }
                    div class="server-address" { (icon("smartphone")) (server_url) }
                }
            }
            details class="qr" id="qr" {
                summary {
                    (icon("key"))
                    strong { "Afficher le code" }
                    "Il contient la clé d'accès : ne le montrez pas à n'importe qui."
                }
                (Html::from_already_escaped(qr))
            }
        }
    };
    Ok(page("Connecter l'iPhone", Nav::Connect, content))
}
