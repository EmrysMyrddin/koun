# koun — iOS and watchOS apps

The front door of koun: record a thought in one gesture, never lose it, see what became of it.
Requirements and phases: [docs/ios-app.md](../docs/ios-app.md). Server API: [docs/api.md](../docs/api.md).

## Building

```sh
brew install xcodegen
cd ios
cp Config/Local.xcconfig.example Config/Local.xcconfig   # your team id and a bundle id of yours
xcodegen                                                 # generates Koun.xcodeproj (not committed)
open Koun.xcodeproj
```

Xcode needs the iOS and watchOS platforms (Xcode > Settings > Components, or
`xcodebuild -downloadPlatform iOS` and `watchOS`). Run the `Koun` scheme on the iPhone; the watch app is
embedded and installs on the paired watch. Then connect it to the server: on the dashboard, open
"Connecter l'iPhone" (`/connect`) and scan the QR code, with "Scanner le code du tableau de bord" in
the app (Captures or Réglages) or with the iPhone's Camera. Or, in the app's
Réglages tab, enter the server URL and the API key (`KOUN_API_KEY`) by hand.

In Debug builds, launch arguments help in the simulator, which can neither scan nor open a link without
asking: `-KounSetup "koun://setup?url=…&key=…"` connects, `-KounTab agenda|captures|settings` opens a tab,
`-KounCapture <id>` a capture's page, `-KounDay 2027-01-01` a day of the agenda.

`KounCore` is a Swift package with no UI, tested on the Mac:

```sh
cd ios/KounCore && swift test
```

### The API client

The requests and response types come from the server's OpenAPI document, `server/openapi.json`, through
Apple's [swift-openapi-generator](https://github.com/apple/swift-openapi-generator). The generated code is
committed in `KounCore/Sources/KounCore/Generated/`: Xcode's build plugin cannot run it, because the
iPhone app embeds the watch app and builds `KounCore` for both, which makes two plugin runs write the
same files. After a change to the schema, regenerate and commit:

```sh
ios/KounCore/generate.sh
```

It builds the generator's command line (pinned in `KounCore/Generator/Package.swift`) the first time,
which takes a minute or two. `swift test` regenerates into a temporary folder and fails if the committed
code differs. The settings are in `KounCore/openapi-generator-config.yaml`.

The generated types stay internal to `KounCore`. `KounClient` calls the generated client and maps its
answers to the app's types (`Payloads.swift`), so a server change that breaks the contract breaks the
build there. The schema's enums are replaced with the app's own (`typeOverrides`), which keep a value
they don't know instead of failing the whole response, and `Item` with `LenientItem`, which does the
same for an item of a new type: an older app keeps working with a newer server. Three requests stay hand-written: the upload (a background
`URLSession` only uploads from a file), the live updates (`GET /api/events`, server-sent events) and
the audio download.

## Layout

| Path | What |
|---|---|
| `KounCore/` | Shared by the iPhone and the watch: API types and client (generated, see above; live updates included), calendar days and French dates as the dashboard writes them, local capture store, upload preparation and retry policy, audio compression, watch transfer format. |
| `Koun/` | The iPhone app, with the dashboard's pages as tabs: Maintenant, Agenda (6-week grid or a week, a day in a sheet), Captures and a capture's page; plus the recorder, background uploader, settings, App Intents. `PlanStore` keeps what is shown up to date with the server's live updates. |
| `Shared/` | Compiled into the app and the widget extension: the capture intents and the Live Activity's attributes. |
| `KounWidgets/` | Widget extension: the "Capturer" control (Control Center, Lock Screen, Action button) and the recording Live Activity. |
| `KounWatch/` | The watch app: records and hands recordings to the iPhone. |
| `KounWatchWidgets/` | Watch complication that opens the watch app already recording. |
| `project.yml` | XcodeGen spec; `Config/` holds the build settings, your own in `Local.xcconfig`. |

## How it works

### A capture's life

1. **Start** (big button, Action button, control, Siri, watch): a UUID and `recorded_at` (with the UTC
   offset) are chosen, and `<id>.json` is written to `Application Support/captures/` *before* the first
   sample.
2. **Recording** goes to `<id>.caf`, uncompressed PCM, 16 kHz mono. Unlike an `.m4a`, which is only valid
   once closed, a CAF file cut short by a crash is still readable: at launch, `recoverInterrupted()` finds
   captures left in the `recording` state and finishes them (`AudioFiles.repairCAF` fixes the header).
3. **Stop**: haptic and "Enregistré" at once, then the audio is compressed to `<id>.m4a` (AAC, 32 kbit/s,
   ≈ 14 MB/h) and the capture becomes `pending`.
4. **Upload** with a background `URLSession`: the system holds the request until there is network, even if
   the app is closed. Every pending capture always has one upload task (`Uploader.sync` restores it at
   launch, on foreground, when the network comes back and in a background refresh). A failure schedules
   the next attempt itself, with back-off. 200/201 → `confirmed`; a 4xx other than 401/408/429 →
   `rejected`, with the server's message and a "Renvoyer" button.
5. A confirmed capture's audio stays 7 days for offline replay, then the local copy is deleted.

The server deduplicates on the id, so any doubt is resolved by sending again.

### Recording without opening the app

`ToggleCaptureIntent` ("Capturer") starts a recording, or stops the running one. It is an
`AudioRecordingIntent`, which lets the app open the microphone from the background, **and** a
`LiveActivityIntent`, which is what makes the system run it in the app's process (otherwise it runs in the
widget extension, which has no microphone permission). Constraints this code respects:

- recording must be started *before* `perform()` returns;
- while the audio session is active at the end of `perform()`, a Live Activity must exist, otherwise the
  system kills the app; so the Live Activity starts first, and when stopping, the session is deactivated
  before the Live Activity ends;
- from the background, the session must use `.mixWithOthers`.

When recording cannot start in the background (microphone permission never asked, refused by the system),
the intent continues in the foreground on iOS 26 (`continueInForeground`); on iOS 18 it shows "Ouvrez
Koun pour enregistrer".

Setting it up on the phone: Réglages > Bouton Action > Commandes > Koun "Capturer"; the same control can go
in Control Center and on the Lock Screen. Siri: "Capturer avec Koun".

### Apple Watch

The watch records the same way (CAF, then `.m4a`), then hands the file to the iPhone with
`WCSession.transferFile`: the system queues it, keeps it across restarts and delivers it to the iPhone app
once the iPhone is reachable (at the latest the next time the app runs; whether iOS wakes it for this in
the background is to be checked on a device). The iPhone stores it like its own recordings and uploads it. The watch deletes its copy once the transfer succeeded.

Fastest path on the watch: add the "Capturer" complication to the watch face; tapping it opens the app
already recording. Tap the big button to stop.

Not done yet: uploading directly from the watch when the iPhone is away (the server already deduplicates,
so both paths could coexist); starting from the watch's Action button (Ultra) or Smart Stack.

### Why native (and Android later)

What makes capture frictionless is all platform-specific: App Intents, controls, Live Activities, the
watch app and WatchConnectivity on iOS; Quick Settings tiles, widgets, foreground services, WorkManager and
Wear OS on Android. A cross-platform framework would share little more than the list and detail screens,
and would put a bridge between the app and these APIs. The logic lives on the server, and the client
contract is small and documented (client-chosen UUID, `recorded_at` with offset, local-first storage,
idempotent upload, the statuses and labels of [docs/api.md](../docs/api.md)). The Android app will be
written natively in Kotlin against the same contract; `KounCore` and this file are its specification.

## Testing the definition of done

Phase 1's checklist is in [docs/ios-app.md](../docs/ios-app.md#definition-of-done-for-phase-1). Things
that only a device can show:

- **Airplane mode**: record, close the app, turn airplane mode off. The capture reaches the server without
  opening the app (background session).
- **Kill during upload**: start an upload of a long recording, swipe the app away. On next launch, nothing
  is lost and the server has one capture (it deduplicates).
- **Kill during recording**: start recording, kill the app from Xcode. On next launch, the recording
  appears and is uploaded.
- **Lock Screen**: press the Action button with the phone locked: the Live Activity appears and the
  recording starts; press again to stop.

A development server on the Mac is described in [docs/ios-app.md](../docs/ios-app.md#running-koun-on-the-mac-for-development).
Plain `http://` is accepted for local network addresses only (`NSAllowsLocalNetworking`).
