# koun iOS app — hand-off

This document is everything needed to build the iOS app of koun in a fresh session, on a Mac, without
access to the server it talks to. Start with **phase 1**. Phases 2 and 3 are described so that the
architecture leaves room for them; do not build them yet.

## What koun is

koun is a personal assistant for a person with ADHD. Its whole point: **capturing a thought must cost
nothing**. The person presses a button, speaks, and forgets about it. The system does the filing.

```
iPhone app ──audio──▶ koun server (Rust, `server/` in this repository, on a Linux PC with a GPU)
                        1. Whisper transcribes (French)
                        2. a small, fast model turns the message into simple items:
                           todo, reminder, event, note                      (~5 s)
                        3. every 30 min, a stronger model reviews the batch: fixes mistakes,
                           settles doubts, asks the user questions, creates agent tasks  (~1 min)
                        4. agent tasks (write an email, update a list…) go to agents (Paperclip),
                           which report back through the same API
```

The app is the front door: **record, never lose a recording, and show what became of it.** Later it
also becomes the place where reminders reach the person (phase 2).

- UI language: **French**. The person speaks French; transcripts and items are French.
- Reliability beats features. If a recording can get lost, the person stops trusting the system and
  stops using it. Every design decision below follows from that.
- The server's web dashboard already shows captures, items and their history; the app does not need to
  replicate everything, only what is useful on the go.

## Phase 1 — capture, reliable upload, status

### Recording

- **One big record button** on the main screen. Tap to start, tap to stop. No confirmation dialog,
  no title to type.
- **Entry points that start recording immediately**, without navigating:
  - an App Intent ("Capturer") usable from the **Action button**, Siri and Shortcuts;
  - a **Control Center** control and a **Lock Screen** widget (iOS 18 `ControlWidget`);
  - look at `AudioRecordingIntent` (iOS 18+), which allows recording to start from these entry points;
    it requires showing a Live Activity while recording, which is also good feedback.
- Format: **AAC in an `.m4a` container, mono**, 16–22 kHz, ~32–64 kbit/s. Whisper does not need more.
  Upload limit: 50 MB per capture (≈ 2 h at 48 kbit/s).
- Recording continues when the screen locks (audio background mode). Interruptions (a call) stop the
  recording cleanly and keep what was recorded.
- Immediate feedback when stopping: haptic + "Enregistré", **even offline**.

### Local-first storage

When a recording **starts**:

1. generate a UUID (lowercase, hyphenated: `9a86f079-7d89-4ec3-8629-4183328f66a1`);
2. note `recorded_at` = start time, with the device's UTC offset (RFC 3339: `2026-12-28T23:30:00+01:00`).
   The server uses it to understand "demain", "vendredi"… relative to when the person spoke, not when
   the upload got through;
3. write the audio to `Application Support/captures/<uuid>.m4a`, and the metadata (id, recorded_at,
   local state) to a small store (SwiftData or a JSON file).

A capture is deleted from the device **only after the server confirmed it** (201 or 200), and even then
keep the audio a few days (e.g. 7) so it can be replayed offline. Put the store in an **App Group**
container if the widget or intents need to read it.

### Upload

- `POST /api/captures` (see the API below). The server is **idempotent on the id**: sending the same
  capture twice returns `200` with the existing capture instead of `201`. Retry freely.
- Use a **background `URLSession`** (`URLSessionConfiguration.background`) so uploads finish after the app
  is closed. Background sessions only upload from files: write the multipart body to a temporary file,
  then `uploadTask(with:fromFile:)`.
- Retry on: app launch and return to foreground, network coming back (`NWPathMonitor`), and periodically
  (`BGAppRefreshTask`). Back off between attempts. A `4xx` other than 401/408/429 will not succeed by
  retrying: mark the capture as failed and show the server's message.
- A capture uploaded but never confirmed (app killed mid-request) is simply sent again: the server
  deduplicates.

### Capture list and detail

- **List**: newest first. Local captures not yet confirmed appear with "En attente d'envoi" / "Envoi…".
  Confirmed ones show the server status (see "Statuses"). Pull to refresh.
- **Detail**: audio player (local file, or `GET /api/captures/{id}/audio`), transcript, the reviewer's
  question if any, the items with their state, and the history of changes (who changed what and why —
  this is how the person verifies what the system did).
- **Actions on items**: ✅ Fait, ✖ Annuler, ↺ Rouvrir. A change made by the user locks the item: agents
  can no longer modify it.
- **Question**: when the reviewer asked something, show it prominently with a "C'est réglé" button
  (clears it). Answering in the app is not supported yet; the person answers by recording a new message.
- While a capture is being processed (statuses `received`, `transcribing`, `classifying`), poll its
  detail every few seconds while it is on screen. There is no push yet. Refresh the list when the app
  comes to the foreground.

### Settings

- Server URL and API key, the key stored in the **Keychain**. A "Tester la connexion" button
  (`GET /api/captures` → 200 is OK, 401 is a wrong key).
- No account, no login screen: it is a single-user system.

### Definition of done for phase 1

- [ ] Recording from the Action button / Control Center starts in under a second.
- [ ] A capture recorded in airplane mode is uploaded automatically when the network comes back, without
      opening the app again.
- [ ] Killing the app during an upload loses nothing and creates no duplicate.
- [ ] The list shows each capture's status, and the detail shows what the system did with it.
- [ ] Items can be marked done, cancelled and reopened.

## Server API

Base URL: configurable (see "Reaching the server"). Every request carries
`Authorization: Bearer <API key>`. Responses are JSON, except errors, whose body is a plain-text
message (French or English) meant to be shown as is.

| Status | Meaning |
|---|---|
| 400 | Invalid request (message says why: missing field, bad date…) |
| 401 | Missing or wrong key |
| 404 | Unknown capture or item |
| 409 | Conflict, e.g. an agent touching an item the user changed |
| 413 | Upload too large (> 50 MB) |
| 422 | JSON body that does not match the expected shape (message says where) |

### Endpoints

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
| `GET /api/schema/item` | | JSON schema of `Item` |

`reason` is optional and may be `null`; the item endpoints still need a JSON body (`{}` is fine).

### Upload: `POST /api/captures`

`multipart/form-data` with three fields:

| Field | Content |
|---|---|
| `id` | the capture's UUID, chosen by the app |
| `recorded_at` | RFC 3339 with offset: `2026-12-28T23:30:00+01:00` |
| `audio` | the file; `Content-Type: audio/mp4` (or a `.m4a` file name) |

Also accepted: `audio/wav`, `audio/mpeg`, `audio/ogg`, `audio/webm`.

```sh
curl -H "Authorization: Bearer $KEY" \
  -F id=$(uuidgen | tr A-Z a-z) -F recorded_at=2026-12-28T23:30:00+01:00 \
  -F audio=@message.m4a "$URL/api/captures"
```

### Capture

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

### CaptureDetail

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

### Item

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
The examples in this document use invented names.

## Reaching the server

The server runs on a Linux machine at home and is not reachable from the internet yet. Exposing it is a
server-side task (a reverse proxy with TLS, or a VPN like Tailscale), to do before testing on the phone
outside the home network. The app must simply accept any `https://` base URL.

### Running koun on the Mac for development

The server builds on macOS. Without the GPU machine, transcription fails, so captures end up `failed`
with a clear error — but upload, idempotency, list, detail, audio playback and item actions all work,
which is everything phase 1 needs.

```sh
# Rust: https://rustup.rs
cd server
cp .env.example .env
# In .env: set KOUN_API_KEY and KOUN_LLM_API_KEY to random values (openssl rand -hex 32),
# KOUN_BIND=0.0.0.0:8090 to reach it from the phone on the same network, and KOUN_REVIEWER=none.
SQLX_OFFLINE=true cargo run
```

`SQLX_OFFLINE=true` builds against the checked-in query metadata (`server/.sqlx/`), without a database. The web
dashboard is then at `http://<mac>:8090/` (log in with the API key). For plain `http` on the local
network, allow it in the app's ATS settings for development only (`NSAllowsLocalNetworking`).

To get realistic data (transcripts, items, reviews), point the app at the real server once it is exposed.

## Phase 2 — reminders that do not let go (later)

Why: notifications in stock apps disappear once swiped, even when the thing was not done. For ADHD that
means forgotten things. koun reminders stay until explicitly handled.

Server side (not built yet): a reminder engine with the state of each reminder (pending, notified,
snoozed, done), endpoints to list what is due and to act on it, and APNs push.

App side:

- Schedule **local notifications** from the reminders the server returns, so they fire offline.
- Actions directly on the notification (`UNNotificationCategory`): **✅ Fait**, **⏰ +15 min**,
  **🌙 Ce soir**, **📅 Demain**. Dismissing is not "done": without an answer, the reminder comes back
  (e.g. after 15, then 30 minutes).
- `insistence`: `low` → no notification, only in lists; `normal` → repeated notification; `important` →
  time-sensitive interruption level (gets through Focus), and possibly an alarm (AlarmKit, iOS 26).
- A **"Maintenant"** tab with everything due and not handled, a Lock Screen / Home Screen widget showing
  it, and the app badge with the count.

Plan the navigation so a "Maintenant" tab can be added next to the captures.

## Phase 3 — streaming (later)

Goal: the result almost instantly after stopping. The app streams audio to the server while recording
(WebSocket); the server transcribes each segment at the speaker's pauses, shows the transcript live, and
starts the analysis speculatively during a pause. **The local file and the normal upload stay the source
of truth**: the stream is only a speed bonus, and the upload of phase 1 still happens. The protocol will
be defined with the server work.

## Practical notes

- Put the Xcode project in `ios/` in this repository.
- Deployment target: iOS 18 (controls and `AudioRecordingIntent`); iOS 26 APIs such as AlarmKit behind
  availability checks later.
- Swift 6 strict concurrency, SwiftUI.
- A paid Apple developer account will be needed for TestFlight, push notifications and time-sensitive
  notifications. Phase 1 works with a free account (the app expires after 7 days on the device).
- Never commit the API key or the server URL.
