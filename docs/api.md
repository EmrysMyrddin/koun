# API

The API used by the app, the agents and scripts. Every route is under `/api` and needs
`Authorization: Bearer <key>`. Responses are JSON, except errors, whose body is a plain-text message meant
to be shown as is.

**The routes, their parameters and every type are in the OpenAPI document**,
[`server/openapi.json`](../server/openapi.json), which the server also serves at `GET /api/openapi.json`.
It is generated from the Rust types and routes (`server/src/openapi.rs`), and the apps generate their
clients from it. This page covers what it cannot say.

After a change to the API, a test fails until the committed copy is regenerated, from `server/`:

```sh
UPDATE_OPENAPI=1 SQLX_OFFLINE=true cargo test openapi
```

## Keys and actors

| Key | Actor | Access |
|---|---|---|
| `KOUN_API_KEY` | `user` | API and dashboard |
| `KOUN_AGENT_API_KEY` | `agent` | API only (the dashboard answers `403`) |

Every change is recorded with the actor of the key used (see [architecture](architecture.md#items-history-and-locks)).
Once the user changed an item, changes by agents are refused with `409`, except an agent closing its
own task while it is active (the user may have reopened it to have it done again).

| Status | Meaning |
|---|---|
| 400 | Invalid request (message says why: missing field, bad date…) |
| 401 | Missing or wrong key (no message) |
| 403 | The agent key on a dashboard page, or on a request only the user may make |
| 404 | Unknown capture or item |
| 409 | Conflict: an item the user changed, touched by an agent; deleting a capture that has not failed; a message without a reviewer |
| 413 | Upload over 50 MB |
| 422 | JSON body that does not match the expected shape (message says where) |

## Upload: `POST /api/captures`

The client chooses the capture's `id`, and the server is **idempotent** on it: sending the same capture
again answers `200` with the existing one instead of `201`, so retry freely. `recorded_at` carries the
offset of the device: `2026-12-28T23:30:00+01:00`. The format of `audio` comes from its `Content-Type`
(`audio/mp4`, `audio/wav`, `audio/mpeg`, `audio/ogg`, `audio/webm`), or else from its file name.

```sh
curl -H "Authorization: Bearer $KEY" \
  -F id=$(uuidgen | tr A-Z a-z) -F recorded_at=2026-12-28T23:30:00+01:00 \
  -F audio=@message.m4a "$URL/api/captures"
```

## Labels

What the clients show for the values of the API:

| Capture `status` | Show as |
|---|---|
| `received` | Reçu |
| `transcribing` | Transcription… |
| `classifying` | Analyse… |
| `done` | ✅ Traité |
| `needs_review` | ⚠️ À vérifier |
| `failed` | ❌ Échec, with `error`; `retry` restarts it |

| Item `type` | Label |
|---|---|
| `todo` | ☑️ À faire |
| `reminder` | 🔔 Rappel; `insistence`: `low` is discreet (no notification), `normal` is repeated until handled, `important` |
| `event` | 📅 Événement |
| `note` | 🧠 Mémoire |
| `complex` | 🤖 Tâche pour les agents |

- Actors: `classifier` "Tri rapide", `reviewer` "Relecteur", `agent` "Agent", `user` "Vous".
- An item with `user_locked` gets a 🔒; an active item with a `doubt` shows it with ⚠️.
- Events of kind `error` are in red. Their `data` is for debugging and can be ignored.

## Dates

Timestamps are RFC 3339, the UTC ones with nanoseconds: `2026-12-28T22:28:09.377997246Z`. Inside an `Item`,
dates are **local time of the user, without offset**, written with their French weekday:

- `Day`: `"vendredi 2027-01-01"`
- `DayTime`: `"vendredi 2027-01-01 13:30"`

Parse them by dropping the first word; the weekday is redundant (it exists to catch model mistakes). To
know when an item is due, use the `due_date` and `due_time` of its `ItemRecord` rather than parsing the
item. They are `null` for notes, agent tasks and todos without a deadline.

## Writing to the reviewer: `POST /api/captures/{id}/messages`

The user's key only (`403` with the agent key). The message answers the open question, corrects what koun
made of the capture, or asks for more. It closes the open question, if any, and the reviewer reads the
capture on its own, with its whole history: items, their changes and the conversation. That is right
away, or, for a message written while the capture is processed or reviewed, right after. Messages are
never refused for that: every unread one goes to the next review. The reviewer applies what they ask,
even on items the user locked, and adds its reply to `messages`; a `capture` event announces it. `400` if
the text is empty, `409` if no reviewer is configured. On a failed capture, the message says what the audio
did not: the capture leaves `failed` for `needs_review`, and the reviewer makes the items from the message.

## What is left to do: `GET /api/now`

Days follow the server's time zone (`KOUN_TIMEZONE`). Each list holds `ItemRecord`s, by date then time
(items without a time first), except where noted.

| Field | Content |
|---|---|
| `questions` | open questions of the reviewer, oldest first |
| `overdue` | todos and reminders due before today, still active. Past events are over, not late: they are left out |
| `today` | due today, past times included |
| `upcoming` | from tomorrow to `upcoming_until` (7 days) |
| `important_later` | important reminders after `upcoming_until`, however far |
| `later_count` | how many other items come after `upcoming_until` (`GET /api/items` lists them) |
| `undated` | todos without a deadline, oldest first |
| `agents` | active tasks for agents, oldest first |
| `done_today` | done since midnight, most recent first, with who completed them |

## Agenda: `GET /api/items?from=…&to=…`

Items dated between `from` and `to` included (`YYYY-MM-DD`, at most 366 days), active or done but not
cancelled, by date then time (items without a time first).

## Live updates: `GET /api/events`

A `text/event-stream` (server-sent events) that announces every change, so clients reload what they show
instead of polling. Each event says what changed, not how:

| Event | Data | Sent when |
|---|---|---|
| `capture` | `{"type": "capture", "id": "58925cdd-…"}` | its status, transcript, question, messages or journal changed |
| `item` | `{"type": "item", "id": 72, "capture_id": "58925cdd-…"}` | an item was created or changed (`capture_id` may be `null`) |
| `review` | `{"type": "review", "id": 6}` | a review batch started or ended |
| `resync` | `{}` | the client was too slow and missed events: reload everything |

A comment line is sent regularly to keep the connection open through proxies. The stream ends when the
server stops; reconnect (browsers' `EventSource` does it on its own).

```sh
curl -N -H "Authorization: Bearer $KEY" "$URL/api/events"
```

## Agents

An agent that received a task (see [architecture](architecture.md#agent-tasks)) reports back with the
item endpoints, using the ids given in its task description:

```sh
curl -X POST "$KOUN_URL/api/items/86/complete" \
  -H "Authorization: Bearer $KOUN_AGENT_KEY" -H "Content-Type: application/json" \
  -d '{"reason": "Le mail est rédigé ; le brouillon est dans une note."}'
```

The reason is shown to the user: one sentence, in French. To create an item, use the format of `Item`;
`GET /api/schema/item` returns its JSON schema alone, and dates must use the `Day` and `DayTime` formats
[above](#dates).

## Dashboard

Not an API, but on the same server: `/` (Maintenant), `/agenda`, `/captures` and `/captures/{id}`. Log
in at `/login` with `KOUN_API_KEY`; the login cookie also opens `/api/events`, for the live updates.

`/connect` shows a QR code that configures the iPhone app: `koun://setup?url=<server>&key=<KOUN_API_KEY>`.
The server URL is the address the page was opened with (`Host`, or `X-Forwarded-Host` and
`X-Forwarded-Proto` behind a reverse proxy), so open the dashboard with the address the phone will use.
