# How koun works

koun turns voice messages into things to do, to remember and to be reminded of, for a person with ADHD.
The design follows from one constraint: **capturing must cost nothing, and nothing may get lost.** The
person speaks; filing, checking and following up are the system's job.

## Overview

```
                 ┌──────────────────────────── koun server ────────────────────────────┐
 phone ──audio──▶│ upload ─▶ worker ──────────────────▶ review (every 30 min) ─▶ tasks │──▶ Paperclip agent
                 │           1. Whisper: transcript      3. big model: fixes,          │        │
                 │           2. small model: simple         questions, agent tasks     │        │
                 │              items (~5 s)                 (~1 min per batch)        │        │
                 │                                                                      │        │
                 │  SQLite: captures, items, history ◀──── API (agent key) ◀───────────│────────┘
                 │  Obsidian vault: notes                                               │
                 └──────────────────────────────────────────────────────────────────────┘
```

Models are served by [llama-swap](https://github.com/mostlygeek/llama-swap), which starts llama.cpp and
whisper.cpp servers on demand and exposes them behind one OpenAI-compatible endpoint (see
[configuration](configuration.md#models)). Nothing leaves the machine.

The server is one Rust binary (`server/`): an HTTP API and a web dashboard (axum), a SQLite database
(sqlx, queries checked at compile time), and three background loops: the **worker** (first pass), the
**review** (second pass) and the **task dispatcher**.

## Captures

A capture is one voice message. The client chooses its id (a UUID) and sends the time it was recorded,
with its UTC offset: "demain" must mean the day after the person *spoke*, not after the upload got
through. Uploading the same id twice is a no-op, so clients retry freely (see [API](api.md)).

The audio is stored under `data/audio/`, the capture in the database. A capture goes through these
statuses:

| Status | Meaning |
|---|---|
| `received` | Waiting for the worker |
| `transcribing`, `classifying` | First pass in progress |
| `done` | Processed, nothing needs the user |
| `needs_review` | Something needs the user: an open question, an active item with a doubt, or no item found yet |
| `failed` | Processing failed; `error` says why. "Relancer" (retry) starts over |

`done` and `needs_review` are recomputed after every change to the capture or its items, so a capture
goes back to `needs_review` when the reviewer asks a question, and to `done` when it is settled.

Each capture keeps a history of **events** (received, transcribed, classified, reviewed, task handed
over, errors), shown in the dashboard. The model outputs and reasoning are attached to the events and
reviews, to understand a decision after the fact.

Captures interrupted by a crash or a restart go back to the queue at startup.

## First pass: simple items, fast

The worker takes captures one at a time, oldest first, and:

1. sends the audio to Whisper (`/v1/audio/transcriptions`, language from `KOUN_LANGUAGE`);
2. asks the small model (`KOUN_CLASSIFY_MODEL`) for a list of items, with a **JSON schema** that forces
   the shape of the answer.

The first pass only creates **simple items**: todos, reminders, events and notes. Anything else (writing
an email, updating a list, research…) is left for the second pass, which rereads every message.

One message often contains several instructions, so the answer is always a list. The schema is generated
from the Rust types (`server/src/classify.rs`), so the model's output and the code cannot drift apart:
an answer that does not match fails to parse, and the capture fails visibly instead of being half
understood.

**Dates.** Small models compute dates badly. The prompt carries a ready-made calendar of the next six
weeks, and dates are written with their weekday ("vendredi 2027-01-01"). The code then checks what the
model cannot be trusted with:

- the weekday must match the date (otherwise the model picked the wrong line);
- a weekday said alone ("vendredi") must be the next such day;
- the date must not be in the past;
- a reminder at midnight usually means no time was said.

A failed check does not reject the item: it adds a **doubt**, which puts the capture in `needs_review`
and is shown to the user and to the reviewer.

## Items, history and locks

Items are `todo`, `reminder`, `event`, `note` and `complex` (a task for an agent). Each item has a
state (`active`, `done`, `cancelled`) and a **history**: every change records who made it, what the
item became, and why.

| Actor | Who | Authenticated by |
|---|---|---|
| `classifier` | the first pass | internal |
| `reviewer` | the second pass | internal |
| `agent` | an agent executing a task | `KOUN_AGENT_API_KEY` |
| `user` | the person (app, dashboard) | `KOUN_API_KEY` |

The actor always comes from the credentials or from the code path, never from the request, so an agent
cannot pass itself off as the user.

**The user wins.** Once the user changes an item, it is locked: the reviewer and agents can no longer
modify it (the API answers `409`). Locked items are tagged "Vous" in the dashboard. The one exception is
the reviewer acting on a message of the user that asks for the change.

**Notes** are also written to the Obsidian vault when `KOUN_VAULT_DIR` is set, as
`Koun/Inbox/<date> <title> (<id>).md` with a small front matter (`koun_item`, `recorded`, `tags`). The
file follows the item: rewritten when it changes, deleted when the note is cancelled. A memory agent is
expected to move this content into the right pages later; koun only manages its inbox.

## Second pass: review by a stronger model

Every `KOUN_REVIEW_INTERVAL_MINUTES` (30 by default), or on demand ("Relire maintenant" in the dashboard,
`POST /api/reviews/run`), the processed captures not yet reviewed are grouped into a **batch**. A batch
gives the reviewer context: when a later message corrects an earlier one, it sees both.

The reviewer (`KOUN_REVIEW_MODEL`) receives each transcript with its items, their history and the
conversation with the user, again under a JSON schema, with a list of changes per capture:

- **replace** a wrong item with the corrected one (its type may change);
- **cancel** an item that should not exist;
- **add** a missing item, including **agent tasks** (`complex` items) with complete, self-contained
  instructions, since the agent never hears the audio;
- ask the user a **question** when only they can decide, in particular when a message can be read two
  ways;
- **reply** to the user's new messages;
- and a **summary** for the user.

koun applies the changes itself, as the `reviewer`, with the same checks as any other change: the item
must belong to the capture, locked items are refused, dates are checked again, and a replacement
identical to the current item is ignored. A refused change is recorded on the capture and does not stop
the others. The reviewer never touches the data directly, which is what makes it replaceable
(`server/src/reviewer.rs`): any system that produces this answer can review.

The user can write to the reviewer about any processed capture (`POST /api/captures/{id}/messages`): to
answer its question in a few words, or later to correct or refine what koun decided. The capture is
reviewed again right away, in a batch of its own, without waiting for the next pass: the user is waiting
for the reply. A message written while the capture is still processed, or while a review reads it, waits
for that to finish, then goes to the next review with every other unread message. A message on a failed capture takes the
place of the audio: the user writes what they had said, and the reviewer makes the items from it. The reviewer sees which messages are new, applies them, even to items the user locked
since the user asked, and replies in the conversation. Older messages stay in the history it reads.

If the review fails (model unreachable, answer that does not match the schema), the batch is marked
failed and its captures go back to the pool for the next round. A batch interrupted by a restart is
released the same way.

## Agent tasks

The task dispatcher hands every new active `complex` item to the task runner (`KOUN_TASK_RUNNER`), every
minute and right after each review. With Paperclip, each task becomes a Paperclip issue assigned to one
agent, which wakes it up. The issue's description is self-contained: the instructions, the transcript it
comes from, and how to report back.

The agent reports back through koun's API with its own key: mark the item done or cancelled with a reason
the user will read, ask the user a question, or add items (a reminder, a note with the draft it wrote…).
Its changes appear as `agent` in the history. Its instructions are in `agent/AGENTS.md`.

The user cannot mark an agent task done (the agent does), only cancel it. A task closed by anyone but the
agent (the user, the reviewer) is cancelled in the runner by the same loop, which stops the agent: with
Paperclip, the issue goes to `cancelled`, and Paperclip stops the agent's run. Until the runner confirms,
the item keeps `task_cancel_pending` and the loop tries again every minute; an issue already closed or gone
is left as it is. A task reopened before that is left to the agent; reopened after, it is handed out again
as a new task.

Like the reviewer, the task runner is an enum (`server/src/tasks.rs`) with one variant per system;
adding another means adding a variant, and the compiler lists what to handle.

## Dashboard

A web UI at the server's root, in French, for the phone and the desktop (`server/src/dashboard/`). Log in
once with `KOUN_API_KEY` (kept in a cookie). Four pages:

- **Maintenant** (`/`): the reviewer's questions, to answer on the spot; what is late and what has no
  date (both foldable); today, with a line at the present time; the next 7 days and the important things
  further away; the agents' tasks; what was done today. The same grouping as `GET /api/now`.
- **Agenda** (`/agenda`): six weeks from the current one, with week numbers (`?vue=grille`), or one week
  with a row per day (`?vue=semaine`; the last view used is kept in a cookie). A day's items are beside
  the weeks, or in a drawer on a phone, where a swipe moves the weeks. `?depuis=<day>` moves it.
- **Captures** (`/captures`): failures and questions first, then every message as a timeline.
- **A capture** (`/captures/{id}`): the audio, the transcript, the question and the answers, the items
  with their history, and behind the scenes the first pass, the review and the events.

Items can be marked done, cancelled or reopened; a capture can be processed again from scratch.

Pages are rendered on the server with Maud. The stylesheet, icons, htmx and `koun.js` are in
`server/assets/` and built into the binary (`/assets/…`, cached by version). htmx sends the forms
without leaving the page; `koun.js` then fetches the page again and swaps its `<main>`. It does the same
on every event of `/api/events`, except while an answer is being typed or a message is playing. Without
JavaScript, the forms still work (they redirect back). `server/mockups/` holds the HTML mockups the pages
were drawn from.

## Live updates

Every change (capture, item, review batch) is announced on an in-process broadcast channel and streamed
to clients as server-sent events (`GET /api/events`, `server/src/events.rs`). Events only say what
changed; clients reload it through the API. The streams end when the server stops, so they do not hold
up a graceful shutdown.

## API description

`server/src/openapi.rs` declares the `/api` routes together with their description, and generates an
OpenAPI document from it and from the Rust types (aide, schemars). The committed copy,
`server/openapi.json`, is what the apps generate their clients from; a test fails when it is out of date
(see [API](api.md)).

## Data

Everything lives under `KOUN_DATA_DIR` (`data/` by default): `koun.db` (SQLite, WAL mode) and `audio/`.
Migrations run at startup (`server/migrations/`).

| Table | Content |
|---|---|
| `captures` | One row per voice message: times, audio file, status, transcript, error, review batch, open question |
| `capture_events` | History of each capture, with optional JSON data |
| `items` | Items, current version: kind, content (JSON), doubt, state, user lock, vault file, task reference, due day and time (copied from the content, to list by date) |
| `item_changes` | History of each item: actor, action, item after the change, reason |
| `reviews` | Review batches: status, summary, the model's reasoning and raw answer, error |
| `capture_answers` | The user's answers to the reviewer's questions, with the question |
