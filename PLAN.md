# Koun — plan

## Done

1. **Server and dashboard**: upload with safe retries, SQLite, audio storage, dashboard.
2. **First pass**: Whisper transcription, Gemma 4 E4B classification into a list of items, date checks in code.
3. **Items and second pass**: item history (who, what, why), user locks, Obsidian notes in `Koun/Inbox/`.
4. **Two-step analysis**: the small model only handles simple items (todo, reminder, event, note); a bigger
   model reviews each batch directly (one request, JSON schema), fixes the items, asks the user when
   something is ambiguous, and creates the agent tasks, which koun hands to Paperclip (`server/src/tasks.rs`).
   The agent reports back through koun's API with its own key (instructions in `agent/AGENTS.md`).
   Tested end to end: review ~45 s, agent task ~5 min.

## Next

5. **iOS app, upload version** (see `docs/ios-app.md`, `ios/README.md`): record, save locally first,
   background upload with retries, Action button and widget, capture list with statuses. Goal: test the
   whole flow from the phone. *In progress*: written (native Swift, iPhone + Apple Watch), to be tested on
   devices. The watch records and hands its recordings to the iPhone; direct upload from the watch later.
6. **Persistent reminders**: reminder engine on the server, local notifications that repeat until handled
   (✅ Fait / ⏰ +15 min / 🌙 Ce soir / 📅 Demain), push (APNs), time-sensitive and AlarmKit for important ones.
7. **End-to-end streaming**, on top of the upload version, which stays the safety net:
   - the app streams audio over a WebSocket while still writing the full file locally;
   - koun detects pauses (VAD) and sends each segment to Whisper as soon as it ends, with the previous
     text as context; the app shows the transcript live;
   - after a pause of ~1.5 s, koun starts the classification speculatively on the transcript so far, and
     throws the result away if speech continues;
   - target: ~0.5 s between "stop" and the result in the usual case.
8. **Production**: systemd service, exposing the server to the phone, real Obsidian vault with LiveSync.

## Later

- Daily brief, memory agent (embeddings over the vault), Breton output.
- **Android app** (and Wear OS), once the whole system has proven itself: native Kotlin, same client
  contract as the iOS app (see "Why native" in `ios/README.md`).
