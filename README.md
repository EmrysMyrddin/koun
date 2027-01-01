# koun

*Koun* is Breton for "memory". A personal assistant for a person with ADHD: you record a voice
message, and koun turns it into todos, reminders, events, notes and tasks for agents — then shows what
it did and why.

```
voice message ─▶ Whisper ─▶ small model: simple items (~5 s)
                         ─▶ bigger model, every 30 min: review, fixes, questions, agent tasks (~1 min)
                         ─▶ agents (Paperclip): emails to draft, lists to update… (report back to koun)
```

Everything runs locally: the models are served by [llama-swap](https://github.com/mostlygeek/llama-swap)
(whisper.cpp and llama.cpp).

- `server/` — the server (Rust, axum, SQLite). Every change to an item is recorded with who made it and why;
  what the user changed, agents can no longer touch.
- `agent/AGENTS.md` — instructions of the agent executing tasks.
- `ios/` — the iPhone and Apple Watch apps ([how they work](ios/README.md)).
- `android/` — the Android app ([how it works](android/README.md)).
- `docs/` — [how it works](docs/architecture.md), [configuration](docs/configuration.md),
  [API](docs/api.md), [iOS app hand-off](docs/ios-app.md).
- `PLAN.md` — what is done and what comes next.

## Running

```sh
cd server
cp .env.example .env   # then fill in the keys; every setting is documented there
cargo run
```

The dashboard is served at the bound address (log in with `KOUN_API_KEY`). Without a database at build
time, build with `SQLX_OFFLINE=true` (query metadata is checked in under `server/.sqlx/`). Setting up
the models and Paperclip is described in [configuration](docs/configuration.md).
