use std::{path::Path, time::Duration};

use anyhow::{Context, bail};
use reqwest::multipart::{Form, Part};
use serde::{Deserialize, de::DeserializeOwned};
use serde_json::{Value, json};

use crate::config::LlmConfig;

/// Talks to llama-swap. Timeouts are long because a request may have to wait for a model to load.
#[derive(Clone)]
pub struct LlmClient {
    http: reqwest::Client,
    config: LlmConfig,
}

#[derive(Deserialize)]
struct Transcription {
    text: String,
}

#[derive(Deserialize)]
struct ChatResponse {
    choices: Vec<Choice>,
}

#[derive(Deserialize)]
struct Choice {
    message: Message,
}

#[derive(Deserialize)]
struct Message {
    content: Option<String>,
    reasoning_content: Option<String>,
}

/// How to ask for a JSON answer.
pub struct ChatOptions<'a> {
    pub model: &'a str,
    /// `None` keeps the model's own sampling settings, which thinking models need.
    pub temperature: Option<f64>,
    /// Passed to the chat template, e.g. `{"reasoning_effort": "medium"}`.
    pub template_kwargs: Option<Value>,
    pub timeout: Duration,
}

pub struct JsonAnswer<T> {
    pub value: T,
    /// The answer as written by the model, for the logs.
    pub raw: String,
    /// The model's thinking before answering, if reasoning is enabled.
    pub reasoning: Option<String>,
}

impl LlmClient {
    pub fn new(config: LlmConfig) -> anyhow::Result<Self> {
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .timeout(Duration::from_secs(600))
            .build()?;
        Ok(Self { http, config })
    }

    fn url(&self, path: &str) -> String {
        format!("{}{path}", self.config.base_url.trim_end_matches('/'))
    }

    pub async fn transcribe(&self, audio: &Path, mime: &str) -> anyhow::Result<String> {
        let bytes = tokio::fs::read(audio).await.with_context(|| format!("reading {}", audio.display()))?;
        let file_name = audio.file_name().and_then(|n| n.to_str()).unwrap_or("audio").to_owned();
        let form = Form::new()
            .text("model", self.config.transcribe_model.clone())
            .text("language", self.config.language.clone())
            .text("response_format", "json")
            .part("file", Part::bytes(bytes).file_name(file_name).mime_str(mime)?);
        let response = self
            .http
            .post(self.url("/v1/audio/transcriptions"))
            .bearer_auth(&self.config.api_key)
            .multipart(form)
            .send()
            .await
            .context("transcription request failed")?;
        let transcription: Transcription = check(response).await?.json().await.context("invalid transcription response")?;
        Ok(transcription.text.trim().to_owned())
    }

    /// Options for the first pass: the small model, deterministic.
    pub fn classify_options(&self) -> ChatOptions<'_> {
        ChatOptions {
            model: &self.config.classify_model,
            temperature: Some(0.0),
            template_kwargs: None,
            timeout: Duration::from_secs(600),
        }
    }

    /// Asks for an answer constrained by `schema` and parses it into `T`.
    pub async fn chat_json<T: DeserializeOwned>(
        &self,
        options: &ChatOptions<'_>,
        system: &str,
        user: &str,
        schema: Value,
    ) -> anyhow::Result<JsonAnswer<T>> {
        let mut body = json!({
            "model": options.model,
            "messages": [
                { "role": "system", "content": system },
                { "role": "user", "content": user },
            ],
            "response_format": {
                "type": "json_schema",
                "json_schema": { "name": "answer", "strict": true, "schema": schema },
            },
        });
        if let Some(temperature) = options.temperature {
            body["temperature"] = json!(temperature);
        }
        if let Some(kwargs) = &options.template_kwargs {
            body["chat_template_kwargs"] = kwargs.clone();
        }
        let response = self
            .http
            .post(self.url("/v1/chat/completions"))
            .bearer_auth(&self.config.api_key)
            .timeout(options.timeout)
            .json(&body)
            .send()
            .await
            .context("chat request failed")?;
        let chat: ChatResponse = check(response).await?.json().await.context("invalid chat response")?;
        let message = chat.choices.into_iter().next().context("the model returned no choice")?.message;
        let raw = message.content.context("the model returned no content")?;
        let value = serde_json::from_str(&raw)
            .with_context(|| format!("the model answer does not match the schema: {raw}"))?;
        let reasoning = message.reasoning_content.filter(|r| !r.trim().is_empty());
        Ok(JsonAnswer { value, raw, reasoning })
    }
}

async fn check(response: reqwest::Response) -> anyhow::Result<reqwest::Response> {
    let status = response.status();
    if status.is_success() {
        return Ok(response);
    }
    let body = response.text().await.unwrap_or_default();
    bail!("llama-swap answered {status}: {}", body.chars().take(500).collect::<String>())
}
