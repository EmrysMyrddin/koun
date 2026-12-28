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
Once the user changed an item, changes by agents are refused with `409`.

| Status | Meaning |
|---|---|
| 400 | Invalid request (message says why: missing field, bad date…) |
| 401 | Missing or wrong key |
| 403 | The agent key on a dashboard page |
| 404 | Unknown capture or item |
| 409 | Conflict: an item the user changed, touched by an agent |
| 413 | Upload too large (> 50 MB) |
| 422 | JSON body that does not match the expected shape (message says where) |

## Endpoints

| Request | Body | Response |
|---|---|---|
| `POST /api/captures` | multipart, see below | `201` created / `200` already known, `Capture` |
| `GET /api/captures` | | `[Capture]`, newest first, at most 200 |
| `GET /api/captures/{id}` | | `CaptureDetail` |
| `GET /api/captures/{id}/audio` | | the audio file; supports HTTP range requests |
| `POST /api/captures/{id}/retry` | | `202`: transcribe and classify again from scratch |
| `POST /api/captures/{id}/question` | `{"question": null}` | `204`: clears the question |
| `POST /api/captures/{id}/items` | `{"item": Item, "reason": "…"}` | `201`, `{"id": 42}` |
| `PUT /api/items/{id}` | `{"item": Item, "reason": "…"}` | `ItemRecord` |
| `POST /api/items/{id}/complete` | `{"reason": null}` | `ItemRecord` |
| `POST /api/items/{id}/cancel` | `{"reason": null}` | `ItemRecord` |
| `POST /api/items/{id}/reopen` | `{"reason": null}` | `ItemRecord` |
| `POST /api/reviews/run` | | `202`: review pending captures now instead of waiting |
| `GET /api/reviews/{id}` | | `ReviewBatch`: a review with its captures and their items |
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

A `Capture` with three more fields: `items` (`[ItemRecord]`), `changes` (history of the items) and
`events` (history of the capture).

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

Not an API, but on the same server: `/` lists the captures, `/captures/{id}` shows one. Log in at
`/login` with `KOUN_API_KEY`.
