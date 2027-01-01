# koun — Android app

The front door of koun on Android: record a thought in one gesture, never lose it, see what became of it.
It does what the [iOS app](../ios/README.md) does, natively (Kotlin, Jetpack Compose, Material 3), against
the same server. Server API: [docs/api.md](../docs/api.md).

## Building

The tools come from mise (`mise.toml` at the root): Java 21 (Temurin), and the Android SDK's path
(`ANDROID_HOME=~/Library/Android/sdk`, with `cmdline-tools`, `platform-tools` and `emulator` on the
`PATH`). The SDK itself is Google's command-line tools, installed once by hand:

```sh
mise install
# From https://developer.android.com/studio#command-line-tools-only: unzip into
# ~/Library/Android/sdk/cmdline-tools/latest (the zip's cmdline-tools/ folder renamed latest/).
mise exec -- sdkmanager --licenses
mise exec -- sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0"
```

Then, from `android/`:

```sh
mise exec -- ./gradlew :core:test :app:assembleDebug :app:lintDebug
```

The APK is in `app/build/outputs/apk/debug/`.

### A release build

For everyday use, install a release build: signed with your own key, not debuggable, and installable
without the phone's developer options. The key stays out of the repo, in
`~/.android/koun-release.jks`, with its passwords in `~/.android/koun-release.properties`
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; another file can be given with
`-Pkoun.signing=<path>`). Without that file, the release build comes out unsigned. To create them:

```sh
mise exec -- keytool -genkeypair -keystore ~/.android/koun-release.jks -storetype PKCS12 -alias koun \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Koun"
```

Then `mise exec -- ./gradlew :app:assembleRelease` writes `app/build/outputs/apk/release/app-release.apk`.
Copy it to the phone (file transfer, Drive, email), open it and allow installing from that app when asked.
Every update must be signed with the same key, and have a higher `versionCode` (`app/build.gradle.kts`):
keep a copy of both files somewhere safe. A phone that has the debug build must uninstall it first.

Android is rolling out developer verification in 2027: an APK from a developer Google does not know will
no longer install on certified phones, except over `adb` or through a setting under the developer
options. Registering the package name and the key's SHA-256
(`apksigner verify --print-certs app-release.apk`) in the Android Developer Console, with a free
"limited distribution" account (up to 50 devices), keeps installs and updates working.

### The API client

`core` generates the client from the server's schema, [`server/openapi.json`](../server/openapi.json), at
every build (openapi-generator, `kotlin` / `jvm-okhttp4` / kotlinx.serialization), into
`core/build/generated/openapi`; it is never committed. A change to the schema shows up at the next build.
Two parts of the schema are mapped to hand-written types (`core/build.gradle.kts`):

- `Item`, a `oneOf` of the five kinds, which the generator turns into a sealed class that no variant
  extends: `core/.../Item.kt` reads and writes it, with an `Unknown` case for kinds added later;
- free-form objects (`CaptureEvent.data`, the item schema) become `JsonElement`.

The audio upload is written by hand too (`Upload.kt`): the generated one sends `.m4a` as `audio/mpeg`.

### On the emulator

```sh
mise exec -- sdkmanager "emulator" "system-images;android-37.0;google_apis_playstore;arm64-v8a"
mise exec -- avdmanager create avd -n koun -k "system-images;android-37.0;google_apis_playstore;arm64-v8a" -d pixel_9_pro_xl
mise exec -- emulator -avd koun &
mise exec -- ./gradlew :app:installDebug
```

The emulator reaches the Mac's `127.0.0.1` at `10.0.2.2`. To connect it to a server running on the Mac, open
the setup link (below) with `adb`, quoted so that the shell keeps the `&`:

```sh
adb shell am start -a android.intent.action.VIEW -d '"koun://setup?url=http%3A%2F%2F10.0.2.2%3A8090&key=<KOUN_API_KEY>"'
```

If the emulator hangs when recording, start it with `-audio none` (it then records silence).

### On a phone

Turn on the developer options (Settings > About > tap the build number 7 times), then USB debugging, and
plug the phone in; or, on the same Wi-Fi, Wireless debugging: "Pair device with pairing code", then

```sh
adb pair <ip>:<pairing port>     # asks for the code
adb connect <ip>:<port>          # the port shown on the Wireless debugging screen
```

`adb devices` lists it; `./gradlew :app:installDebug` installs the app. Then connect it to the server: on
the dashboard, open "Connecter l'iPhone" (`/connect`) and scan the QR code, with "Scanner le code du
tableau de bord" in the app (Captures or Réglages) or with the phone's camera: it is a setup link,
`koun://setup?url=<server>&key=<KOUN_API_KEY>`. Or, in Réglages, enter the URL and the API key by hand.

Android 17 asks for the local network permission before the app can reach a server at home, the first time
it connects. Plain `http://` is accepted for local network addresses only (`network_security_config.xml`).

## Layout

| Path | What |
|---|---|
| `core/` | A Kotlin library without Android, tested on the JVM: the generated client and `KounClient` around it, live updates (SSE), the local capture store, upload outcomes and retry policy, calendar days and French dates as the dashboard writes them, the statuses' labels. |
| `app/.../model/` | The recorder and its foreground service, the WorkManager uploader, the server settings (the API key encrypted with Tink), `CaptureLibrary` (the phone's captures and the server's list) and `PlanStore` (Maintenant, the agenda, actions on items, live updates). |
| `app/.../ui/` | The dashboard's pages as tabs: Maintenant, Agenda (6-week grid or a week, a day in a sheet), Captures and a capture's page, Réglages; the record button above the tabs; the celebrations. |
| `app/.../capture/` | Recording from outside the app: the Quick Settings tile, the home screen widget (Glance) and the activity they open. |

## How it works

### A capture's life

1. **Start** (the button above the tabs, the tile, the widget, the "Capturer" shortcut): a UUID and
   `recorded_at` (with the UTC offset) are chosen, and `<id>.json` is written to `files/captures/` *before*
   the first sample.
2. **Recording** runs in a foreground service of type `microphone`, so it goes on with the screen locked
   or another app in front. It goes to `<id>.aac` (AAC in ADTS, 22 kHz mono, 48 kbit/s): unlike an
   `.m4a`, a file cut short by a crash is still readable. At launch, `recoverInterrupted()` finishes
   captures left in the `recording` state. A phone call stops the recording, keeping what was said.
3. **Stop**: haptic and "Enregistré" at once (under 1 s, nothing is kept), then the audio is copied
   without re-encoding into `<id>.m4a` and the capture becomes `pending`.
4. **Upload** with WorkManager, one unique job per capture, which waits for the network and survives the
   app being closed or the phone restarting, with back-off from 30 s. 200/201 → `confirmed`; a 4xx other
   than 401/408/429 → `rejected`, with the server's message and a "Renvoyer" button.
5. A confirmed capture's audio stays 7 days for offline replay, then the local copy is deleted.

The server deduplicates on the id, so any doubt is resolved by sending again.

### Recording without opening the app

Android lets a `microphone` foreground service start only while the app is visible. The tile, the widget
and the shortcut therefore open `CaptureActivity`, transparent, which asks for the microphone if needed,
starts the service and closes: the recording starts without the app showing. Tapping the tile or the widget
again stops it, as does "Arrêter" in the recording's notification.

- **Tile**: pull down Quick Settings, edit, drag "Capturer" in. From the lock screen, it asks to unlock
  first.
- **Widget**: long-press the home screen, Widgets, Koun, "Capturer". It turns red while recording.
- **Shortcut**: long-press the app's icon; "Enregistrer un message" can also be dragged to the home screen.

### Live updates

While the app is in front, it keeps one connection to `/api/events` and reloads what is shown on each
change, after a reconnection, and when it comes back to the front. In the background, nothing runs but
uploads.

## Testing the definition of done

The iOS app's checklist, [docs/ios-app.md](../docs/ios-app.md#definition-of-done-for-phase-1), applies.
On a phone:

- **Airplane mode**: record, close the app, turn airplane mode off. The capture reaches the server without
  opening the app.
- **Kill during upload**: start an upload of a long recording, swipe the app away. Nothing is lost and
  the server has one capture.
- **Kill during recording**: start recording, `adb shell am force-stop com.pixelbrew.koun`. On next
  launch, the recording appears and is uploaded.
- **Locked screen**: start from the tile, lock the phone, talk, then stop from the notification.

Some phones (ColorOS, MIUI…) stop background work more eagerly than Android does: if uploads wait until
the app is opened, allow Koun to run in the background in the battery settings.
