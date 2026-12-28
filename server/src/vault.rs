//! Writes notes into the Obsidian vault, in `Koun/Inbox/`. Memory agents are expected to move their
//! content into the right pages later; koun only adds and removes its own inbox files.

use std::path::{Path, PathBuf};

use anyhow::Context;
use chrono::{DateTime, FixedOffset};

use crate::{
    AppState,
    classify::{Item, Note},
    items::{self, ItemState},
};

const INBOX: &str = "Koun/Inbox";

/// Brings the vault in line with the item: an active note has its file, anything else has none.
/// Does nothing when no vault is configured or the item is not a note.
pub async fn sync_item(state: &AppState, item_id: i64) -> anyhow::Result<()> {
    let Some(vault) = &state.config.vault_dir else { return Ok(()) };
    let Some(record) = items::find(&state.pool, item_id).await? else { return Ok(()) };
    let current = record.vault_path.as_deref().map(|relative| vault.join(relative));

    let wanted = match (&record.item.0, record.state) {
        (Item::Note(note), ItemState::Active) => Some(note),
        _ => None,
    };
    let Some(note) = wanted else {
        if let Some(path) = current {
            remove_if_present(&path).await?;
            items::set_vault_path(&state.pool, item_id, None).await?;
        }
        return Ok(());
    };

    let recorded_at = match record.capture_id {
        Some(capture_id) => crate::db::find_capture(&state.pool, capture_id).await?.map(|c| c.recorded_at),
        None => None,
    };
    let relative = match &record.vault_path {
        Some(relative) => PathBuf::from(relative),
        None => Path::new(INBOX).join(file_name(note, item_id, recorded_at)),
    };
    let path = vault.join(&relative);
    if let Some(parent) = path.parent() {
        tokio::fs::create_dir_all(parent).await?;
    }
    tokio::fs::write(&path, render(note, item_id, recorded_at))
        .await
        .with_context(|| format!("writing {}", path.display()))?;
    if record.vault_path.is_none() {
        items::set_vault_path(&state.pool, item_id, Some(&relative.to_string_lossy())).await?;
    }
    Ok(())
}

pub async fn remove_if_present(path: &Path) -> anyhow::Result<()> {
    match tokio::fs::remove_file(path).await {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            Err(error).with_context(|| format!("removing {}", path.display()))
        }
        _ => Ok(()),
    }
}

fn file_name(note: &Note, item_id: i64, recorded_at: Option<DateTime<FixedOffset>>) -> String {
    let title: String = note
        .title
        .chars()
        .map(|c| if matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' | '#' | '^' | '[' | ']') { ' ' } else { c })
        .collect();
    let title = title.split_whitespace().collect::<Vec<_>>().join(" ");
    let date = recorded_at.map(|at| at.format("%Y-%m-%d ").to_string()).unwrap_or_default();
    // The id keeps names unique when two notes share a title.
    format!("{date}{title} ({item_id}).md")
}

fn render(note: &Note, item_id: i64, recorded_at: Option<DateTime<FixedOffset>>) -> String {
    let mut out = String::from("---\n");
    out.push_str(&format!("koun_item: {item_id}\n"));
    if let Some(at) = recorded_at {
        out.push_str(&format!("recorded: {}\n", at.to_rfc3339()));
    }
    if !note.tags.is_empty() {
        out.push_str("tags:\n");
        for tag in &note.tags {
            out.push_str(&format!("  - {}\n", tag.replace(' ', "-")));
        }
    }
    out.push_str("---\n\n");
    out.push_str(&format!("# {}\n\n{}\n\n> « {} »\n", note.title, note.content, note.excerpt));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn file_names_are_safe_and_unique() {
        let note = Note {
            excerpt: "x".into(),
            title: "Idée: cadeau / Maël?".into(),
            content: "x".into(),
            tags: vec![],
            doubt: None,
        };
        let at = DateTime::parse_from_rfc3339("2026-12-28T19:00:00+01:00").unwrap();
        assert_eq!(file_name(&note, 7, Some(at)), "2026-12-28 Idée cadeau Maël (7).md");
    }
}
