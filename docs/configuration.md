# Configuration

koun is configured with environment variables, read from `server/.env` at startup (see
`server/.env.example`). It needs a model server for transcription and analysis, and optionally an
Obsidian vault and Paperclip for agent tasks.

## Running

```sh
cd server
cp .env.example .env    # fill in the keys: openssl rand -hex 32
cargo run --release
```

SQL queries are checked at compile time. With a database available, `DATABASE_URL=sqlite:data/koun.db`
in `.env` is used for that (create it with `sqlx database create && sqlx migrate run`, from
[sqlx-cli](https://crates.io/crates/sqlx-cli)). Without one, build with `SQLX_OFFLINE=true`: the query
metadata is checked in under `server/.sqlx/`. After changing a query, regenerate it with
`cargo sqlx prepare`.

Logs go to stdout; `RUST_LOG` overrides the default level (`koun=info,tower_http=info`).

## Settings

### Server

| Variable | Default | |
|---|---|---|
| `KOUN_BIND` | `127.0.0.1:8090` | Address to listen on. Agents running in containers need an address they can reach. |
| `KOUN_DATA_DIR` | `data` | Database and audio files. |
| `KOUN_TIMEZONE` | `Europe/Paris` | IANA time zone of the user. Item dates are in this zone. |
| `KOUN_API_KEY` | required | Key of the user: app, dashboard login, scripts. At least 32 characters. |

### Models

| Variable | Default | |
|---|---|---|
| `KOUN_LLM_URL` | `http://172.18.0.1:8080` | OpenAI-compatible endpoint serving every model (llama-swap). |
| `KOUN_LLM_API_KEY` | required | Key for that endpoint. |
| `KOUN_TRANSCRIBE_MODEL` | `whisper-large-v3-turbo` | Speech-to-text model. |
| `KOUN_LANGUAGE` | `fr` | Language passed to the transcription. |
| `KOUN_CLASSIFY_MODEL` | `gemma-4-e4b` | Small model of the first pass. |

### Review

| Variable | Default | |
|---|---|---|
| `KOUN_REVIEWER` | `direct` | `direct`: koun asks `KOUN_REVIEW_MODEL` once per batch. `none`: no second pass. |
| `KOUN_REVIEW_MODEL` | `qwen3.8-flash-next-iq4` | Model of the second pass. |
| `KOUN_REVIEW_REASONING_EFFORT` | `medium` | Passed to the chat template as `reasoning_effort`. Empty keeps the model's default. |
| `KOUN_REVIEW_INTERVAL_MINUTES` | `30` | Time between two batches. |

### Agent tasks

| Variable | Default | |
|---|---|---|
| `KOUN_TASK_RUNNER` | `none` | `none`: agent tasks stay in koun. `paperclip`: they are sent to Paperclip. |
| `KOUN_AGENT_API_KEY` | required with a task runner | Key given to the agents. At least 32 characters, different from `KOUN_API_KEY`. It only opens the API, not the dashboard. |
| `KOUN_PUBLIC_URL` | `http://<KOUN_BIND>` | URL at which agents reach koun, written in the task descriptions. |
| `KOUN_PAPERCLIP_URL` | `http://127.0.0.1:3100` | Paperclip server. |
| `KOUN_PAPERCLIP_TOKEN` | required with Paperclip | Board API key, ideally restricted to the company. |
| `KOUN_PAPERCLIP_COMPANY_ID` | required with Paperclip | Company the tasks are created in. |
| `KOUN_PAPERCLIP_AGENT_ID` | required with Paperclip | Agent the tasks are assigned to. |
| `KOUN_PAPERCLIP_PROJECT_ID` | optional | Project the tasks are filed under. |

### Notes

| Variable | Default | |
|---|---|---|
| `KOUN_VAULT_DIR` | unset | Obsidian vault. Notes are written to `Koun/Inbox/` in it. Unset: notes stay in the database. |

## Models

koun talks to a single OpenAI-compatible endpoint and only needs three model names. A good fit is
[llama-swap](https://github.com/mostlygeek/llama-swap) in front of llama.cpp's `llama-server` and
whisper.cpp's `whisper-server`. What koun needs:

- **Transcription** at `/v1/audio/transcriptions`. whisper.cpp's `whisper-server` serves it with
  `--inference-path /v1/audio/transcriptions --convert` (the conversion needs ffmpeg, for `.m4a`).
- **Chat completions with `response_format: json_schema`**, which llama-server enforces with a grammar.
  The schemas are strict and nested; small models only produce valid answers thanks to that.
- The first pass benefits a lot from a thinking model: with reasoning on, the small model gets dates
  right far more often, for ~5 s per message instead of ~2.

The first pass runs on every message, so its model should stay loaded: in llama-swap, put the small
model and Whisper in a group that is never swapped out, and preload them. The big model can be swapped
in for reviews.

```yaml
models:
  gemma-4-e4b:
    ttl: 0
    cmd: >
      llama-server --port ${PORT} -m /models/gemma-4-E4B_q4_0-it.gguf
      -ngl 99 -c 16384 -fa on --parallel 1 --reasoning on

  whisper-large-v3-turbo:
    ttl: 0
    checkEndpoint: /health
    cmd: >
      whisper-server --port ${PORT} -m /models/ggml-large-v3-turbo-q8_0.bin
      --inference-path /v1/audio/transcriptions --convert -l fr

  qwen3.8-flash-next-iq4:
    ttl: 3600
    cmd: >
      llama-server --port ${PORT} -m /models/Qwen3.8-Flash-Next-UD-IQ4_XS-00001-of-00004.gguf ...

routing:
  router:
    use: group
    settings:
      groups:
        main:
          swap: true
          exclusive: false
          members: [qwen3.8-flash-next-iq4]
        helpers:
          persistent: true
          swap: false
          exclusive: false
          members: [gemma-4-e4b, whisper-large-v3-turbo]

hooks:
  on_startup:
    preload: [gemma-4-e4b, whisper-large-v3-turbo]
```

Give koun its own key in llama-swap's `apiKeys`, and another one to each other client (Paperclip…).

**Reasoning effort.** Some chat templates (Qwen's among them) default to maximum reasoning. koun sends
`chat_template_kwargs: {"reasoning_effort": …}` for the review (`KOUN_REVIEW_REASONING_EFFORT`); at
`medium`, reviews are about twice as fast as at the default, without visible loss.

## Paperclip

[Paperclip](https://github.com/paperclipai/paperclip) runs the agents that execute tasks. koun creates
one issue per task, assigned to one agent; the agent reports back through koun's API. Paperclip is
optional: without it (`KOUN_TASK_RUNNER=none`), agent tasks stay visible in koun.

### Install

The official Docker image (`ghcr.io/paperclipai/paperclip`) ships the agent CLIs (Claude Code,
OpenCode…). A few points from experience:

- The container must reach koun (`KOUN_PUBLIC_URL`) and the model server. From a container, `localhost`
  is the container itself: use an address of the host on a Docker network, and make koun listen on it.
- Bind the published port to the host only (`127.0.0.1:3100:3100`) unless a reverse proxy needs it.
- Set `BETTER_AUTH_SECRET`, `PAPERCLIP_TOOL_ACTION_SIGNING_SECRET` and **`PAPERCLIP_AGENT_JWT_SECRET`**
  (without the last one, agents cannot authenticate during runs). Keep them across restarts.
- Behind a public URL: set `PAPERCLIP_PUBLIC_URL`, list the extra host names in
  `PAPERCLIP_ALLOWED_HOSTNAMES`, and set **`PAPERCLIP_AUTH_DISABLE_SIGN_UP=true`** once your account
  exists — sign-up is open by default. The `public` exposure mode refuses the embedded database; keep
  `private` (login is still required) or provide an external PostgreSQL.
- `PAPERCLIP_TELEMETRY_DISABLED=1` turns off telemetry.
- In the Docker image, Claude agents fail verification with *"claude-agent-acp resolves outside the
  selected provider root"* ([paperclip#18557](https://github.com/paperclipai/paperclip/issues/18557)).
  Workaround until the fix is released:

  ```yaml
  PAPERCLIP_ACPX_PROVIDER_PACKAGE_ROOT: /opt/paperclip-runner/provider-pack
  PAPERCLIP_ACPX_PROVIDER_PACKAGE_MANIFEST: /opt/paperclip-runner/provider-pack/package.json
  ```

### An agent on a local model

The setup wizard's custom gateway form did not work for a local model; configure the agent through the
API instead (with a board key, `Authorization: Bearer …`).

1. Store the keys as company secrets: the model server key, and `KOUN_AGENT_API_KEY`.

   ```http
   POST /api/companies/{companyId}/secrets
   {"name": "koun-agent-key", "value": "…"}
   ```

2. Create the agent with the classic Claude Code adapter, pointed at the model server. Do not attach an
   AI connection (subscription): it cannot be removed later, and its credentials would be sent to the
   model server.

   ```http
   POST /api/companies/{companyId}/agents
   {
     "name": "Assistant",
     "adapterType": "claude_local",
     "runner": "legacy",
     "adapterConfig": {
       "engine": "cli",
       "model": "claude-sonnet-5-5",
       "timeoutSec": 3600,
       "dangerouslySkipPermissions": true,
       "env": {
         "ANTHROPIC_BASE_URL": "http://<model server>",
         "ANTHROPIC_API_KEY": {"type": "secret_ref", "secretId": "<model key secret>", "version": "latest"},
         "ANTHROPIC_AUTH_TOKEN": {"type": "secret_ref", "secretId": "<model key secret>", "version": "latest"},
         "ANTHROPIC_DEFAULT_OPUS_MODEL": "claude-sonnet-5-5",
         "ANTHROPIC_DEFAULT_SONNET_MODEL": "claude-sonnet-5-5",
         "ANTHROPIC_DEFAULT_HAIKU_MODEL": "claude-haiku-4-5",
         "ANTHROPIC_SMALL_FAST_MODEL": "claude-haiku-4-5",
         "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1",
         "DISABLE_TELEMETRY": "1",
         "DISABLE_ERROR_REPORTING": "1",
         "API_TIMEOUT_MS": "1800000",
         "KOUN_URL": "<KOUN_PUBLIC_URL>",
         "KOUN_AGENT_KEY": {"type": "secret_ref", "secretId": "<agent key secret>", "version": "latest"}
       }
     },
     "runtimeConfig": {"heartbeat": {"enabled": false, "wakeOnDemand": true, "maxConcurrentRuns": 1}}
   }
   ```

3. Upload its instructions, `agent/AGENTS.md`:

   ```http
   GET /api/agents/{agentId}/instructions-bundle/file?path=AGENTS.md     → revision.id
   PUT /api/agents/{agentId}/instructions-bundle/file
   {"path": "AGENTS.md", "baseRevisionId": "<revision.id>", "content": "…"}
   ```

4. Create a board key restricted to the company for koun (`KOUN_PAPERCLIP_TOKEN`). Keys expire after 30
   days unless created with `"expiresAt": null`.

   ```http
   POST /api/board-api-keys
   {"name": "koun", "companyId": "<companyId>", "expiresAt": null}
   ```

Claude Code needs two things from the model server:

- **Claude model names.** Claude Code refuses names it does not know, before sending anything. Map Claude
  names to the local models; in llama-swap, `setParamsByID` also lowers the reasoning effort for the
  agent only:

  ```yaml
  qwen3.8-flash-next-iq4:
    filters:
      setParamsByID:
        "claude-sonnet-5-5":
          chat_template_kwargs:
            reasoning_effort: medium
  gemma-4-e4b:
    aliases: [claude-haiku-4-5]
  ```

- **System messages in the middle of a conversation.** Claude Code sends them, and some chat templates
  (Qwen's) raise *"System message must be at the beginning"*. Load a copy of the template with
  `--chat-template-file` where that `raise_exception` is replaced by rendering the message in place:

  ```jinja
  {%- if message.role == "system" or message.role == "developer" %}
      {{- '<|im_start|>system\n' + content + '<|im_end|>\n' }}
  ```

  The current template of a running model is in llama-server's `/props` (`chat_template`).

Claude Code's prompt is long (~12k tokens) and it works in several turns: expect a few minutes per task
on a model partly offloaded to RAM. That is fine for background tasks, and the reason the review itself
does not go through an agent.
