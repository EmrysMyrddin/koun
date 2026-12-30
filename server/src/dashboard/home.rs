//! "Maintenant", the home page: what is left to do, in time order.

use axum::extract::State;
use chrono::{Datelike, Days, NaiveDate, NaiveTime};
use maud::{Html, html};

use super::{Clock, Nav, When, fr, icon, icon_with_class, is_late, page, post_form, task_line, timed_first};
use crate::{
    AppState,
    error::AppError,
    items::{Actor, ItemRecord},
    now::{self, Now},
};

/// "1 chose", "4 choses".
fn count(n: usize, word: &str) -> String {
    if n > 1 { format!("{n} {word}s") } else { format!("{n} {word}") }
}

pub async fn home(State(state): State<AppState>) -> Result<Html, AppError> {
    let mut clock = Clock::new(state.config.timezone);
    let plan = now::load(&state.pool, clock.tz, clock.utc).await?;
    let shown = plan
        .overdue
        .iter()
        .chain(&plan.today)
        .chain(&plan.upcoming)
        .chain(&plan.important_later)
        .chain(&plan.undated)
        .chain(&plan.agents)
        .chain(plan.done_today.iter().map(|done| &done.record));
    clock.load_sources(&state.pool, shown).await?;
    let title = fr::capitalize(&fr::long_date(clock.today(), clock.today()));
    Ok(page("Maintenant", Nav::Now, content(&plan, &clock, title)))
}

fn content(plan: &Now, clock: &Clock, title: String) -> Html {
    let nothing = plan.questions.is_empty()
        && plan.overdue.is_empty()
        && plan.today.is_empty()
        && plan.upcoming.is_empty()
        && plan.important_later.is_empty()
        && plan.undated.is_empty()
        && plan.agents.is_empty();
    html! {
        div class="page-head now-head" {
            h1 { (title) }
            p class="subtitle" {
                strong {
                    @if !plan.today.is_empty() {
                        (count(plan.today.len(), "chose")) " aujourd'hui"
                    } @else if all_done(plan) {
                        "Tout est fait pour aujourd'hui"
                    } @else {
                        "Rien de prévu aujourd'hui"
                    }
                }
                @if !plan.overdue.is_empty() { " · " (plan.overdue.len()) " en retard" }
                @if !plan.done_today.is_empty() { " · " (count(plan.done_today.len(), "faite")) }
            }
        }
        @for question in &plan.questions { (ask(question, clock)) }
        @if nothing {
            p class="empty" style="margin-top: 2rem" { "Rien à faire pour l'instant. Un message vocal, et Koun s'en occupe." }
        } @else {
            (overdue(plan, clock))
            (undated(plan, clock))
            (today(plan, clock))
            (upcoming(plan, clock))
            (agents(plan, clock))
        }
        (done_today(plan, clock))
    }
}

/// Nothing left for today, and something for today was done.
fn all_done(plan: &Now) -> bool {
    plan.today.is_empty() && plan.done_today.iter().any(|done| done.record.due_date == Some(plan.date))
}

/// An open question of the reviewer, with the field to answer it.
fn ask(question: &now::Question, clock: &Clock) -> Html {
    let recorded = question.recorded_at.with_timezone(&clock.tz);
    let action = format!("/captures/{}/answer", question.capture_id);
    html! {
        div class="ask" {
            (icon("question"))
            div class="text" {
                a href={ "/captures/" (question.capture_id) } { (question.question) }
                span class="hint" { "Le relecteur demande · " (fr::source(recorded, clock.today())) }
                (post_form(&action, "answer-inline", html! {
                    input class="input" name="answer" placeholder="Votre réponse…" aria-label="Votre réponse" autocomplete="off" required;
                    button class="btn btn-sm btn-primary" type="submit" { "Répondre" }
                }))
            }
        }
    }
}

/// A section that folds, and stays folded (see `assets/koun.js`).
fn foldable(fold: &str, class: &str, title: &str, sub: Option<&str>, count: usize, lines: Html) -> Html {
    html! {
        details class={ "group " (class) } data-fold=(fold) open {
            summary class="group-title" {
                (icon_with_class("chevron", "icon chev")) (title) " " span class="count" { (count) }
                @if let Some(sub) = sub { span class="sub" { (sub) } }
            }
            ul class="tasks" { (lines) }
        }
    }
}

fn overdue(plan: &Now, clock: &Clock) -> Html {
    if plan.overdue.is_empty() {
        return Html::default();
    }
    let lines = html! {
        @for record in &plan.overdue {
            @let date = record.due_date.unwrap_or(clock.today());
            @let days = (clock.today() - date).num_days();
            @let text = if days < 7 { fr::weekday_day(date) } else { fr::short_date(date, clock.today()) };
            (task_line(record, &clock.details(record), When { text, sub: Some(fr::days_ago(days)), late: true }))
        }
    };
    foldable("late", "late", "En retard", None, plan.overdue.len(), lines)
}

fn undated(plan: &Now, clock: &Clock) -> Html {
    if plan.undated.is_empty() {
        return Html::default();
    }
    let lines = html! {
        @for record in &plan.undated { (task_line(record, &clock.details(record), When::default())) }
    };
    foldable("someday", "", "Quand vous pourrez", Some("sans date"), plan.undated.len(), lines)
}

/// Today in time order, with a line at the present moment.
fn today(plan: &Now, clock: &Clock) -> Html {
    let now = clock.time();
    let ordered = timed_first(&plan.today);
    let has_times = ordered.iter().any(|record| record.due_time.is_some());
    // Before the first thing still ahead; things for the whole day come after the timed ones.
    let now_at = has_times.then(|| {
        ordered
            .iter()
            .position(|record| record.due_time.as_deref().is_none_or(|time| time > now.as_str()))
            .unwrap_or(ordered.len())
    });
    html! {
        section class="group" {
            h2 class="group-title" { "Aujourd'hui" }
            @if ordered.is_empty() && all_done(plan) {
                p class="all-done" { (icon("check")) "Tout est fait pour aujourd'hui. Bravo !" }
            } @else if ordered.is_empty() {
                p class="hint" { "Rien de prévu aujourd'hui." }
            } @else {
                ul class="tasks" {
                    @for (index, record) in ordered.iter().enumerate() {
                        @if now_at == Some(index) { (now_line(&now)) }
                        (task_line(record, &clock.details(record), today_when(record, clock)))
                    }
                    @if now_at == Some(ordered.len()) { (now_line(&now)) }
                }
            }
        }
    }
}

fn now_line(now: &str) -> Html {
    html! { li class="now-line" aria-label={ "Il est " (now) } { span { (now) } } }
}

fn today_when(record: &ItemRecord, clock: &Clock) -> When {
    let mut when = When::time(record);
    if is_late(record, clock) {
        when.late = true;
        let due = record.due_time.as_deref().and_then(|time| NaiveTime::parse_from_str(time, "%H:%M").ok());
        when.sub = due.map(|due| fr::minutes_ago((clock.now.time() - due).num_minutes()));
    }
    when
}

/// The next days, then important things further away, then the way to the agenda.
fn upcoming(plan: &Now, clock: &Clock) -> Html {
    let tomorrow = clock.today().checked_add_days(Days::new(1));
    let day_title = |date: NaiveDate| {
        if Some(date) == tomorrow {
            format!("Demain · {}", fr::weekday_number(date))
        } else {
            fr::capitalize(&fr::long_date(date, clock.today()))
        }
    };
    let mut days: Vec<(NaiveDate, Vec<&ItemRecord>)> = Vec::new();
    for record in &plan.upcoming {
        let Some(date) = record.due_date else { continue };
        match days.last_mut() {
            Some((day, records)) if *day == date => records.push(record),
            _ => days.push((date, vec![record])),
        }
    }
    html! {
        section class="group" {
            h2 class="group-title" { "À venir " span class="sub" { "les 7 prochains jours" } }
            @if days.is_empty() && plan.important_later.is_empty() {
                p class="hint" { "Rien de prévu cette semaine." }
            } @else {
                ul class="tasks" {
                    @for (date, records) in &days {
                        li class="day-sep" { (day_title(*date)) }
                        @for record in timed_first(records.iter().copied()) {
                            (task_line(record, &clock.details(record), When::time(record)))
                        }
                    }
                    @if !plan.important_later.is_empty() {
                        li class="day-sep important-sep" { (icon("zap")) "Plus loin, mais important" }
                        @for record in &plan.important_later {
                            @let date = record.due_date.unwrap_or(clock.today());
                            @let when = When {
                                text: fr::weekday_date(date, clock.today()),
                                sub: Some(fr::days_away((date - clock.today()).num_days())),
                                late: false,
                            };
                            (task_line(record, &clock.details(record), when))
                        }
                    }
                }
            }
            a class="more-link" href="/agenda" {
                "Tout l'agenda"
                @if plan.later_count > 0 {
                    span class="hint" {
                        " · " (count(plan.later_count, "autre")) " après le "
                        (plan.upcoming_until.day()) " " (fr::month_short(plan.upcoming_until))
                    }
                }
                (icon("chevron"))
            }
        }
    }
}

fn agents(plan: &Now, clock: &Clock) -> Html {
    if plan.agents.is_empty() {
        return Html::default();
    }
    html! {
        section class="group" {
            h2 class="group-title" { "Les agents s'en occupent" }
            ul class="tasks" {
                @for record in &plan.agents {
                    @let text = record.task_ref.clone().unwrap_or_else(|| "En attente".to_owned());
                    (task_line(record, &clock.details(record), When { text, ..When::default() }))
                }
            }
        }
    }
}

fn completed_by(actor: Actor) -> &'static str {
    match actor {
        Actor::User => "par vous",
        Actor::Agent => "par l'agent",
        Actor::Reviewer => "par le relecteur",
        Actor::Classifier => "dès le message",
    }
}

fn done_today(plan: &Now, clock: &Clock) -> Html {
    if plan.done_today.is_empty() {
        return Html::default();
    }
    html! {
        details class="disclosure done-today" id="done-today" {
            summary { (icon_with_class("chevron", "icon chev")) "Fait aujourd'hui · " (plan.done_today.len()) }
            ul class="tasks" {
                @for done in &plan.done_today {
                    @let by = format!("{}, {}", completed_by(done.completed_by), clock.local(done.completed_at).format("%H:%M"));
                    (task_line(&done.record, &[by], When::default()))
                }
            }
        }
    }
}
