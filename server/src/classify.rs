//! Item types, and the first pass: turning a transcript into simple items. The JSON schemas the models
//! must follow are generated from these types, so the model output and the Rust code cannot drift apart.

use std::{borrow::Cow, fmt};

use chrono::{DateTime, Datelike, Days, NaiveDate, NaiveDateTime, NaiveTime, Weekday};
use chrono_tz::Tz;
use schemars::{JsonSchema, Schema, SchemaGenerator, generate::SchemaSettings, json_schema};
use serde::{Deserialize, Deserializer, Serialize, Serializer, de};

use crate::items::ItemKind;

#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Classification {
    /// Every simple instruction in the message, in the order spoken. Empty if there is none.
    pub items: Vec<QuickItem>,
}

/// What the first pass may create: only simple things. Tasks for agents come from the reviewer.
#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum QuickItem {
    Todo(Todo),
    Reminder(Reminder),
    Event(Event),
    Note(Note),
}

impl From<QuickItem> for Item {
    fn from(item: QuickItem) -> Self {
        match item {
            QuickItem::Todo(i) => Self::Todo(i),
            QuickItem::Reminder(i) => Self::Reminder(i),
            QuickItem::Event(i) => Self::Event(i),
            QuickItem::Note(i) => Self::Note(i),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Item {
    Todo(Todo),
    Reminder(Reminder),
    Event(Event),
    Note(Note),
    Complex(Complex),
}

#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Todo {
    /// Exact words of the transcript this item comes from.
    pub excerpt: String,
    /// Short and imperative, e.g. "Appeler le garage".
    pub title: String,
    /// Deadline, if one was said.
    pub due: Option<Day>,
    /// Null when sure. Otherwise, what is ambiguous.
    pub doubt: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Reminder {
    pub excerpt: String,
    pub title: String,
    /// When to notify.
    pub at: DayTime,
    pub insistence: Insistence,
    pub doubt: Option<String>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, JsonSchema)]
#[serde(rename_all = "snake_case")]
pub enum Insistence {
    /// Only shown in lists and the daily brief.
    Low,
    /// Notification repeated until handled.
    Normal,
    /// Appointments, birthdays, anything costly to miss.
    Important,
}

#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Event {
    pub excerpt: String,
    pub title: String,
    pub date: Day,
    /// Start time, null for all-day events.
    pub time: Option<LocalTime>,
    pub duration_minutes: Option<u32>,
    pub location: Option<String>,
    pub doubt: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Note {
    pub excerpt: String,
    pub title: String,
    /// The information to remember, rewritten clearly and completely.
    pub content: String,
    /// People, places or topics this is about.
    pub tags: Vec<String>,
    pub doubt: Option<String>,
}

/// A task for an agent (research, writing, changing a document, several steps). Only the reviewer
/// creates them; they are then handed to the task runner.
#[derive(Debug, Clone, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Complex {
    pub excerpt: String,
    pub title: String,
    /// Complete instructions for an agent that will not hear the audio.
    pub instructions: String,
    pub doubt: Option<String>,
}

impl Item {
    pub fn kind(&self) -> ItemKind {
        match self {
            Self::Todo(_) => ItemKind::Todo,
            Self::Reminder(_) => ItemKind::Reminder,
            Self::Event(_) => ItemKind::Event,
            Self::Note(_) => ItemKind::Note,
            Self::Complex(_) => ItemKind::Complex,
        }
    }

    pub fn title(&self) -> &str {
        match self {
            Self::Todo(i) => &i.title,
            Self::Reminder(i) => &i.title,
            Self::Event(i) => &i.title,
            Self::Note(i) => &i.title,
            Self::Complex(i) => &i.title,
        }
    }

    pub fn doubt(&self) -> Option<&str> {
        match self {
            Self::Todo(i) => i.doubt.as_deref(),
            Self::Reminder(i) => i.doubt.as_deref(),
            Self::Event(i) => i.doubt.as_deref(),
            Self::Note(i) => i.doubt.as_deref(),
            Self::Complex(i) => i.doubt.as_deref(),
        }
        .filter(|doubt| !doubt.trim().is_empty())
    }

    fn doubt_mut(&mut self) -> &mut Option<String> {
        match self {
            Self::Todo(i) => &mut i.doubt,
            Self::Reminder(i) => &mut i.doubt,
            Self::Event(i) => &mut i.doubt,
            Self::Note(i) => &mut i.doubt,
            Self::Complex(i) => &mut i.doubt,
        }
    }

    fn add_doubt(&mut self, reason: &str) {
        let doubt = self.doubt_mut();
        *doubt = Some(match doubt.take().filter(|d| !d.trim().is_empty()) {
            Some(existing) => format!("{existing} ; {reason}"),
            None => reason.to_owned(),
        });
    }

    pub fn excerpt(&self) -> &str {
        match self {
            Self::Todo(i) => &i.excerpt,
            Self::Reminder(i) => &i.excerpt,
            Self::Event(i) => &i.excerpt,
            Self::Note(i) => &i.excerpt,
            Self::Complex(i) => &i.excerpt,
        }
    }

    /// When the item is due, in local time: a todo's deadline, when a reminder fires, an event's day and
    /// start time. Notes and tasks for agents have no date.
    pub fn due(&self) -> Option<(NaiveDate, Option<NaiveTime>)> {
        match self {
            Self::Todo(Todo { due: Some(due), .. }) => Some((due.date, None)),
            Self::Reminder(r) => Some((r.at.at.date(), Some(r.at.at.time()))),
            Self::Event(e) => Some((e.date.date, e.time.map(|time| time.0))),
            Self::Todo(Todo { due: None, .. }) | Self::Note(_) | Self::Complex(_) => None,
        }
    }

    /// Costly to miss: shown even when far away.
    pub fn is_important(&self) -> bool {
        matches!(self, Self::Reminder(Reminder { insistence: Insistence::Important, .. }))
    }

    /// Checks the model cannot be trusted with: a weekday that does not match the date means it picked
    /// the wrong calendar row, a weekday said alone has only one right date, and a date in the past
    /// usually means a misheard or miscomputed date.
    pub fn check(&mut self, now: NaiveDateTime) {
        let (said, date, in_past) = match self {
            Self::Reminder(r) => (r.at.said, r.at.at.date(), r.at.at < now - chrono::Duration::minutes(1)),
            Self::Event(e) => (e.date.said, e.date.date, e.date.date < now.date()),
            Self::Todo(Todo { due: Some(due), .. }) => (due.said, due.date, due.date < now.date()),
            Self::Todo(Todo { due: None, .. }) | Self::Note(_) | Self::Complex(_) => return,
        };
        if let Some(mismatch) = weekday_mismatch(said, date) {
            self.add_doubt(&mismatch);
        }
        if let Some(expected) = date_of_lone_weekday(self.excerpt(), now.date())
            && expected != date
        {
            self.add_doubt(&format!(
                "« {} » devrait être le {}, pas le {}",
                weekday_fr(expected.weekday()),
                expected.format("%d/%m/%Y"),
                date.format("%d/%m/%Y")
            ));
        }
        if in_past {
            self.add_doubt("date dans le passé");
        }
        if let Self::Reminder(reminder) = self
            && reminder.at.at.time() == NaiveTime::MIN
        {
            self.add_doubt("rappel à minuit, l'heure n'a sans doute pas été précisée");
        }
    }
}

macro_rules! local_time_type {
    ($name:ident, $inner:ty, $format:literal, $pattern:literal, $example:literal) => {
        #[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
        pub struct $name(pub $inner);

        impl Serialize for $name {
            fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
                serializer.collect_str(&self.0.format($format))
            }
        }

        impl<'de> Deserialize<'de> for $name {
            fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
                let raw = Cow::<str>::deserialize(deserializer)?;
                <$inner>::parse_from_str(&raw, $format)
                    .map(Self)
                    .map_err(|_| de::Error::custom(format!("expected {}, got {raw:?}", $example)))
            }
        }

        impl JsonSchema for $name {
            fn schema_name() -> Cow<'static, str> {
                stringify!($name).into()
            }

            fn inline_schema() -> bool {
                true
            }

            fn json_schema(_: &mut SchemaGenerator) -> Schema {
                json_schema!({ "type": "string", "pattern": $pattern, "examples": [$example] })
            }
        }

        impl fmt::Display for $name {
            fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                self.0.format($format).fmt(f)
            }
        }
    };
}

local_time_type!(LocalTime, NaiveTime, "%H:%M", "^[0-9]{2}:[0-9]{2}$", "14:30");

const WEEKDAY_PATTERN: &str = "(lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)";

/// A date written with its French weekday, e.g. "vendredi 2027-01-01", copied by the model from the calendar.
/// Small models often pick the wrong row; the weekday lets [`Item::check`] catch it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Day {
    pub said: Weekday,
    pub date: NaiveDate,
}

/// Like [`Day`] with a time: "vendredi 2027-01-01 13:30".
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DayTime {
    pub said: Weekday,
    pub at: NaiveDateTime,
}

fn parse_weekday(name: &str) -> Option<Weekday> {
    let index = WEEKDAYS_FR.iter().position(|day| *day == name)?;
    Weekday::try_from(u8::try_from(index).ok()?).ok()
}

fn split_weekday<E: de::Error>(raw: &str, example: &str) -> Result<(Weekday, String), E> {
    raw.split_once(' ')
        .and_then(|(day, rest)| Some((parse_weekday(day)?, rest.to_owned())))
        .ok_or_else(|| E::custom(format!("expected {example}, got {raw:?}")))
}

impl Serialize for Day {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.collect_str(&format_args!("{} {}", weekday_fr(self.said), self.date.format("%Y-%m-%d")))
    }
}

impl<'de> Deserialize<'de> for Day {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        const EXAMPLE: &str = "\"vendredi 2027-01-01\"";
        let raw = Cow::<str>::deserialize(deserializer)?;
        let (said, rest) = split_weekday(&raw, EXAMPLE)?;
        let date = NaiveDate::parse_from_str(&rest, "%Y-%m-%d")
            .map_err(|_| de::Error::custom(format!("expected {EXAMPLE}, got {raw:?}")))?;
        Ok(Self { said, date })
    }
}

impl JsonSchema for Day {
    fn schema_name() -> Cow<'static, str> {
        "Day".into()
    }

    fn inline_schema() -> bool {
        true
    }

    fn json_schema(_: &mut SchemaGenerator) -> Schema {
        let pattern = format!("^{WEEKDAY_PATTERN} [0-9]{{4}}-[0-9]{{2}}-[0-9]{{2}}$");
        json_schema!({ "type": "string", "pattern": pattern, "examples": ["vendredi 2027-01-01"] })
    }
}

impl Serialize for DayTime {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.collect_str(&format_args!("{} {}", weekday_fr(self.said), self.at.format("%Y-%m-%d %H:%M")))
    }
}

impl<'de> Deserialize<'de> for DayTime {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        const EXAMPLE: &str = "\"vendredi 2027-01-01 13:30\"";
        let raw = Cow::<str>::deserialize(deserializer)?;
        let (said, rest) = split_weekday(&raw, EXAMPLE)?;
        let at = NaiveDateTime::parse_from_str(&rest, "%Y-%m-%d %H:%M")
            .map_err(|_| de::Error::custom(format!("expected {EXAMPLE}, got {raw:?}")))?;
        Ok(Self { said, at })
    }
}

impl JsonSchema for DayTime {
    fn schema_name() -> Cow<'static, str> {
        "DayTime".into()
    }

    fn inline_schema() -> bool {
        true
    }

    fn json_schema(_: &mut SchemaGenerator) -> Schema {
        let pattern = format!("^{WEEKDAY_PATTERN} [0-9]{{4}}-[0-9]{{2}}-[0-9]{{2}} [0-9]{{2}}:[0-9]{{2}}$");
        json_schema!({ "type": "string", "pattern": pattern, "examples": ["vendredi 2027-01-01 13:30"] })
    }
}

/// The date meant by a weekday said alone ("vendredi", "ce vendredi"): the next one after today.
/// Returns `None` when the excerpt says more than that ("vendredi prochain", "vendredi 15", two
/// weekdays…), since those are ambiguous or need more than a lookup.
fn date_of_lone_weekday(excerpt: &str, today: NaiveDate) -> Option<NaiveDate> {
    const QUALIFIERS: [&str; 5] = ["prochain", "en huit", "d'après", "suivant", "dernier"];
    let lowered = excerpt.to_lowercase();
    let words: Vec<&str> = lowered
        .split(|c: char| !c.is_alphanumeric() && c != '\'')
        .filter(|word| !word.is_empty())
        .collect();
    let mut found = words
        .iter()
        .enumerate()
        .filter_map(|(index, word)| Some((index, parse_weekday(word)?)));
    let (index, weekday) = found.next()?;
    if found.next().is_some() {
        return None;
    }
    let after = words[index + 1..].join(" ");
    let next_word = words.get(index + 1).copied().unwrap_or_default();
    if QUALIFIERS.iter().any(|q| after.starts_with(q)) || next_word.starts_with(|c: char| c.is_ascii_digit()) {
        return None;
    }
    let days_ahead = (weekday.num_days_from_monday() + 7 - today.weekday().num_days_from_monday() - 1) % 7 + 1;
    today.checked_add_days(Days::new(u64::from(days_ahead)))
}

fn weekday_mismatch(said: Weekday, date: NaiveDate) -> Option<String> {
    (said != date.weekday()).then(|| {
        format!(
            "jour incohérent : « {} » écrit, mais le {} est un {}",
            weekday_fr(said),
            date.format("%d/%m/%Y"),
            weekday_fr(date.weekday())
        )
    })
}

/// The schema of `T` as given to a model: everything inlined, every property required.
pub fn strict_schema<T: JsonSchema>() -> serde_json::Value {
    let generator = SchemaSettings::draft2020_12()
        .with(|settings| settings.inline_subschemas = true)
        .into_generator();
    let mut schema = generator.into_root_schema_for::<T>().to_value();
    require_all_properties(&mut schema);
    schema
}

pub fn schema() -> serde_json::Value {
    strict_schema::<Classification>()
}

/// Optional fields become required-but-nullable, so the model always writes them, `doubt` included,
/// instead of skipping the question.
fn require_all_properties(value: &mut serde_json::Value) {
    match value {
        serde_json::Value::Object(object) => {
            if let Some(serde_json::Value::Object(properties)) = object.get("properties") {
                let keys = properties.keys().cloned().map(serde_json::Value::String).collect();
                object.insert("required".into(), serde_json::Value::Array(keys));
            }
            object.values_mut().for_each(require_all_properties);
        }
        serde_json::Value::Array(values) => values.iter_mut().for_each(require_all_properties),
        _ => {}
    }
}

pub const SYSTEM_PROMPT: &str = r#"You sort the voice messages of a French-speaking person with ADHD into actions for their personal assistant. You receive the transcript of one message and answer with JSON only.

Rules:
- You only handle simple things, listed below. When part of the message asks for anything else (research, writing an email or a message, changing a document or a list, contacting someone, anything with several steps), skip that part entirely: a stronger assistant rereads every message and takes care of it.
- One message often contains several instructions. Output one item per distinct simple instruction, in the order spoken. Never merge two instructions.
- Types:
  - "todo": something to do, without a precise moment. Set "due" only if a deadline was said.
  - "reminder": the person wants to be notified at a moment ("rappelle-moi", "fais-moi penser", "préviens-moi"). "at" is when to notify. Without a time: matin 09:00, midi 12:00, après-midi 14:00, soir 19:00, and 09:00 when no moment of the day was said. Never 00:00 unless said. "Dans 2 heures" is relative to now.
  - "event": something happening on a date (rendez-vous, anniversaire, réunion, repas). "duration_minutes" is null unless a duration or end time was said. If the person also wants to be reminded of it, add a separate "reminder" item.
  - "note": information to remember (a fact, an idea, a preference, a gift idea, what someone said).
- Write titles and contents in the language of the message, usually French. Keep names exactly.
- "excerpt": copy the words of the transcript the item comes from, all of them, even when spread over several sentences.
- "doubt": null when sure. Otherwise explain briefly in French what is unclear (garbled transcript, unclear date, unclear type). Prefer a doubt over a guess.
- Dates: find the right line in the calendar given with the message and copy its day exactly, weekday included, e.g. "vendredi 2027-01-01". A weekday said alone ("vendredi") is the line marked "(ce vendredi)". Add the time after it when needed: "vendredi 2027-01-01 13:30".
- If the message contains nothing simple to handle, return {"items": []}.

Example, for a message recorded on lundi 2026-12-28 at 18:45:
Transcript: « Faut que j'appelle le garage avant jeudi. Ah et rappelle-moi demain soir de sortir les poubelles. Mets à jour la liste de courses, le lait c'est bon, j'en ai pris. Et note que Maël voudrait un livre sur les volcans pour son anniversaire. »
Answer (the shopping list update is skipped: changing a list is not a simple thing):
{"items": [
  {"type": "todo", "excerpt": "Faut que j'appelle le garage avant jeudi", "title": "Appeler le garage", "due": "jeudi 2026-12-31", "doubt": null},
  {"type": "reminder", "excerpt": "rappelle-moi demain soir de sortir les poubelles", "title": "Sortir les poubelles", "at": "mardi 2026-12-29 19:00", "insistence": "normal", "doubt": null},
  {"type": "note", "excerpt": "note que Maël voudrait un livre sur les volcans pour son anniversaire", "title": "Idée cadeau pour Maël", "content": "Maël voudrait un livre sur les volcans pour son anniversaire.", "tags": ["Maël", "cadeaux", "anniversaire"], "doubt": null}
]}"#;

const WEEKDAYS_FR: [&str; 7] = ["lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche"];

pub fn weekday_fr(day: Weekday) -> &'static str {
    WEEKDAYS_FR[day.num_days_from_monday() as usize]
}

/// `days` lines like "- vendredi 2027-01-01", starting at `start`.
pub fn plain_calendar(start: NaiveDate, days: u64) -> String {
    (0..days)
        .filter_map(|offset| start.checked_add_days(Days::new(offset)))
        .map(|day| format!("- {} {}\n", weekday_fr(day.weekday()), day.format("%Y-%m-%d")))
        .collect()
}

/// Small models compute dates badly, so the message comes with a ready-made calendar of the next six weeks.
pub fn user_prompt(transcript: &str, now: DateTime<Tz>) -> String {
    let today = now.date_naive();
    let mut prompt = format!(
        "Maintenant : {} {} {} ({})\n\nUn jour de la semaine dit seul désigne :\n",
        weekday_fr(today.weekday()),
        today.format("%Y-%m-%d"),
        now.format("%H:%M"),
        now.timezone().name(),
    );
    for offset in 1..=7 {
        let Some(day) = today.checked_add_days(Days::new(offset)) else { break };
        prompt.push_str(&format!("- « {0} » = {0} {1}\n", weekday_fr(day.weekday()), day.format("%Y-%m-%d")));
    }
    prompt.push_str("\nCalendrier :\n");
    for offset in 0..45 {
        let Some(day) = today.checked_add_days(Days::new(offset)) else { break };
        let weekday = weekday_fr(day.weekday());
        // "ce samedi" gives the model a word to match when the person only says "samedi".
        let label = match offset {
            0 => " (aujourd'hui)".to_owned(),
            1 => format!(" (demain, ce {weekday})"),
            2 => format!(" (après-demain, ce {weekday})"),
            3..=7 => format!(" (ce {weekday})"),
            _ => String::new(),
        };
        prompt.push_str(&format!("- {weekday} {}{label}\n", day.format("%Y-%m-%d")));
    }
    prompt.push_str(&format!("\nTranscription :\n« {} »", transcript.trim()));
    prompt
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_prompt_example() {
        let answer = SYSTEM_PROMPT.split("is not a simple thing):\n").nth(1).unwrap();
        let classification: Classification = serde_json::from_str(answer).unwrap();
        let items: Vec<Item> = classification.items.into_iter().map(Item::from).collect();
        let kinds: Vec<_> = items.iter().map(Item::kind).collect();
        assert_eq!(kinds, [ItemKind::Todo, ItemKind::Reminder, ItemKind::Note]);
        let now = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap().and_hms_opt(18, 45, 0).unwrap();
        for mut item in items {
            item.check(now);
            assert_eq!(item.doubt(), None, "the prompt example must be correct");
        }
    }

    fn event_on(said: Weekday, date: NaiveDate) -> Item {
        Item::Event(Event {
            excerpt: "x".into(),
            title: "x".into(),
            date: Day { said, date },
            time: None,
            duration_minutes: None,
            location: None,
            doubt: None,
        })
    }

    #[test]
    fn flags_weekday_not_matching_the_date() {
        let now = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap().and_hms_opt(19, 0, 0).unwrap();
        let mut item = event_on(Weekday::Fri, NaiveDate::from_ymd_opt(2026, 12, 31).unwrap());
        item.check(now);
        assert_eq!(item.doubt(), Some("jour incohérent : « vendredi » écrit, mais le 31/12/2026 est un jeudi"));
    }

    #[test]
    fn resolves_weekdays_said_alone() {
        let monday = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap();
        let friday = NaiveDate::from_ymd_opt(2027, 1, 1).unwrap();
        let next_monday = NaiveDate::from_ymd_opt(2027, 1, 4).unwrap();
        assert_eq!(date_of_lone_weekday("rendez-vous chez le médecin vendredi à 14h30", monday), Some(friday));
        assert_eq!(date_of_lone_weekday("Ce vendredi, on mange chez Gwen", monday), Some(friday));
        assert_eq!(date_of_lone_weekday("réunion lundi", monday), Some(next_monday));
        assert_eq!(date_of_lone_weekday("vendredi prochain", monday), None);
        assert_eq!(date_of_lone_weekday("vendredi en huit", monday), None);
        assert_eq!(date_of_lone_weekday("vendredi 15 janvier", monday), None);
        assert_eq!(date_of_lone_weekday("entre mardi et jeudi", monday), None);
        assert_eq!(date_of_lone_weekday("préviens-moi la veille", monday), None);
    }

    #[test]
    fn flags_lone_weekday_resolved_to_the_wrong_week() {
        let now = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap().and_hms_opt(19, 0, 0).unwrap();
        let mut item = event_on(Weekday::Fri, NaiveDate::from_ymd_opt(2027, 1, 8).unwrap());
        if let Item::Event(event) = &mut item {
            event.excerpt = "J'ai rendez-vous chez le médecin vendredi à 14h30".into();
        }
        item.check(now);
        assert_eq!(item.doubt(), Some("« vendredi » devrait être le 01/01/2027, pas le 08/01/2027"));
    }

    #[test]
    fn flags_reminders_at_midnight() {
        let now = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap().and_hms_opt(19, 0, 0).unwrap();
        let at: DayTime = serde_json::from_str(r#""vendredi 2027-01-08 00:00""#).unwrap();
        let mut item = Item::Reminder(Reminder {
            excerpt: "x".into(),
            title: "x".into(),
            at,
            insistence: Insistence::Normal,
            doubt: None,
        });
        item.check(now);
        assert_eq!(item.doubt(), Some("rappel à minuit, l'heure n'a sans doute pas été précisée"));
    }

    #[test]
    fn day_round_trips() {
        let day: Day = serde_json::from_str(r#""vendredi 2027-01-01""#).unwrap();
        assert_eq!(day, Day { said: Weekday::Fri, date: NaiveDate::from_ymd_opt(2027, 1, 1).unwrap() });
        assert_eq!(serde_json::to_string(&day).unwrap(), r#""vendredi 2027-01-01""#);
        let at: DayTime = serde_json::from_str(r#""vendredi 2027-01-01 13:30""#).unwrap();
        assert_eq!(at.at.format("%d/%m %H:%M").to_string(), "01/01 13:30");
    }

    /// The model writes fields in schema order: the excerpt must come first so it anchors the rest.
    #[test]
    fn schema_keeps_field_order() {
        let schema = schema();
        let variants = schema["properties"]["items"]["items"]["oneOf"].as_array().unwrap();
        assert_eq!(variants.len(), 4, "the first pass must not offer agent tasks");
        for variant in variants {
            let keys: Vec<_> = variant["properties"].as_object().unwrap().keys().collect();
            assert_eq!(keys[0], "type");
            assert_eq!(keys[1], "excerpt");
            assert_eq!(variant["required"].as_array().unwrap().len(), keys.len());
        }
    }

    #[test]
    fn rejects_malformed_dates() {
        let json = r#"{"items": [{"type": "reminder", "excerpt": "x", "title": "x", "at": "demain", "insistence": "normal", "doubt": null}]}"#;
        assert!(serde_json::from_str::<Classification>(json).is_err());
    }

    #[test]
    fn flags_dates_in_the_past() {
        let now = NaiveDate::from_ymd_opt(2026, 12, 28).unwrap().and_hms_opt(18, 45, 0).unwrap();
        let mut item = event_on(Weekday::Sun, NaiveDate::from_ymd_opt(2026, 12, 20).unwrap());
        item.check(now);
        assert_eq!(item.doubt(), Some("date dans le passé"));
    }

    #[test]
    fn calendar_starts_today() {
        let now = NaiveDate::from_ymd_opt(2026, 12, 28)
            .unwrap()
            .and_hms_opt(18, 45, 0)
            .unwrap()
            .and_local_timezone(chrono_tz::Europe::Paris)
            .unwrap();
        let prompt = user_prompt("test", now);
        assert!(prompt.starts_with("Maintenant : lundi 2026-12-28 18:45 (Europe/Paris)"));
        assert!(prompt.contains("- mardi 2026-12-29 (demain, ce mardi)"));
        assert!(prompt.contains("- vendredi 2027-01-01 (ce vendredi)"));
        assert!(prompt.contains("- vendredi 2027-01-08\n"));
    }
}
