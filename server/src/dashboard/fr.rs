//! Dates and times as the dashboard writes them, in French.

use chrono::{DateTime, Datelike, NaiveDate};
use chrono_tz::Tz;

use crate::classify::weekday_fr;

const MONTHS: [&str; 12] = [
    "janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre",
];
const MONTHS_SHORT: [&str; 12] =
    ["janv.", "févr.", "mars", "avr.", "mai", "juin", "juil.", "août", "sept.", "oct.", "nov.", "déc."];

pub fn capitalize(text: &str) -> String {
    let mut chars = text.chars();
    chars.next().map(|first| first.to_uppercase().chain(chars).collect()).unwrap_or_default()
}

/// "1er", "2"…
fn day(date: NaiveDate) -> String {
    if date.day() == 1 { "1er".to_owned() } else { date.day().to_string() }
}

/// Within six months of today, the year goes without saying, even across New Year.
fn with_year(text: String, date: NaiveDate, today: NaiveDate) -> String {
    if (date - today).num_days().abs() <= 183 { text } else { format!("{text} {}", date.year()) }
}

pub fn month_short(date: NaiveDate) -> &'static str {
    MONTHS_SHORT[date.month0() as usize]
}

/// "mardi 29 décembre", with the year when it is far from `today`.
pub fn long_date(date: NaiveDate, today: NaiveDate) -> String {
    let text = format!("{} {} {}", weekday_fr(date.weekday()), day(date), MONTHS[date.month0() as usize]);
    with_year(text, date, today)
}

/// "29 déc."
pub fn short_date(date: NaiveDate, today: NaiveDate) -> String {
    with_year(format!("{} {}", date.day(), month_short(date)), date, today)
}

/// "Mer."
fn short_weekday(date: NaiveDate) -> String {
    format!("{}.", capitalize(&weekday_fr(date.weekday())[..3]))
}

/// "Mer. 30 déc."
pub fn weekday_date(date: NaiveDate, today: NaiveDate) -> String {
    format!("{} {}", short_weekday(date), short_date(date, today))
}

/// "mercredi 30".
pub fn weekday_number(date: NaiveDate) -> String {
    format!("{} {}", weekday_fr(date.weekday()), day(date))
}

/// "Lun. 28", for a day close to today.
pub fn weekday_day(date: NaiveDate) -> String {
    format!("{} {}", short_weekday(date), date.day())
}

/// "aujourd'hui", "hier", "demain", or "mardi 29 décembre".
pub fn relative_day(date: NaiveDate, today: NaiveDate) -> String {
    match (date - today).num_days() {
        0 => "aujourd'hui".to_owned(),
        -1 => "hier".to_owned(),
        1 => "demain".to_owned(),
        _ => long_date(date, today),
    }
}

fn plural(count: i64, word: &str) -> String {
    if count > 1 { format!("{count} {word}s") } else { format!("{count} {word}") }
}

/// For a day in the past: "hier", "il y a 3 jours", "il y a 2 semaines".
pub fn days_ago(days: i64) -> String {
    match days {
        ..=0 => "aujourd'hui".to_owned(),
        1 => "hier".to_owned(),
        2..=13 => format!("il y a {days} jours"),
        _ => format!("il y a {}", plural(days / 7, "semaine")),
    }
}

/// For a day ahead: "demain", "dans 5 jours", "dans 3 semaines", "dans 2 mois".
pub fn days_away(days: i64) -> String {
    match days {
        ..=0 => "aujourd'hui".to_owned(),
        1 => "demain".to_owned(),
        2..=13 => format!("dans {days} jours"),
        14..=59 => format!("dans {} semaines", days / 7),
        _ => format!("dans {} mois", days / 30),
    }
}

/// "il y a 5 min", "il y a 2 h".
pub fn minutes_ago(minutes: i64) -> String {
    match minutes {
        ..=0 => "à l'instant".to_owned(),
        1..=59 => format!("il y a {minutes} min"),
        _ => format!("il y a {} h", minutes / 60),
    }
}

/// "30 min", "1 h", "1 h 30".
pub fn duration(minutes: u32) -> String {
    match (minutes / 60, minutes % 60) {
        (0, m) => format!("{m} min"),
        (h, 0) => format!("{h} h"),
        (h, m) => format!("{h} h {m:02}"),
    }
}

/// "09:53" today, "hier, 09:53", otherwise "29 déc., 09:53".
pub fn moment(at: DateTime<Tz>, today: NaiveDate) -> String {
    let time = at.format("%H:%M");
    match (today - at.date_naive()).num_days() {
        0 => time.to_string(),
        1 => format!("hier, {time}"),
        _ => format!("{}, {time}", short_date(at.date_naive(), today)),
    }
}

/// The voice message an item comes from: "message de 09:52", "message d'hier, 18:02", "message du 26 déc.".
pub fn source(recorded: DateTime<Tz>, today: NaiveDate) -> String {
    match (today - recorded.date_naive()).num_days() {
        0 => format!("message de {}", recorded.format("%H:%M")),
        1 => format!("message d'hier, {}", recorded.format("%H:%M")),
        _ => format!("message du {}", short_date(recorded.date_naive(), today)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn writes_dates_in_french() {
        let today = NaiveDate::from_ymd_opt(2026, 12, 29).unwrap();
        let new_year = NaiveDate::from_ymd_opt(2027, 1, 1).unwrap();
        assert_eq!(long_date(new_year, today), "vendredi 1er janvier");
        assert_eq!(long_date(NaiveDate::from_ymd_opt(2027, 12, 3).unwrap(), today), "vendredi 3 décembre 2027");
        assert_eq!(weekday_date(NaiveDate::from_ymd_opt(2026, 12, 30).unwrap(), today), "Mer. 30 déc.");
        assert_eq!(days_away(21), "dans 3 semaines");
        assert_eq!(days_ago(1), "hier");
        assert_eq!(duration(90), "1 h 30");
        assert_eq!(duration(60), "1 h");
    }
}
