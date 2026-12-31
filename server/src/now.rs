//! "Maintenant": what is left to do, grouped by when. Days follow the server's time zone.

use chrono::{DateTime, Days, FixedOffset, NaiveDate, NaiveTime, TimeZone, Utc};
use chrono_tz::Tz;
use schemars::JsonSchema;
use serde::Serialize;
use sqlx::SqlitePool;
use uuid::fmt::Hyphenated;

use crate::{
    db,
    items::{self, Completion, ItemKind, ItemRecord},
};

/// How many days after today "upcoming" covers.
pub const UPCOMING_DAYS: u64 = 7;

/// A question of the reviewer waiting for the user.
#[derive(Debug, Serialize, JsonSchema)]
#[schemars(rename = "OpenQuestion")]
pub struct Question {
    #[schemars(with = "uuid::Uuid")]
    pub capture_id: Hyphenated,
    pub recorded_at: DateTime<FixedOffset>,
    pub question: String,
}

/// What is left to do, grouped by when.
#[derive(Debug, Serialize, JsonSchema)]
pub struct Now {
    pub date: NaiveDate,
    /// Local time, "10:30".
    pub time: String,
    /// Open questions of the reviewer, oldest first.
    pub questions: Vec<Question>,
    /// Todos and reminders due before today and still open.
    pub overdue: Vec<ItemRecord>,
    /// Due today, past times included.
    pub today: Vec<ItemRecord>,
    /// From tomorrow to `upcoming_until` included.
    pub upcoming: Vec<ItemRecord>,
    pub upcoming_until: NaiveDate,
    /// Important items after `upcoming_until`, however far.
    pub important_later: Vec<ItemRecord>,
    /// How many other items come after `upcoming_until` (the agenda shows them).
    pub later_count: usize,
    /// Todos without a date, oldest first.
    pub undated: Vec<ItemRecord>,
    /// Tasks for agents, oldest first.
    pub agents: Vec<ItemRecord>,
    /// Done today, most recent first.
    pub done_today: Vec<Completion>,
}

pub async fn load(pool: &SqlitePool, tz: Tz, now: DateTime<Utc>) -> sqlx::Result<Now> {
    let local = now.with_timezone(&tz);
    let today = local.date_naive();
    let start_of_day = tz
        .from_local_datetime(&today.and_time(NaiveTime::MIN))
        .earliest()
        .map_or(now, |start| start.with_timezone(&Utc));
    let mut conn = pool.acquire().await?;
    let open = items::list_open(&mut *conn, today).await?;
    let done_today = items::list_completed_since(&mut conn, start_of_day).await?;
    let questions = db::list_with_question(&mut *conn)
        .await?
        .into_iter()
        .filter_map(|capture| {
            Some(Question { capture_id: capture.id, recorded_at: capture.recorded_at, question: capture.question? })
        })
        .collect();
    let mut plan = group(today, open);
    plan.time = local.format("%H:%M").to_string();
    plan.questions = questions;
    plan.done_today = done_today;
    Ok(plan)
}

/// Sorts open items (from [`items::list_open`], already in date order) into the groups of [`Now`].
fn group(today: NaiveDate, open: Vec<ItemRecord>) -> Now {
    let upcoming_until = today.checked_add_days(Days::new(UPCOMING_DAYS)).unwrap_or(today);
    let mut now = Now {
        date: today,
        time: String::new(),
        questions: Vec::new(),
        overdue: Vec::new(),
        today: Vec::new(),
        upcoming: Vec::new(),
        upcoming_until,
        important_later: Vec::new(),
        later_count: 0,
        undated: Vec::new(),
        agents: Vec::new(),
        done_today: Vec::new(),
    };
    for record in open {
        if record.kind == ItemKind::Complex {
            now.agents.push(record);
            continue;
        }
        match record.due_date {
            None if record.kind == ItemKind::Todo => now.undated.push(record),
            None => {}
            Some(date) if date < today => now.overdue.push(record),
            Some(date) if date == today => now.today.push(record),
            Some(date) if date <= upcoming_until => now.upcoming.push(record),
            Some(_) if record.item.is_important() => now.important_later.push(record),
            Some(_) => now.later_count += 1,
        }
    }
    now
}

#[cfg(test)]
mod tests {
    use chrono::{Datelike, NaiveDateTime};

    use super::*;
    use crate::{
        classify::{Complex, Day, DayTime, Event, Insistence, Item, LocalTime, Reminder, Todo},
        items::{Actor, ItemState},
    };

    fn date(y: i32, m: u32, d: u32) -> NaiveDate {
        NaiveDate::from_ymd_opt(y, m, d).unwrap()
    }

    fn day(date: NaiveDate) -> Day {
        Day { said: date.weekday(), date }
    }

    fn todo(title: &str, due: Option<NaiveDate>) -> Item {
        Item::Todo(Todo { excerpt: title.into(), title: title.into(), due: due.map(day), doubt: None })
    }

    fn reminder(title: &str, at: NaiveDateTime, insistence: Insistence) -> Item {
        Item::Reminder(Reminder {
            excerpt: title.into(),
            title: title.into(),
            at: DayTime { said: at.weekday(), at },
            insistence,
            doubt: None,
        })
    }

    fn event(title: &str, on: NaiveDate, time: Option<&str>) -> Item {
        Item::Event(Event {
            excerpt: title.into(),
            title: title.into(),
            date: day(on),
            time: time.map(|t| LocalTime(NaiveTime::parse_from_str(t, "%H:%M").unwrap())),
            duration_minutes: None,
            location: None,
            doubt: None,
        })
    }

    fn task(title: &str) -> Item {
        Item::Complex(Complex { excerpt: title.into(), title: title.into(), instructions: title.into(), doubt: None })
    }

    fn titles(records: &[ItemRecord]) -> Vec<&str> {
        records.iter().map(|record| record.item.title()).collect()
    }

    /// Tuesday 29 December 2026, 10:30 in Paris.
    fn now() -> DateTime<Utc> {
        "2026-12-29T09:30:00Z".parse().unwrap()
    }

    #[tokio::test]
    async fn groups_open_items_by_when() {
        let pool = db::test_pool().await;
        let tz: Tz = "Europe/Paris".parse().unwrap();
        let at = |d: NaiveDate, t: &str| d.and_time(NaiveTime::parse_from_str(t, "%H:%M").unwrap());
        let today = date(2026, 12, 29);
        let new = [
            todo("Formulaire CAF", Some(date(2026, 12, 28))),
            event("Fête passée", date(2026, 12, 27), None),
            reminder("Garage", at(today, "10:00"), Insistence::Normal),
            event("Réunion", today, Some("14:00")),
            todo("Colis", Some(today)),
            reminder("Mairie", at(date(2026, 12, 30), "10:00"), Insistence::Normal),
            event("Rentrée", date(2027, 1, 5), Some("08:30")),
            event("Dentiste", date(2027, 1, 15), Some("16:15")),
            reminder("Carte d'identité", at(date(2027, 1, 20), "09:00"), Insistence::Important),
            todo("Boutures", None),
            task("Écrire à Claire"),
            Item::Note(crate::classify::Note {
                excerpt: "x".into(),
                title: "Idée".into(),
                content: "x".into(),
                tags: vec![],
                doubt: None,
            }),
        ];
        let mut conn = pool.acquire().await.unwrap();
        for item in &new {
            items::create(&mut conn, None, item, Actor::Classifier, None).await.unwrap();
        }
        let done = items::create(&mut conn, None, &todo("Papiers", None), Actor::Classifier, None).await.unwrap();
        items::set_state(&mut conn, done, ItemState::Done, Actor::User, None).await.unwrap();
        drop(conn);

        let plan = load(&pool, tz, now()).await.unwrap();
        assert_eq!(plan.date, today);
        assert_eq!(plan.time, "10:30");
        assert_eq!(titles(&plan.overdue), ["Formulaire CAF"]);
        // No time first, then by time.
        assert_eq!(titles(&plan.today), ["Colis", "Garage", "Réunion"]);
        assert_eq!(plan.upcoming_until, date(2027, 1, 5));
        assert_eq!(titles(&plan.upcoming), ["Mairie", "Rentrée"]);
        assert_eq!(titles(&plan.important_later), ["Carte d'identité"]);
        assert_eq!(plan.later_count, 1);
        assert_eq!(titles(&plan.undated), ["Boutures"]);
        assert_eq!(titles(&plan.agents), ["Écrire à Claire"]);
        assert_eq!(plan.done_today.len(), 1);
        assert_eq!(plan.done_today[0].record.item.title(), "Papiers");
        assert_eq!(plan.done_today[0].completed_by, Actor::User);
        assert_eq!(plan.today[1].due_time.as_deref(), Some("10:00"));
    }

    #[tokio::test]
    async fn lists_items_between_two_days() {
        let pool = db::test_pool().await;
        let mut conn = pool.acquire().await.unwrap();
        for (title, on) in [("Avant", date(2027, 1, 3)), ("Début", date(2027, 1, 4)), ("Fin", date(2027, 1, 10))] {
            items::create(&mut conn, None, &event(title, on, None), Actor::Classifier, None).await.unwrap();
        }
        let after = items::create(&mut conn, None, &event("Après", date(2027, 1, 11), None), Actor::Classifier, None)
            .await
            .unwrap();
        let cancelled = items::create(&mut conn, None, &event("Annulé", date(2027, 1, 5), None), Actor::Classifier, None)
            .await
            .unwrap();
        items::set_state(&mut conn, cancelled, ItemState::Cancelled, Actor::User, None).await.unwrap();

        let found = items::list_due_between(&mut *conn, date(2027, 1, 4), date(2027, 1, 10)).await.unwrap();
        assert_eq!(titles(&found), ["Début", "Fin"]);

        // Moving an item moves it in the agenda.
        items::update(&mut conn, after, &event("Après", date(2027, 1, 6), Some("09:00")), Actor::User, None)
            .await
            .unwrap();
        let found = items::list_due_between(&mut *conn, date(2027, 1, 4), date(2027, 1, 10)).await.unwrap();
        assert_eq!(titles(&found), ["Début", "Après", "Fin"]);
    }
}
