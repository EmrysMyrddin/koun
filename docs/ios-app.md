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

- `POST /api/captures` (see [api.md](api.md#upload-post-apicaptures)). The server is **idempotent on the id**: sending the same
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
  Confirmed ones show the server status (labels in [api.md](api.md#labels)). Pull to refresh.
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

The full reference is [`server/openapi.json`](../server/openapi.json), with the rules in [api.md](api.md).
Phase 1 uses:

- `POST /api/captures` — upload (multipart: `id`, `recorded_at`, `audio`); `201` new, `200` already known.
- `GET /api/captures` and `GET /api/captures/{id}` — list and detail, with items and history.
- `GET /api/captures/{id}/audio` — the recording (HTTP range requests supported).
- `POST /api/items/{id}/complete`, `/cancel`, `/reopen` — item actions (body `{}`).
- `POST /api/captures/{id}/question` with `{"question": null}` — "C'est réglé".
- `POST /api/captures/{id}/retry` — process a failed capture again.

Every request carries `Authorization: Bearer <API key>`. Errors are plain-text messages, to show as is.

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
