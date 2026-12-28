use std::{net::SocketAddr, path::PathBuf, time::Duration};

use anyhow::{Context, bail};
use chrono_tz::Tz;

pub struct Config {
    pub bind: SocketAddr,
    pub data_dir: PathBuf,
    /// Key of the user (app, dashboard, curl).
    pub api_key: String,
    /// Key given to the agents that execute tasks. Their changes are recorded as made by an agent.
    pub agent_api_key: Option<String>,
    /// URL at which agents reach koun, written in the task briefs.
    pub public_url: String,
    pub timezone: Tz,
    /// Obsidian vault where notes are written. Notes stay in the database only when unset.
    pub vault_dir: Option<PathBuf>,
    pub llm: LlmConfig,
    pub review: ReviewConfig,
    pub tasks: TaskRunnerConfig,
}

#[derive(Clone)]
pub struct LlmConfig {
    pub base_url: String,
    pub api_key: String,
    pub transcribe_model: String,
    pub classify_model: String,
    pub language: String,
}

pub struct ReviewConfig {
    /// How often processed captures are reviewed, as one batch.
    pub interval: Duration,
    pub reviewer: ReviewerConfig,
}

/// What reviews the captures after the fast model. Add a variant to plug in another system.
pub enum ReviewerConfig {
    /// Captures are not reviewed.
    None,
    /// koun asks a stronger model itself, in one request per batch.
    Direct(DirectReviewerConfig),
}

pub struct DirectReviewerConfig {
    pub model: String,
    /// Passed to the chat template as `reasoning_effort`; `None` keeps the model's default.
    pub reasoning_effort: Option<String>,
}

/// What executes the tasks for agents created by the reviewer. Add a variant to plug in another system.
pub enum TaskRunnerConfig {
    /// Tasks stay in koun, visible in the dashboard.
    None,
    Paperclip(PaperclipConfig),
}

pub struct PaperclipConfig {
    pub base_url: String,
    pub token: String,
    pub company_id: String,
    /// Agent the tasks are assigned to.
    pub agent_id: String,
    pub project_id: Option<String>,
}

fn var_or(name: &str, default: &str) -> String {
    std::env::var(name).unwrap_or_else(|_| default.into())
}

fn optional_var(name: &str) -> Option<String> {
    std::env::var(name).ok().filter(|value| !value.trim().is_empty())
}

fn required_var(name: &str) -> anyhow::Result<String> {
    optional_var(name).with_context(|| format!("{name} is not set"))
}

fn check_key(name: &str, key: &str) -> anyhow::Result<()> {
    if key.len() < 32 {
        bail!("{name} must be at least 32 characters (try: openssl rand -hex 32)");
    }
    Ok(())
}

fn minutes(name: &str, default: u64) -> anyhow::Result<Duration> {
    let minutes: u64 = var_or(name, &default.to_string())
        .parse()
        .with_context(|| format!("{name} must be a number of minutes"))?;
    Ok(Duration::from_secs(minutes * 60))
}

impl Config {
    pub fn from_env() -> anyhow::Result<Self> {
        let bind: SocketAddr = var_or("KOUN_BIND", "127.0.0.1:8090")
            .parse()
            .context("KOUN_BIND must be an address like 127.0.0.1:8090")?;
        let data_dir = var_or("KOUN_DATA_DIR", "data").into();
        let api_key = required_var("KOUN_API_KEY")?;
        check_key("KOUN_API_KEY", &api_key)?;
        if optional_var("KOUN_REVIEWER_API_KEY").is_some() {
            bail!("KOUN_REVIEWER_API_KEY was renamed KOUN_AGENT_API_KEY");
        }
        let agent_api_key = optional_var("KOUN_AGENT_API_KEY");
        if let Some(key) = &agent_api_key {
            check_key("KOUN_AGENT_API_KEY", key)?;
            if *key == api_key {
                bail!("KOUN_AGENT_API_KEY must differ from KOUN_API_KEY");
            }
        }
        let public_url = optional_var("KOUN_PUBLIC_URL").unwrap_or_else(|| format!("http://{bind}"));
        let timezone = var_or("KOUN_TIMEZONE", "Europe/Paris")
            .parse()
            .context("KOUN_TIMEZONE must be an IANA name like Europe/Paris")?;
        let vault_dir = optional_var("KOUN_VAULT_DIR").map(PathBuf::from);
        let llm = LlmConfig {
            base_url: var_or("KOUN_LLM_URL", "http://172.18.0.1:8080"),
            api_key: required_var("KOUN_LLM_API_KEY")?,
            transcribe_model: var_or("KOUN_TRANSCRIBE_MODEL", "whisper-large-v3-turbo"),
            classify_model: var_or("KOUN_CLASSIFY_MODEL", "gemma-4-e4b"),
            language: var_or("KOUN_LANGUAGE", "fr"),
        };
        let reviewer = match var_or("KOUN_REVIEWER", "direct").as_str() {
            "none" => ReviewerConfig::None,
            "direct" => ReviewerConfig::Direct(DirectReviewerConfig {
                model: var_or("KOUN_REVIEW_MODEL", "qwen3.8-flash-next-iq4"),
                reasoning_effort: Some(var_or("KOUN_REVIEW_REASONING_EFFORT", "medium")).filter(|e| !e.is_empty()),
            }),
            other => bail!("KOUN_REVIEWER must be none or direct, not {other:?}"),
        };
        let review = ReviewConfig { interval: minutes("KOUN_REVIEW_INTERVAL_MINUTES", 30)?, reviewer };
        let tasks = match var_or("KOUN_TASK_RUNNER", "none").as_str() {
            "none" => TaskRunnerConfig::None,
            "paperclip" => TaskRunnerConfig::Paperclip(PaperclipConfig {
                base_url: var_or("KOUN_PAPERCLIP_URL", "http://127.0.0.1:3100"),
                token: required_var("KOUN_PAPERCLIP_TOKEN")?,
                company_id: required_var("KOUN_PAPERCLIP_COMPANY_ID")?,
                agent_id: required_var("KOUN_PAPERCLIP_AGENT_ID")?,
                project_id: optional_var("KOUN_PAPERCLIP_PROJECT_ID"),
            }),
            other => bail!("KOUN_TASK_RUNNER must be none or paperclip, not {other:?}"),
        };
        if !matches!(tasks, TaskRunnerConfig::None) && agent_api_key.is_none() {
            bail!("KOUN_AGENT_API_KEY is required when a task runner is configured");
        }
        Ok(Self { bind, data_dir, api_key, agent_api_key, public_url, timezone, vault_dir, llm, review, tasks })
    }

    pub fn audio_dir(&self) -> PathBuf {
        self.data_dir.join("audio")
    }
}
