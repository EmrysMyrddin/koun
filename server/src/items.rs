//! Items (todos, reminders, events, notes, tasks for the agents) and their history.
//! Every change goes through this module so it is recorded with who made it and why.

use chrono::{DateTime, NaiveDate, Utc};
use schemars::JsonSchema;
use serde::Serialize;
use sqlx::{SqliteConnection, SqliteExecutor, types::Json};
use uuid::fmt::Hyphenated;

use crate::classify::Item;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, JsonSchema, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum ItemKind {
    Todo,
    Reminder,
    Event,
    Note,
    Complex,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, JsonSchema, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum ItemState {
    Active,
    Done,
    Cancelled,
}

/// Who made a change. Derived from the credentials of the request, never declared by the caller.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, JsonSchema, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum Actor {
    Classifier,
    Reviewer,
    /// An agent executing a task (through Paperclip, for now).
    Agent,
    User,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, JsonSchema, sqlx::Type)]
#[serde(rename_all = "snake_case")]
#[sqlx(rename_all = "snake_case")]
pub enum ChangeAction {
    Created,
    Updated,
    Completed,
    Cancelled,
    Reopened,
}

/// An item and where it stands.
#[derive(Debug, Serialize, JsonSchema)]
pub struct ItemRecord {
    pub id: i64,
    #[schemars(with = "Option<uuid::Uuid>")]
    pub capture_id: Option<Hyphenated>,
    pub kind: ItemKind,
    #[schemars(with = "Item")]
    pub item: Json<Item>,
    /// What is uncertain, `null` when sure.
    pub doubt: Option<String>,
    pub state: ItemState,
    /// The user changed it: agents can no longer modify it.
    pub user_locked: bool,
    #[serde(skip)]
    pub vault_path: Option<String>,
    /// Reference of the task given to the task runner (e.g. a Paperclip issue), for agent tasks.
    pub task_ref: Option<String>,
    /// Local day the item is due: a todo's deadline, the day of a reminder or an event.
    pub due_date: Option<NaiveDate>,
    /// Local time the item is due, "13:30".
    pub due_time: Option<String>,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

/// An entry of an item's history.
#[derive(Debug, Serialize, JsonSchema)]
pub struct ItemChange {
    pub id: i64,
    pub item_id: i64,
    pub at: DateTime<Utc>,
    pub actor: Actor,
    pub action: ChangeAction,
    /// The item after the change, when it was created or updated.
    #[schemars(with = "Option<Item>")]
    pub item: Option<Json<Item>>,
    pub reason: Option<String>,
}

/// Who makes a change, and whether the user asked for it in a message: the reviewer acting on the
/// user's request may change what the user locked.
#[derive(Debug, Clone, Copy)]
pub struct Author {
    pub actor: Actor,
    pub asked_by_user: bool,
}

impl From<Actor> for Author {
    fn from(actor: Actor) -> Self {
        Self { actor, asked_by_user: false }
    }
}

impl Author {
    fn may_change(self, record: &ItemRecord) -> bool {
        !record.user_locked || self.actor == Actor::User || self.asked_by_user
    }
}

#[derive(Debug, thiserror::Error)]
pub enum ItemError {
    #[error("item not found")]
    NotFound,
    #[error("the user changed this item; agents can no longer modify it")]
    LockedByUser,
    #[error(transparent)]
    Db(#[from] sqlx::Error),
}

pub async fn find(executor: impl SqliteExecutor<'_>, id: i64) -> sqlx::Result<Option<ItemRecord>> {
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items WHERE id = ?"#,
        id
    )
    .fetch_optional(executor)
    .await
}

pub async fn list_for_capture(executor: impl SqliteExecutor<'_>, capture_id: Hyphenated) -> sqlx::Result<Vec<ItemRecord>> {
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items WHERE capture_id = ? ORDER BY id"#,
        capture_id
    )
    .fetch_all(executor)
    .await
}

pub async fn list_changes_for_capture(
    executor: impl SqliteExecutor<'_>,
    capture_id: Hyphenated,
) -> sqlx::Result<Vec<ItemChange>> {
    sqlx::query_as!(
        ItemChange,
        r#"SELECT ch.id AS "id!",
                  ch.item_id,
                  ch.at AS "at: DateTime<Utc>",
                  ch.actor AS "actor: Actor",
                  ch.action AS "action: ChangeAction",
                  ch.item AS "item: Json<Item>",
                  ch.reason
           FROM item_changes ch JOIN items i ON i.id = ch.item_id
           WHERE i.capture_id = ? ORDER BY ch.id"#,
        capture_id
    )
    .fetch_all(executor)
    .await
}

/// `due_date` and `due_time` as stored: "2027-01-01" and "13:30".
fn due_columns(item: &Item) -> (Option<String>, Option<String>) {
    let due = item.due();
    let date = due.map(|(date, _)| date.format("%Y-%m-%d").to_string());
    let time = due.and_then(|(_, time)| time).map(|time| time.format("%H:%M").to_string());
    (date, time)
}

async fn record(
    conn: &mut SqliteConnection,
    item_id: i64,
    actor: Actor,
    action: ChangeAction,
    item: Option<&Item>,
    reason: Option<&str>,
) -> sqlx::Result<()> {
    let now = Utc::now();
    let item = item.map(Json);
    sqlx::query!(
        "INSERT INTO item_changes (item_id, at, actor, action, item, reason) VALUES (?, ?, ?, ?, ?, ?)",
        item_id,
        now,
        actor,
        action,
        item,
        reason,
    )
    .execute(conn)
    .await?;
    Ok(())
}

pub async fn create(
    conn: &mut SqliteConnection,
    capture_id: Option<Hyphenated>,
    item: &Item,
    actor: Actor,
    reason: Option<&str>,
) -> sqlx::Result<i64> {
    let now = Utc::now();
    let kind = item.kind();
    let doubt = item.doubt();
    let json = Json(item);
    let user_locked = actor == Actor::User;
    let (due_date, due_time) = due_columns(item);
    let id = sqlx::query!(
        "INSERT INTO items (capture_id, kind, item, doubt, state, user_locked, due_date, due_time, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        capture_id,
        kind,
        json,
        doubt,
        ItemState::Active,
        user_locked,
        due_date,
        due_time,
        now,
        now,
    )
    .execute(&mut *conn)
    .await?
    .last_insert_rowid();
    record(conn, id, actor, ChangeAction::Created, Some(item), reason).await?;
    Ok(id)
}

/// Loads an item for a change by `author`, refusing agents once the user has touched it, unless the
/// user asked for the change.
async fn load_for_change(conn: &mut SqliteConnection, id: i64, author: Author) -> Result<ItemRecord, ItemError> {
    let record = find(&mut *conn, id).await?.ok_or(ItemError::NotFound)?;
    if !author.may_change(&record) {
        return Err(ItemError::LockedByUser);
    }
    Ok(record)
}

/// Replaces the content of an item. Its kind may change (a note that should have been a todo).
pub async fn update(
    conn: &mut SqliteConnection,
    id: i64,
    item: &Item,
    author: impl Into<Author>,
    reason: Option<&str>,
) -> Result<ItemRecord, ItemError> {
    let author = author.into();
    let actor = author.actor;
    load_for_change(conn, id, author).await?;
    let now = Utc::now();
    let kind = item.kind();
    let doubt = item.doubt();
    let json = Json(item);
    let user_locked = actor == Actor::User;
    let (due_date, due_time) = due_columns(item);
    sqlx::query!(
        "UPDATE items SET kind = ?, item = ?, doubt = ?, due_date = ?, due_time = ?, updated_at = ?,
                          user_locked = user_locked OR ?
         WHERE id = ?",
        kind,
        json,
        doubt,
        due_date,
        due_time,
        now,
        user_locked,
        id,
    )
    .execute(&mut *conn)
    .await?;
    record(conn, id, actor, ChangeAction::Updated, Some(item), reason).await?;
    find(&mut *conn, id).await?.ok_or(ItemError::NotFound)
}

pub async fn set_state(
    conn: &mut SqliteConnection,
    id: i64,
    state: ItemState,
    author: impl Into<Author>,
    reason: Option<&str>,
) -> Result<ItemRecord, ItemError> {
    let author = author.into();
    let actor = author.actor;
    let current = find(&mut *conn, id).await?.ok_or(ItemError::NotFound)?;
    // The agent reports on its task even once the user touched it, e.g. reopened it to have it done again.
    let reporting = actor == Actor::Agent && current.kind == ItemKind::Complex && current.state == ItemState::Active;
    if !author.may_change(&current) && !reporting {
        return Err(ItemError::LockedByUser);
    }
    if current.state == state {
        return Ok(current);
    }
    let action = match state {
        ItemState::Active => ChangeAction::Reopened,
        ItemState::Done => ChangeAction::Completed,
        ItemState::Cancelled => ChangeAction::Cancelled,
    };
    let now = Utc::now();
    let user_locked = actor == Actor::User;
    sqlx::query!(
        "UPDATE items SET state = ?, updated_at = ?, user_locked = user_locked OR ? WHERE id = ?",
        state,
        now,
        user_locked,
        id,
    )
    .execute(&mut *conn)
    .await?;
    record(conn, id, actor, action, None, reason).await?;
    find(&mut *conn, id).await?.ok_or(ItemError::NotFound)
}

pub async fn set_vault_path(executor: impl SqliteExecutor<'_>, id: i64, path: Option<&str>) -> sqlx::Result<()> {
    sqlx::query!("UPDATE items SET vault_path = ? WHERE id = ?", path, id)
        .execute(executor)
        .await?;
    Ok(())
}

/// Active agent tasks not yet handed to the task runner, oldest first.
pub async fn list_undispatched_tasks(executor: impl SqliteExecutor<'_>) -> sqlx::Result<Vec<ItemRecord>> {
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items WHERE kind = ? AND state = ? AND task_ref IS NULL ORDER BY id"#,
        ItemKind::Complex,
        ItemState::Active,
    )
    .fetch_all(executor)
    .await
}

pub async fn set_task_ref(executor: impl SqliteExecutor<'_>, id: i64, task_ref: &str) -> sqlx::Result<()> {
    sqlx::query!("UPDATE items SET task_ref = ? WHERE id = ?", task_ref, id)
        .execute(executor)
        .await?;
    Ok(())
}

/// An agent task closed by someone other than the agent: its task in the runner is to be cancelled.
pub async fn request_task_cancel(executor: impl SqliteExecutor<'_>, id: i64) -> sqlx::Result<()> {
    sqlx::query!("UPDATE items SET task_cancel_pending = TRUE WHERE id = ? AND task_ref IS NOT NULL", id)
        .execute(executor)
        .await?;
    Ok(())
}

/// An agent task reopened. Not cancelled in the runner yet: the agent carries on. Already cancelled
/// there, or done by the agent: it is handed out again.
pub async fn task_reopened(executor: impl SqliteExecutor<'_>, id: i64) -> sqlx::Result<()> {
    sqlx::query!(
        "UPDATE items SET task_ref = CASE WHEN task_cancel_pending THEN task_ref END, task_cancel_pending = FALSE
         WHERE id = ?",
        id
    )
    .execute(executor)
    .await?;
    Ok(())
}

/// Cancelled in the runner. If it was reopened meanwhile, it is handed out again.
pub async fn task_cancelled(executor: impl SqliteExecutor<'_>, id: i64) -> sqlx::Result<()> {
    sqlx::query!(
        "UPDATE items SET task_cancel_pending = FALSE, task_ref = CASE WHEN state = ? THEN NULL ELSE task_ref END
         WHERE id = ?",
        ItemState::Active,
        id,
    )
    .execute(executor)
    .await?;
    Ok(())
}

pub async fn list_tasks_to_cancel(executor: impl SqliteExecutor<'_>) -> sqlx::Result<Vec<ItemRecord>> {
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items WHERE task_cancel_pending AND task_ref IS NOT NULL ORDER BY id"#,
    )
    .fetch_all(executor)
    .await
}

/// The items of several captures, by id.
pub async fn list_for_captures(executor: impl SqliteExecutor<'_>, capture_ids: &[Hyphenated]) -> sqlx::Result<Vec<ItemRecord>> {
    let ids = crate::db::json_ids(capture_ids);
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items WHERE capture_id IN (SELECT value FROM json_each(?)) ORDER BY id"#,
        ids
    )
    .fetch_all(executor)
    .await
}

/// What is still to do: active todos, reminders and agent tasks, and active events from `today` on
/// (past events are over, not late). By date, undated last.
pub async fn list_open(executor: impl SqliteExecutor<'_>, today: NaiveDate) -> sqlx::Result<Vec<ItemRecord>> {
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items
           WHERE state = 'active' AND kind != 'note' AND (kind != 'event' OR due_date >= ?)
           ORDER BY due_date IS NULL, due_date, due_time, id"#,
        today,
    )
    .fetch_all(executor)
    .await
}

/// Items with a date between `from` and `to` included, active or done, by date then time (no time first).
pub async fn list_due_between(
    executor: impl SqliteExecutor<'_>,
    from: NaiveDate,
    to: NaiveDate,
) -> sqlx::Result<Vec<ItemRecord>> {
    sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items
           WHERE state != 'cancelled' AND due_date BETWEEN ? AND ?
           ORDER BY due_date, due_time, id"#,
        from,
        to,
    )
    .fetch_all(executor)
    .await
}

/// An item done, with who completed it, and when.
#[derive(Debug, Serialize, JsonSchema)]
#[schemars(rename = "DoneItem")]
pub struct Completion {
    #[serde(flatten)]
    pub record: ItemRecord,
    pub completed_by: Actor,
    pub completed_at: DateTime<Utc>,
}

/// Items done since `since`, most recent first.
pub async fn list_completed_since(executor: &mut SqliteConnection, since: DateTime<Utc>) -> sqlx::Result<Vec<Completion>> {
    let records = sqlx::query_as!(
        ItemRecord,
        r#"SELECT id AS "id!",
                  capture_id AS "capture_id: Hyphenated",
                  kind AS "kind: ItemKind",
                  item AS "item: Json<Item>",
                  doubt,
                  state AS "state: ItemState",
                  user_locked AS "user_locked: bool",
                  vault_path, task_ref,
                  due_date AS "due_date: NaiveDate", due_time,
                  created_at AS "created_at: DateTime<Utc>",
                  updated_at AS "updated_at: DateTime<Utc>"
           FROM items
           WHERE state = 'done' AND datetime(updated_at) >= datetime(?)
           ORDER BY datetime(updated_at) DESC, id DESC"#,
        since,
    )
    .fetch_all(&mut *executor)
    .await?;
    let mut completions = Vec::with_capacity(records.len());
    for record in records {
        let last = sqlx::query!(
            r#"SELECT actor AS "actor: Actor", at AS "at: DateTime<Utc>"
               FROM item_changes WHERE item_id = ? AND action = 'completed' ORDER BY id DESC LIMIT 1"#,
            record.id
        )
        .fetch_optional(&mut *executor)
        .await?;
        let (completed_by, completed_at) = last.map_or((Actor::User, record.updated_at), |last| (last.actor, last.at));
        completions.push(Completion { record, completed_by, completed_at });
    }
    Ok(completions)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{classify::Complex, db};

    async fn ref_and_pending(conn: &mut SqliteConnection, id: i64) -> (Option<String>, bool) {
        let row = sqlx::query!(r#"SELECT task_ref, task_cancel_pending AS "pending: bool" FROM items WHERE id = ?"#, id)
            .fetch_one(&mut *conn)
            .await
            .unwrap();
        (row.task_ref, row.pending)
    }

    #[tokio::test]
    async fn a_task_closed_in_koun_is_cancelled_in_the_runner() {
        let pool = db::test_pool().await;
        let mut conn = pool.acquire().await.unwrap();
        let task = Item::Complex(Complex {
            excerpt: "x".into(),
            title: "Trouver un cadeau".into(),
            instructions: "…".into(),
            doubt: None,
        });
        let id = create(&mut conn, None, &task, Actor::Reviewer, None).await.unwrap();
        set_task_ref(&mut *conn, id, "KOU-7").await.unwrap();

        // Closed by the user: to cancel. Reopened before it is: nothing to do, the agent carries on.
        set_state(&mut conn, id, ItemState::Cancelled, Actor::User, None).await.unwrap();
        request_task_cancel(&mut *conn, id).await.unwrap();
        assert_eq!(list_tasks_to_cancel(&mut *conn).await.unwrap().len(), 1);
        set_state(&mut conn, id, ItemState::Active, Actor::User, None).await.unwrap();
        task_reopened(&mut *conn, id).await.unwrap();
        assert_eq!(ref_and_pending(&mut conn, id).await, (Some("KOU-7".into()), false));
        assert!(list_undispatched_tasks(&mut *conn).await.unwrap().is_empty());

        // The agent may still report on it, though the user touched it.
        set_state(&mut conn, id, ItemState::Done, Actor::Agent, None).await.unwrap();

        // Reopened once the runner's task is closed: handed out again.
        set_state(&mut conn, id, ItemState::Active, Actor::User, None).await.unwrap();
        task_reopened(&mut *conn, id).await.unwrap();
        assert_eq!(ref_and_pending(&mut conn, id).await, (None, false));
        assert_eq!(list_undispatched_tasks(&mut *conn).await.unwrap().len(), 1);

        // Cancelled in the runner after a reopening: handed out again too.
        set_task_ref(&mut *conn, id, "KOU-8").await.unwrap();
        set_state(&mut conn, id, ItemState::Cancelled, Actor::User, None).await.unwrap();
        request_task_cancel(&mut *conn, id).await.unwrap();
        set_state(&mut conn, id, ItemState::Active, Actor::User, None).await.unwrap();
        task_cancelled(&mut *conn, id).await.unwrap();
        assert_eq!(ref_and_pending(&mut conn, id).await, (None, false));

        // Closed and cancelled in the runner: done with it.
        set_task_ref(&mut *conn, id, "KOU-9").await.unwrap();
        set_state(&mut conn, id, ItemState::Cancelled, Actor::User, None).await.unwrap();
        request_task_cancel(&mut *conn, id).await.unwrap();
        task_cancelled(&mut *conn, id).await.unwrap();
        assert_eq!(ref_and_pending(&mut conn, id).await, (Some("KOU-9".into()), false));
        assert!(list_tasks_to_cancel(&mut *conn).await.unwrap().is_empty());

        // The agent cannot touch a closed task the user closed.
        let refused = set_state(&mut conn, id, ItemState::Done, Actor::Agent, None).await;
        assert!(matches!(refused, Err(ItemError::LockedByUser)));
    }
}
