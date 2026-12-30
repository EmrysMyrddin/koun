# API

The API used by the app, the agents and scripts. Every route is under `/api` and needs
`Authorization: Bearer <key>`. Responses are JSON, except errors, whose body is a plain-text message meant
to be shown as is. The examples use invented names.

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
| 401 | Missing or wrong key |
| 403 | The agent key on a dashboard page, or on a request only the user may make |
| 404 | Unknown capture or item |
| 409 | Conflict: an item the user changed, touched by an agent; a message without a reviewer |
| 413 | Upload too large (> 50 MB) |
| 422 | JSON body that does not match the expected shape (message says where) |

## Endpoints

| Request | Body | Response |
|---|---|---|
| `POST /api/captures` | multipart, see below | `201` created / `200` already known, `Capture` |
| `GET /api/captures` | | `[Capture]`, newest first, at most 200, each with its `items` (`[ItemRecord]`) |
| `GET /api/captures/{id}` | | `CaptureDetail` |
| `GET /api/captures/{id}/audio` | | the audio file; supports HTTP range requests |
| `POST /api/captures/{id}/retry` | | `202`: transcribe and classify again from scratch |
| `DELETE /api/captures/{id}` | | `204`: deletes a capture whose processing failed, with its audio and history (`409` for any other capture, `403` with the agent key) |
| `POST /api/captures/{id}/question` | `{"question": null}` | `204`: clears the question |
| `POST /api/captures/{id}/messages` | `{"text": "le 8"}` | `202`: writes to the reviewer about the capture, see below |
| `POST /api/captures/{id}/items` | `{"item": Item, "reason": "…"}` | `201`, `{"id": 42}` |
| `PUT /api/items/{id}` | `{"item": Item, "reason": "…"}` | `ItemRecord` |
| `GET /api/items?from=2026-12-28&to=2027-02-07` | | `[ItemRecord]` dated in the range, see below |
| `POST /api/items/{id}/complete` | `{"reason": null}` | `ItemRecord` |
| `POST /api/items/{id}/cancel` | `{"reason": null}` | `ItemRecord` |
| `POST /api/items/{id}/reopen` | `{"reason": null}` | `ItemRecord` |
| `POST /api/reviews/run` | | `202`: review pending captures now instead of waiting |
| `GET /api/reviewer` | | `{"enabled": true, "waiting": 2, "running": false, "interval_minutes": 30}`: whether a reviewer is set up, how many captures wait for it, and whether it is reviewing now |
| `GET /api/reviews/{id}` | | `ReviewBatch`: a review with its captures and their items |
| `GET /api/now` | | `Now`: what is left to do, see below |
| `GET /api/events` | | live updates (server-sent events), see below |
| `GET /api/schema/item` | | JSON schema of `Item` |

`reason` is optional and may be `null`; the item endpoints still need a JSON body (`{}` is fine).

## Upload: `POST /api/captures`

`multipart/form-data` with three fields:

| Field | Content |
|---|---|
| `id` | the capture's UUID, chosen by the client |
| `recorded_at` | RFC 3339 with offset: `2026-12-28T23:30:00+01:00` |
| `audio` | the file; `Content-Type: audio/mp4` (or a `.m4a` file name) |

Also accepted: `audio/wav`, `audio/mpeg`, `audio/ogg`, `audio/webm`.

```sh
curl -H "Authorization: Bearer $KEY" \
  -F id=$(uuidgen | tr A-Z a-z) -F recorded_at=2026-12-28T23:30:00+01:00 \
  -F audio=@message.m4a "$URL/api/captures"
```

## Capture

```json
{
  "id": "9a86f079-7d89-4ec3-8629-4183328f66a1",
  "recorded_at": "2026-12-28T23:30:00+01:00",
  "received_at": "2026-12-28T22:28:09.377997246Z",
  "audio_mime": "audio/mp4",
  "status": "done",
  "transcript": "Rappelle-moi demain, à 10h d'appeler la mairie pour le passeport. …",
  "error": null,
  "review_id": 6,
  "question": null
}
```

- `status`:

  | Value | Show as |
  |---|---|
  | `received` | Reçu |
  | `transcribing` | Transcription… |
  | `classifying` | Analyse… |
  | `done` | ✅ Traité |
  | `needs_review` | ⚠️ À vérifier — a question is open, an item has a doubt, or nothing was found yet |
  | `failed` | ❌ Échec — `error` says why; `retry` restarts it |

- `review_id`: `null` until the capture is part of a review batch. The status can change after the review
  (e.g. back to `needs_review` when the reviewer asks a question).
- `question`: a question for the user from the reviewer, or `null`.

## CaptureDetail

A `Capture` with four more fields: `items` (`[ItemRecord]`), `changes` (history of the items),
`events` (history of the capture) and `messages` (the conversation with the reviewer, oldest first:
`{"id": 3, "at": …, "author": "user", "question": false, "text": "le 8", "review_id": null}`). `author` is
an actor; `question` is true when the message asks the user something. `review_id` is, for the user's
messages, the review that read it (`null` until then), and for the others the review that wrote it.

```json
{
  "id": "58925cdd-1c5e-4a22-98b5-785da604a823",
  "…": "…all the Capture fields…",
  "items": [
    {
      "id": 72,
      "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823",
      "kind": "reminder",
      "item": {
        "type": "reminder",
        "excerpt": "préviens-moi une heure avant.",
        "title": "Rappel rendez-vous chez le médecin",
        "at": "vendredi 2027-01-01 13:30",
        "insistence": "normal",
        "doubt": null
      },
      "doubt": null,
      "state": "active",
      "user_locked": false,
      "task_ref": null,
      "due_date": "2027-01-01",
      "due_time": "13:30",
      "created_at": "2026-12-28T18:00:22.073416498Z",
      "updated_at": "2026-12-28T18:00:22.073416498Z"
    }
  ],
  "changes": [
    {
      "id": 7,
      "item_id": 72,
      "at": "2026-12-28T18:00:22.073416498Z",
      "actor": "classifier",
      "action": "created",
      "item": { "…": "the item after the change, for created and updated" },
      "reason": null
    }
  ],
  "events": [
    { "id": 5, "at": "2026-12-28T18:00:22.073416498Z", "kind": "received", "message": "Audio reçu", "data": null }
  ]
}
```

- `ItemRecord.state`: `active`, `done`, `cancelled`.
- `ItemRecord.user_locked`: the user changed it; show a 🔒.
- `ItemRecord.task_ref`: for agent tasks, the reference of the task given to the agent (e.g. `KOU-2`).
- `ItemRecord.due_date` and `due_time`: when the item is due, in local time, read from the item: a todo's
  `due` (no time), a reminder's `at`, an event's `date` and `time`. `null` for notes, agent tasks and
  todos without a deadline. Use these rather than parsing the item.
- `changes[].actor` → label: `classifier` "Tri rapide", `reviewer` "Relecteur", `agent` "Agent",
  `user` "Vous". `action`: `created`, `updated`, `completed`, `cancelled`, `reopened`.
- `events[].kind`: `received`, `transcribed`, `classified`, `action`, `error` (show errors in red).
  `data` is free-form debugging JSON; it can be ignored.

## Item

Tagged by `type`. Every type has `excerpt` (the words of the transcript it comes from), `title` and
`doubt` (`null`, or what is uncertain — show it with ⚠️ on active items).

| `type` | Label | Other fields |
|---|---|---|
| `todo` | ☑️ À faire | `due`: `Day` or null |
| `reminder` | 🔔 Rappel | `at`: `DayTime`; `insistence`: `low` (discret, no notification), `normal` (repeated until handled), `important` |
| `event` | 📅 Événement | `date`: `Day`; `time`: `"14:30"` or null; `duration_minutes`; `location` |
| `note` | 🧠 Mémoire | `content`; `tags`: [string] |
| `complex` | 🤖 Tâche pour les agents | `instructions` |

Dates are **local time of the user, without offset**, written with their French weekday:

- `Day`: `"vendredi 2027-01-01"`
- `DayTime`: `"vendredi 2027-01-01 13:30"`

Parse them by dropping the first word; the weekday is redundant (it exists to catch model mistakes).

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

```json
{
  "date": "2026-12-29",
  "time": "10:30",
  "questions": [{ "capture_id": "58925cdd-…", "recorded_at": "2026-12-29T09:52:00+01:00", "question": "…" }],
  "overdue": [],
  "today": [],
  "upcoming": [],
  "upcoming_until": "2027-01-05",
  "important_later": [],
  "later_count": 5,
  "undated": [],
  "agents": [],
  "done_today": [{ "…": "an ItemRecord", "completed_by": "user", "completed_at": "2026-12-29T09:40:00Z" }]
}
```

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

The reason is shown to the user: one sentence, in French. To create an item, send it in the same format
as above; `GET /api/schema/item` returns its JSON schema, and dates must use the `Day` and `DayTime`
formats.

## Dashboard

Not an API, but on the same server: `/` (Maintenant), `/agenda`, `/captures` and `/captures/{id}`. Log
in at `/login` with `KOUN_API_KEY`; the login cookie also opens `/api/events`, for the live updates.

`/connect` shows a QR code that configures the iPhone app: `koun://setup?url=<server>&key=<KOUN_API_KEY>`.
The server URL is the address the page was opened with (`Host`, or `X-Forwarded-Host` and
`X-Forwarded-Proto` behind a reverse proxy), so open the dashboard with the address the phone will use.
