//! "Agenda": six weeks from the current one as a grid, or one week with a row per day, and beside them the
//! detail of the day picked (in a drawer on a phone).

use std::collections::BTreeMap;

use axum::extract::{Query, State};
use axum_extra::extract::cookie::{Cookie, CookieJar, SameSite};
use chrono::{Datelike, Days, NaiveDate};
use maud::{Html, html};
use serde::Deserialize;

use super::{Clock, Nav, When, fr, icon, is_late, page, task_line, timed_first};
use crate::{
    AppState,
    error::AppError,
    items::{self, ItemKind, ItemRecord, ItemState},
};

/// The last view picked, for the next visit.
const VIEW_COOKIE: &str = "koun_agenda";
/// Items written in a day of the grid; the others are counted. The stylesheet shows the first three, and
/// more when the window is tall enough.
const SHOWN_PER_DAY: std::ops::RangeInclusive<usize> = 3..=6;
const WEEKDAYS: [&str; 7] = ["Lun.", "Mar.", "Mer.", "Jeu.", "Ven.", "Sam.", "Dim."];

#[derive(Deserialize)]
pub struct AgendaQuery {
    /// Any day of the first week shown; the current week by default.
    depuis: Option<NaiveDate>,
    /// `grille` or `semaine`; the last one picked by default.
    vue: Option<String>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum View {
    /// Six weeks, a week per row.
    Grid,
    /// One week, a day per row.
    Week,
}

impl View {
    fn parse(name: &str) -> Option<Self> {
        match name {
            "grille" => Some(Self::Grid),
            "semaine" => Some(Self::Week),
            _ => None,
        }
    }

    fn name(self) -> &'static str {
        match self {
            Self::Grid => "grille",
            Self::Week => "semaine",
        }
    }

    fn weeks(self) -> u64 {
        match self {
            Self::Grid => 6,
            Self::Week => 1,
        }
    }

    /// How far ‹ and › move.
    fn step(self) -> u64 {
        match self {
            Self::Grid => 4,
            Self::Week => 1,
        }
    }

    /// The weeks from `start`; the current ones when `start` is `None`.
    fn url(self, start: Option<NaiveDate>) -> String {
        match start {
            Some(start) => format!("/agenda?vue={}&depuis={start}", self.name()),
            None => format!("/agenda?vue={}", self.name()),
        }
    }
}

fn monday_of(date: NaiveDate) -> NaiveDate {
    date - Days::new(u64::from(date.weekday().num_days_from_monday()))
}

fn day_id(date: NaiveDate) -> String {
    format!("j-{}", date.format("%Y-%m-%d"))
}

pub async fn agenda(
    State(state): State<AppState>,
    jar: CookieJar,
    Query(query): Query<AgendaQuery>,
) -> Result<(CookieJar, Html), AppError> {
    let picked = query.vue.as_deref().and_then(View::parse);
    let view = picked.or_else(|| jar.get(VIEW_COOKIE).and_then(|c| View::parse(c.value()))).unwrap_or(View::Grid);
    let jar = match picked {
        Some(view) => jar.add(
            Cookie::build((VIEW_COOKIE, view.name()))
                .path("/")
                .http_only(true)
                .same_site(SameSite::Lax)
                .permanent(),
        ),
        None => jar,
    };

    let mut clock = Clock::new(state.config.timezone);
    let today = clock.today();
    let this_week = monday_of(today);
    let start = monday_of(query.depuis.unwrap_or(today));
    let end = start + Days::new(view.weeks() * 7 - 1);
    let records = items::list_due_between(&state.pool, start, end).await?;
    clock.load_sources(&state.pool, &records).await?;

    let mut by_day: BTreeMap<NaiveDate, Vec<&ItemRecord>> = BTreeMap::new();
    for record in &records {
        if let Some(date) = record.due_date {
            by_day.entry(date).or_default().push(record);
        }
    }
    let by_day: BTreeMap<NaiveDate, Vec<&ItemRecord>> =
        by_day.into_iter().map(|(date, records)| (date, timed_first(records))).collect();

    // The year once, at the end, when it must be written.
    let from = if start.year() == end.year() {
        format!("{} {}", start.day(), fr::month_short(start))
    } else {
        fr::short_date(start, today)
    };
    let title = format!("{from} – {}", fr::short_date(end, today));
    let step = view.step();
    let moved = |weeks: i64| {
        let monday = start.checked_add_signed(chrono::Duration::weeks(weeks)).unwrap_or(start);
        view.url((monday != this_week).then_some(monday))
    };
    let (earlier_label, later_label) = match view {
        View::Grid => ("4 semaines plus tôt", "4 semaines plus tard"),
        View::Week => ("Semaine précédente", "Semaine suivante"),
    };
    // The other view opens on the same weeks: the week of today when shown, else the first one.
    let anchor = if (start..=end).contains(&today) { this_week } else { start };
    let other_url = |other: View| {
        let monday = if other == view { start } else { anchor };
        other.url((monday != this_week).then_some(monday))
    };
    let days_of = |date: NaiveDate| by_day.get(&date).map_or(&[][..], Vec::as_slice);
    let content = html! {
        div class="cal-layout" {
            div class="cal-toolbar" {
                div class="cal-range" {
                    a class="btn btn-sm" href=(moved(-(step as i64))) data-weeks=(-(step as i64)) title=(earlier_label) aria-label=(earlier_label) { (icon("back")) }
                    h1 { (title) }
                    a class="btn btn-sm" href=(moved(step as i64)) data-weeks=(step) title=(later_label) aria-label=(later_label) { (icon("chevron")) }
                }
                div class="cal-actions" {
                    a class="btn btn-sm" href=(view.url(None)) data-weeks="0" { "Aujourd'hui" }
                    div class="seg" role="group" aria-label="Affichage" {
                        a class="btn btn-sm" href=(other_url(View::Grid)) aria-current=[(view == View::Grid).then_some("true")] title="6 semaines" aria-label="6 semaines" { (icon("event")) }
                        a class="btn btn-sm" href=(other_url(View::Week)) aria-current=[(view == View::Week).then_some("true")] title="Semaine" aria-label="Semaine" { (icon("list")) }
                    }
                }
            }
            div class="cal" {
                @if view == View::Grid {
                    div class="cal-weekdays" {
                        span class="wk-head" title="Semaine" { "S" }
                        @for weekday in WEEKDAYS { span { (weekday) } }
                    }
                }
                div class="cal-body" {
                    // For `koun.js`, which scrolls to other weeks: the view, where this window starts, and the
                    // default one. Each week starts with its `.wk`, followed by its days.
                    div class={ "cal-grid" @if view == View::Week { " week-view" } } data-view=(view.name()) data-span=(view.weeks()) data-start=(start) data-today=(this_week) {
                        @for week in 0..view.weeks() {
                            @let monday = start + Days::new(week * 7);
                            @let number = monday.iso_week().week();
                            div class=(if monday == this_week { "wk current" } else { "wk" }) data-week=(monday) title={ "Semaine " (number) } {
                                @if view == View::Week { "Semaine " } (number)
                            }
                            @for date in monday.iter_days().take(7) {
                                @match view {
                                    View::Grid => (cell(date, days_of(date), &clock)),
                                    View::Week => (day_row(date, days_of(date), &clock)),
                                }
                            }
                        }
                    }
                }
            }
            // Every day is rendered; the picked one shows, today by default.
            aside class="day-panel" aria-label="Détail du jour" {
                // On a phone, the panel is a drawer (koun.js).
                div class="drawer-bar" {
                    span class="drawer-handle" {}
                    button class="drawer-close" type="button" title="Fermer" aria-label="Fermer" { (icon("x")) }
                }
                (day_panel(&by_day, start, end, &clock))
            }
        }
    };
    Ok((jar, page("Agenda", Nav::Agenda, content)))
}

/// The classes a day has in both views: today, past, its month's tint, and where a month starts.
fn day_classes(class: &mut String, date: NaiveDate, today: NaiveDate) {
    let mut add = |name: &str, yes: bool| {
        if yes {
            class.push(' ');
            class.push_str(name);
        }
    };
    add("alt", date.month().is_multiple_of(2));
    add("past", date < today);
    add("today", date == today);
    add("first", date.day() == 1);
}

fn day_label(date: NaiveDate, records: &[&ItemRecord], clock: &Clock) -> String {
    let count = match records.len() {
        0 => "rien de prévu".to_owned(),
        1 => "1 élément".to_owned(),
        n => format!("{n} éléments"),
    };
    format!("{}, {count}", fr::capitalize(&fr::long_date(date, clock.today())))
}

/// A day of the week view: a row, its items one after the other while they fit. `koun.js` hides the
/// ones that do not and counts them in the last chip.
fn day_row(date: NaiveDate, records: &[&ItemRecord], clock: &Clock) -> Html {
    let mut class = String::from("day");
    day_classes(&mut class, date, clock.today());
    html! {
        a class=(class) href={ "#" (day_id(date)) } aria-label=(day_label(date, records, clock)) {
            span class="day-label" {
                span class="dow" { (WEEKDAYS[date.weekday().num_days_from_monday() as usize]) }
                span class="num" { (date.day()) }
                @if date.day() == 1 { span class="mon" { (fr::month_short(date)) } }
            }
            span class="evs" {
                @for record in records { (cell_item(record, clock)) }
                span class="ev-more" hidden {}
            }
        }
    }
}

/// A day of the grid. It looks the same in every window, so that weeks can scroll from one to the next.
fn cell(date: NaiveDate, records: &[&ItemRecord], clock: &Clock) -> Html {
    let mut class = String::from("cell");
    day_classes(&mut class, date, clock.today());
    // A thin line where one month ends and the next starts.
    if (date - Days::new(7)).month() != date.month() {
        class.push_str(" month-top");
    }
    if date.weekday().num_days_from_monday() > 0 && (date - Days::new(1)).month() != date.month() {
        class.push_str(" month-left");
    }

    let body = html! {
        span class="num" {
            @if date.day() == 1 { "1" span class="mon" { " " (fr::month_short(date)) } } @else { (date.day()) }
        }
        span class="evs" {
            @for record in records.iter().take(*SHOWN_PER_DAY.end()) { (cell_item(record, clock)) }
            // One count for each number of items the day may show; the stylesheet picks the right one.
            @for shown in SHOWN_PER_DAY.filter(|shown| records.len() > *shown) {
                @let more = records.len() - shown;
                span class="ev-more" data-shown=(shown) { "+" (more) span class="more-word" { (if more > 1 { " autres" } else { " autre" }) } }
            }
        }
    };
    html! { a class=(class) href={ "#" (day_id(date)) } aria-label=(day_label(date, records, clock)) { (body) } }
}

fn cell_item(record: &ItemRecord, clock: &Clock) -> Html {
    let (kind, ..) = super::kind_info(record.kind);
    let important = record.item.is_important();
    let mut class = format!("ev kind-{kind}");
    if is_late(record, clock) {
        class.push_str(" late");
    }
    if important {
        class.push_str(" important");
    }
    if record.state == ItemState::Done {
        class.push_str(" done");
    }
    html! {
        span class=(class) title=(record.item.title()) {
            @if important || record.due_time.is_some() {
                b { @if important { (icon("zap")) } (record.due_time.as_deref().unwrap_or_default()) }
            }
            (record.item.title())
        }
    }
}

fn day_panel(by_day: &BTreeMap<NaiveDate, Vec<&ItemRecord>>, start: NaiveDate, end: NaiveDate, clock: &Clock) -> Html {
    let today = clock.today();
    // Every day can be picked. Until one is: today, or else the first day with something planned.
    let default = if (start..=end).contains(&today) {
        today
    } else {
        by_day.keys().next().copied().unwrap_or(start)
    };
    html! {
        @for date in start.iter_days().take_while(|date| *date <= end) {
            @let records = by_day.get(&date).map_or(&[][..], Vec::as_slice);
            @let sub = match (date - today).num_days() {
                0 => Some("aujourd'hui"),
                1 => Some("demain"),
                -1 => Some("hier"),
                n if n < 0 => Some("passé"),
                _ => None,
            };
            section class=(if date == default { "day-detail default" } else { "day-detail" }) id=(day_id(date)) {
                h2 {
                    (fr::capitalize(&fr::long_date(date, clock.today())))
                    @if let Some(sub) = sub { " " span class="sub" { (sub) } }
                }
                @if records.is_empty() {
                    p class="hint" { "Rien de prévu ce jour-là." }
                } @else {
                    ul class="tasks" {
                        @for record in records {
                            (task_line(record, &clock.details(record), panel_when(record, clock)))
                        }
                    }
                }
            }
        }
    }
}

fn panel_when(record: &ItemRecord, clock: &Clock) -> When {
    let mut when = When::time(record);
    if is_late(record, clock) {
        when.late = true;
        if record.due_date.is_some_and(|date| date < clock.today()) {
            "En retard".clone_into(&mut when.text);
        }
    } else if record.kind == ItemKind::Event && record.due_date.is_some_and(|date| date < clock.today()) {
        // Past events are over, nothing to do.
        when.sub = Some("passé".to_owned());
    }
    when
}
