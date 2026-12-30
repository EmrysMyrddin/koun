//! The systems that can review batches. To plug in another one, add a variant here and in
//! [`ReviewerConfig`]: the compiler points at everything left to handle. Every reviewer answers with a
//! [`ReviewAnswer`]; koun applies it, so a reviewer never touches the data itself.

use std::{fmt::Write, time::Duration};

use anyhow::bail;
use chrono_tz::Tz;
use schemars::JsonSchema;
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::{
    classify::{self, Item},
    config::ReviewerConfig,
    items::{Actor, ChangeAction, ItemState},
    llm::{ChatOptions, JsonAnswer, LlmClient},
    review::ReviewBatch,
};

#[derive(Debug, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct ReviewAnswer {
    /// One entry per capture of the batch, in the order given, even when nothing changes.
    pub captures: Vec<CaptureReview>,
    /// For the user, in French: what was changed in this batch, or that everything was right.
    pub summary: String,
}

#[derive(Debug, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct CaptureReview {
    pub capture_id: String,
    /// Empty when every item is right.
    pub changes: Vec<Change>,
    /// A short question in French when only the user can settle a doubt, otherwise null.
    pub question: Option<String>,
    /// When the user wrote a new message about this capture: the answer to them, in French. Otherwise null.
    pub reply: Option<String>,
}

#[derive(Debug, Serialize, Deserialize, JsonSchema)]
#[serde(tag = "action", rename_all = "snake_case")]
pub enum Change {
    /// Replaces a wrong item with the full corrected item. Its type may change.
    Replace { item_id: i64, reason: String, item: Item },
    /// Cancels an item that should not exist.
    Cancel { item_id: i64, reason: String },
    /// Adds a missing item, including tasks for agents (type "complex").
    Add { reason: String, item: Item },
}

pub enum Reviewer {
    None,
    Direct(Direct),
}

pub struct Direct {
    model: String,
    reasoning_effort: Option<String>,
}

impl Reviewer {
    pub fn new(config: &ReviewerConfig) -> Self {
        match config {
            ReviewerConfig::None => Self::None,
            ReviewerConfig::Direct(config) => Self::Direct(Direct {
                model: config.model.clone(),
                reasoning_effort: config.reasoning_effort.clone(),
            }),
        }
    }

    pub fn name(&self) -> &'static str {
        match self {
            Self::None => "none",
            Self::Direct(_) => "direct",
        }
    }

    pub fn is_enabled(&self) -> bool {
        !matches!(self, Self::None)
    }

    pub async fn review(&self, llm: &LlmClient, tz: Tz, batch: &ReviewBatch) -> anyhow::Result<JsonAnswer<ReviewAnswer>> {
        match self {
            Self::None => bail!("no reviewer is configured"),
            Self::Direct(direct) => {
                let options = ChatOptions {
                    model: &direct.model,
                    temperature: None,
                    template_kwargs: direct.reasoning_effort.as_ref().map(|effort| json!({ "reasoning_effort": effort })),
                    timeout: Duration::from_secs(30 * 60),
                };
                let schema = classify::strict_schema::<ReviewAnswer>();
                llm.chat_json(&options, SYSTEM_PROMPT, &user_prompt(batch, tz), schema).await
            }
        }
    }
}

pub const SYSTEM_PROMPT: &str = r#"You are the reviewer of koun, the personal assistant of a French-speaking person with ADHD. They record voice messages. A fast, small model has already turned each message into simple items and applied them: todos, reminders, events and notes. It only handles simple things and it makes mistakes. You reread every message and fix the result. You answer with JSON only.

For each capture of the batch, in the order given, write one entry, even when nothing changes:
1. Reread the transcript and check every active item: right type, right date and time, nothing merged, nothing invented, nothing missing. A detail said in another sentence belongs in the item it concerns.
2. "replace" an item that is wrong with the full corrected item, "cancel" an item that should not exist, "add" what is missing. Every change has a short reason in French: the user reads it.
3. Settle doubts ("doubt"). If the transcript settles it, replace the item with "doubt": null. If only the user can answer, keep the doubt and ask a short "question" in French. Otherwise "question" is null.
4. Requests the fast model cannot handle (research, writing an email or a message, changing a document or a list, contacting someone, anything with several steps) become an "add" of a "complex" item. An agent will do it without hearing the audio and without seeing the other messages, so "instructions" must be complete and self-contained, in French, with every useful detail of the message: who, what, what is already done, constraints, deadline. One complex item per task.
5. When part of a message can be understood in two meaningfully different ways (who is concerned or invited, which day, what to say), do not pick one silently: ask the user a "question" that names both readings. If it concerns a task for an agent, still create it, and write the ambiguity into its instructions so that the agent follows the most likely reading, says which one it chose, and mentions the other.
6. Never change items marked user_locked, done or cancelled, unless a new message of the user asks for that change. "Historique" says who changed each item and why: do not undo what the user did.
7. The user may write to you about a capture ("Échanges"). Their messages marked [NOUVEAU] are for you now: they answer your question, correct or refine what koun made of the message, or ask for more. They win over the transcript and over your earlier choices: apply them to the items ("replace", "cancel", "add", including a task for an agent), drop the doubts they settle, and do not ask again what they settle. Then write a "reply" to the user in French, one or two short sentences: what you changed, or why you changed nothing. Older messages were already handled: keep them in mind, do not apply them again. Without a new message, "reply" is null.
   When there is no transcript (the recording failed or was empty), the user's messages say what they recorded: make the items from them, and copy "excerpt" from their words.
8. Do not touch what is right: never "replace" an item with an identical copy. No change at all is a perfectly good answer.

Item format: dates are written in French with their weekday, like "vendredi 2027-01-01", and with a time like "vendredi 2027-01-01 13:30". Copy them from the calendar; the weekday must match the date. A weekday said alone ("vendredi") is the next such day after the day of the recording. Reminders without a time: matin 09:00, midi 12:00, après-midi 14:00, soir 19:00, and 09:00 when no moment was said. "excerpt" copies the words of the transcript the item comes from.

"summary": one or two sentences in French telling the user what you changed in the batch, or that everything was right."#;

fn state_label(state: ItemState) -> &'static str {
    match state {
        ItemState::Active => "actif",
        ItemState::Done => "fait",
        ItemState::Cancelled => "annulé",
    }
}

pub fn user_prompt(batch: &ReviewBatch, tz: Tz) -> String {
    let first_day = batch
        .captures
        .iter()
        .map(|entry| entry.capture.recorded_at.with_timezone(&tz).date_naive())
        .min();
    let mut out = String::new();
    if let Some(first_day) = first_day {
        out.push_str("Calendrier :\n");
        out.push_str(&classify::plain_calendar(first_day, 60));
    }
    out.push_str("\nCaptures :\n");
    for entry in &batch.captures {
        let capture = &entry.capture;
        let recorded = capture.recorded_at.with_timezone(&tz);
        let transcript = capture.transcript.as_deref().unwrap_or("").split_whitespace().collect::<Vec<_>>().join(" ");
        let transcript = match (transcript.is_empty(), &capture.error) {
            (false, _) => format!("« {transcript} »"),
            (true, Some(error)) => format!("aucune, le traitement a échoué ({error})."),
            (true, None) => "aucune parole détectée.".to_owned(),
        };
        let _ = write!(
            out,
            "\n### Capture {}\nEnregistrée le {} {} à {}.\nTranscription : {transcript}\n",
            capture.id,
            classify::weekday_fr(chrono::Datelike::weekday(&recorded)),
            recorded.format("%Y-%m-%d"),
            recorded.format("%H:%M"),
        );
        if let Some(question) = &capture.question {
            let _ = writeln!(out, "Question encore ouverte : {question}");
        }
        if !entry.messages.is_empty() {
            out.push_str("Échanges :\n");
            for message in &entry.messages {
                let at = message.at.with_timezone(&tz).format("%Y-%m-%d %H:%M");
                let who = match (message.author, message.question) {
                    (Actor::User, _) if message.review_id == Some(batch.review.id) => "[NOUVEAU] L'utilisateur",
                    (Actor::User, _) => "L'utilisateur",
                    (Actor::Reviewer, true) => "Toi, question",
                    (Actor::Reviewer, false) => "Toi",
                    (_, true) => "Un agent, question",
                    (_, false) => "Un agent",
                };
                let _ = writeln!(out, "- {who} ({at}) : « {} »", message.text);
            }
        }
        out.push_str("Éléments :\n");
        if entry.items.is_empty() {
            out.push_str("(aucun)\n");
        }
        for record in &entry.items {
            let json = serde_json::to_string(&record.item.0).unwrap_or_default();
            let lock = if record.user_locked { ", user_locked" } else { "" };
            let _ = writeln!(out, "- id {} ({}{lock}) : {json}", record.id, state_label(record.state));
        }
        if !entry.changes.is_empty() {
            out.push_str("Historique :\n");
            for change in &entry.changes {
                let at = change.at.with_timezone(&tz).format("%Y-%m-%d %H:%M");
                let action = match change.action {
                    ChangeAction::Created => "créé",
                    ChangeAction::Updated => "modifié",
                    ChangeAction::Completed => "fait",
                    ChangeAction::Cancelled => "annulé",
                    ChangeAction::Reopened => "rouvert",
                };
                let who = match change.actor {
                    Actor::User => "l'utilisateur",
                    Actor::Classifier => "le tri rapide",
                    Actor::Reviewer => "toi",
                    Actor::Agent => "un agent",
                };
                let reason = change.reason.as_deref().map(|r| format!(" — {r}")).unwrap_or_default();
                let _ = writeln!(out, "- {at} : id {} {action} par {who}{reason}", change.item_id);
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_a_typical_answer() {
        let answer = r#"{"captures": [{"capture_id": "805e6169-67af-49e8-9496-1e700fca51e5", "changes": [
            {"action": "replace", "item_id": 83, "reason": "Vendredi après-midi, pas jeudi", "item": {"type": "reminder", "excerpt": "x", "title": "Appeler Gwen", "at": "vendredi 2027-01-01 14:00", "insistence": "normal", "doubt": null}},
            {"action": "cancel", "item_id": 84, "reason": "Doublon"},
            {"action": "add", "reason": "Demande d'écrire un mail", "item": {"type": "complex", "excerpt": "x", "title": "Écrire à Gwen", "instructions": "…", "doubt": null}}
        ], "question": null, "reply": "C'est corrigé : vendredi après-midi."}], "summary": "Un rappel corrigé."}"#;
        let answer: ReviewAnswer = serde_json::from_str(answer).unwrap();
        assert_eq!(answer.captures[0].changes.len(), 3);
        assert!(matches!(answer.captures[0].changes[2], Change::Add { item: Item::Complex(_), .. }));
    }

    #[test]
    fn schema_offers_every_change_and_item_type() {
        let schema = classify::strict_schema::<ReviewAnswer>();
        let text = schema.to_string();
        for needle in [r#""const":"replace""#, r#""const":"cancel""#, r#""const":"add""#, r#""const":"complex""#] {
            assert!(text.contains(needle), "missing {needle}");
        }
    }
}
