use std::time::Duration;

use anyhow::{Context, bail};
use reqwest::StatusCode;
use serde::Deserialize;
use serde_json::json;

use crate::config::PaperclipConfig;

/// Creates Paperclip issues assigned to one agent; assigning an issue wakes the agent up. Cancelling one
/// stops the agent's run on it.
pub struct Paperclip {
    http: reqwest::Client,
    base_url: String,
    token: String,
    company_id: String,
    agent_id: String,
    project_id: Option<String>,
}

#[derive(Deserialize)]
struct Issue {
    status: String,
}

#[derive(Deserialize)]
struct CreatedIssue {
    id: String,
    identifier: Option<String>,
}

impl Paperclip {
    pub fn new(config: &PaperclipConfig) -> anyhow::Result<Self> {
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(10))
            .timeout(Duration::from_secs(60))
            .build()?;
        Ok(Self {
            http,
            base_url: config.base_url.trim_end_matches('/').to_owned(),
            token: config.token.clone(),
            company_id: config.company_id.clone(),
            agent_id: config.agent_id.clone(),
            project_id: config.project_id.clone(),
        })
    }

    fn issue_body(&self, title: &str, description: &str) -> serde_json::Value {
        let mut body = json!({
            "title": title,
            "description": description,
            "status": "todo",
            "priority": "medium",
            "assigneeAgentId": self.agent_id,
        });
        if let Some(project_id) = &self.project_id {
            body["projectId"] = json!(project_id);
        }
        body
    }

    /// Returns the issue's identifier (e.g. `KOU-12`).
    pub async fn create_issue(&self, title: &str, description: &str) -> anyhow::Result<String> {
        let url = format!("{}/api/companies/{}/issues", self.base_url, self.company_id);
        let response = self
            .http
            .post(&url)
            .bearer_auth(&self.token)
            .json(&self.issue_body(title, description))
            .send()
            .await
            .context("could not reach Paperclip")?;
        let status = response.status();
        if !status.is_success() {
            let body = response.text().await.unwrap_or_default();
            bail!("Paperclip answered {status}: {}", body.chars().take(500).collect::<String>());
        }
        let issue: CreatedIssue = response.json().await.context("unexpected answer from Paperclip")?;
        Ok(issue.identifier.unwrap_or(issue.id))
    }

    /// Cancels the issue (`KOU-12` or its id); Paperclip stops the agent if it is working on it. Paperclip
    /// refuses to cancel a closed issue: that one is left as it is, as is an issue that no longer exists.
    pub async fn cancel_issue(&self, reference: &str) -> anyhow::Result<()> {
        let url = format!("{}/api/issues/{reference}", self.base_url);
        let body = json!({ "status": "cancelled", "comment": "Annulée dans koun : plus besoin de s'en occuper." });
        let response = self
            .http
            .patch(&url)
            .bearer_auth(&self.token)
            .json(&body)
            .send()
            .await
            .context("could not reach Paperclip")?;
        let status = response.status();
        if status.is_success() {
            return Ok(());
        }
        if status == StatusCode::NOT_FOUND {
            tracing::warn!(%reference, "the Paperclip issue to cancel does not exist");
            return Ok(());
        }
        let text = response.text().await.unwrap_or_default();
        if matches!(self.issue_status(reference).await.as_deref(), Ok("done" | "cancelled")) {
            return Ok(());
        }
        bail!("Paperclip answered {status}: {}", text.chars().take(500).collect::<String>());
    }

    async fn issue_status(&self, reference: &str) -> anyhow::Result<String> {
        let url = format!("{}/api/issues/{reference}", self.base_url);
        let response = self.http.get(&url).bearer_auth(&self.token).send().await?.error_for_status()?;
        Ok(response.json::<Issue>().await?.status)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn issues_are_assigned_to_the_agent() {
        let paperclip = Paperclip::new(&PaperclipConfig {
            base_url: "http://paperclip/".into(),
            token: "t".into(),
            company_id: "c".into(),
            agent_id: "agent-1".into(),
            project_id: Some("project-1".into()),
        })
        .unwrap();
        let body = paperclip.issue_body("Titre", "…");
        assert_eq!(body["assigneeAgentId"], "agent-1");
        assert_eq!(body["projectId"], "project-1");
        assert_eq!(body["status"], "todo");
        assert_eq!(paperclip.base_url, "http://paperclip");
    }
}
