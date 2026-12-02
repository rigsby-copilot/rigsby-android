# Rigsby Android (formerly Rigsby Operator, now with the Atlas ride recorder)

The phone side of Rigsby: a small Android app (`com.rigsby.operator`) that acts as the Rigsby server's hands and eyes. It dials out to the server over a WebSocket and uses an Accessibility Service to read the UI tree, take screenshots, dispatch gestures, type text and launch apps. The phone makes no decisions: every command comes from the paired Rigsby server and must be encrypted and authenticated with the pairing key.

- **Language:** Kotlin 2.0.21, Android Gradle Plugin 8.7.3, Java 17
- **SDK:** minSdk 26, target and compile SDK 35. Screenshots and the keyboard "submit" action need API 30+.
- **Dependencies:** `com.squareup.okhttp3:okhttp:4.12.0` (WebSocket client); `junit:4.13.2` for tests
- **UI:** plain Android views built in code (no XML layouts, Compose or AndroidX UI)

## Directory layout

```
android/
├── build.gradle.kts            # plugin versions (apply false)
├── settings.gradle.kts         # repos, rootProject "rigsby-operator", :app
├── gradle.properties           # JVM args, AndroidX, non-transitive R
├── gradlew, gradlew.bat, gradle/wrapper/   # Gradle wrapper
└── app/
    ├── build.gradle.kts
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── res/values/strings.xml
        │   ├── res/xml/accessibility_service_config.xml
        │   └── java/com/rigsby/operator/
        │       ├── BuildConfigValues.kt
        │       ├── MainActivity.kt
        │       ├── accessibility/  RigsbyAccessibilityService.kt, UiTreeDumper.kt
        │       ├── apps/           AppLauncher.kt
        │       ├── device/         DeviceInfo.kt, LockState.kt
        │       ├── input/          InputController.kt, LockScreenUnlocker.kt
        │       ├── models/         ApiModels.kt
        │       ├── screenshot/     ScreenCapturer.kt
        │       ├── security/       PairingStore.kt, RigsbyCrypto.kt, UnlockPatternStore.kt
        │       ├── server/         CommandHandler.kt, OperatorLog.kt, OperatorService.kt, ServerConfig.kt,
        │       │                   ServerLink.kt, ServerProtocol.kt
        │       └── ui/             PatternSetupActivity.kt, PatternView.kt
        └── test/java/com/rigsby/operator/
            ├── security/RigsbyCryptoTest.kt
            └── server/ServerProtocolTest.kt
```

## How a command is handled

1. `OperatorService` (a foreground service) starts `ServerLink` and holds a low-latency Wi-Fi lock.
2. `ServerLink` dials `<server URL>/ws/phone` with OkHttp. The server sends a random challenge; the phone answers `{"type":"hello","role":"phone","key_id","proof","version"}` with an HMAC under the pairing key, and checks the server's `welcome` proof the same way. Nothing else is accepted before that.
3. Each command arrives as a text frame `{"id","path","v":1,"ts","nonce","ct"}`. `ServerLink` queues it on a single thread, so commands run one at a time and in order.
4. `CommandHandler.handle` opens the envelope with AES-GCM, using AAD bound to the path and timestamp. `ReplayGuard` rejects stale timestamps and repeated nonces, and the route runs.
5. The reply is sealed and bound to the request's nonce: `{"id","v","nonce","ct"}` for JSON, or a binary frame `u16 id_len || id || nonce || ct` for screenshots. Commands that can't be authenticated get a plain `{"id","error":{"code","message"}}`.
6. OkHttp pings every 25 s. On any failure `ServerLink` reconnects with backoff (1 s … 60 s; a minute after a refusal, close code 4003), and at once when a network becomes available. A newer connection replaces the old one on the server.

### Endpoints

| Method / path | Handler | Notes |
|---|---|---|
| `GET /health` | inline | Unauthenticated: `{service, version, paired}`. |
| `POST /device/info` | `DeviceInfo.collect` | Device model, Android version, screen size, accessibility status, battery. |
| `POST /device/lock_state` | `LockState.collect` | Locked, secure, screen on, pattern saved/paused, app prompt and whether it's allowed, recent apps. |
| `POST /device/unlock` | `LockScreenUnlocker` | `target`: `lock_screen` (default) or `app_prompt`. |
| `POST /screen/capture` | `ScreenCapturer.capture` | Binary PNG response. |
| `POST /ui/tree` | `UiTreeDumper.dump` | Flattened list of elements. |
| `POST /input/tap` | `InputController.tap` | `x`, `y`, optional `duration_ms` (default 60). |
| `POST /input/swipe` | `InputController.swipe` | `from{x,y}`, `to{x,y}`, `duration_ms` (default 400). |
| `POST /input/back`, `/input/home` | `InputController` | Global system actions. |
| `POST /input/text` | `InputController.typeText` | `text`, `submit`. |
| `POST /app/list` | `AppLauncher.list` | Launcher apps sorted by label. |
| `POST /app/launch` | `AppLauncher.launch` | `package`. |

---

## Build and config files

### `build.gradle.kts` (root)
Declares the Android application plugin 8.7.3 and Kotlin Android 2.0.21 with `apply false`.

### `settings.gradle.kts`
Plugin and dependency repositories (google, mavenCentral, and gradlePluginPortal for plugins). Sets `FAIL_ON_PROJECT_REPOS`, names the root project `rigsby-operator` and includes `:app`.

### `gradle.properties`
`-Xmx2g`, AndroidX, non-transitive R classes, official Kotlin code style.

### `gradlew`, `gradlew.bat`, `gradle/wrapper/*`
The standard Gradle wrapper.

### `app/build.gradle.kts`
Namespace and applicationId `com.rigsby.operator`, compile and target SDK 35, min SDK 26, version 0.2.0 (code 2), minification off, Java/Kotlin 17. Depends on OkHttp and JUnit.

### `app/src/main/AndroidManifest.xml`
- Permissions: `INTERNET`, `ACCESS_WIFI_STATE`, `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`. No location permissions: GPS recording lives in the separate Atlas app.
- A `<queries>` entry for MAIN/LAUNCHER intents, so apps can be listed and launched under Android 11+ package visibility rules.
- `allowBackup=false`, theme `Theme.Material.Light.NoActionBar`.
- Components: `MainActivity` (launcher), `ui.PatternSetupActivity` (not exported, excluded from recents), `server.OperatorService` (foreground service type `specialUse`, described as "Local-network control server…"), and `accessibility.RigsbyAccessibilityService` (requires `BIND_ACCESSIBILITY_SERVICE`).

### `res/values/strings.xml`
The app name, the accessibility label and a description that tells the user only the paired Rigsby server can send commands.

### `res/xml/accessibility_service_config.xml`
Listens to `typeWindowStateChanged` events. Flags: `flagDefault | flagReportViewIds | flagRetrieveInteractiveWindows`. Enables `canPerformGestures`, `canRetrieveWindowContent` and `canTakeScreenshot`. Notification timeout 100 ms.

---

## Kotlin source (`com.rigsby.operator`)

### `BuildConfigValues.kt`
Constants: `VERSION = "0.2.0"` (sent in the connect `hello`).

### `MainActivity.kt`
The status and control screen, built in code inside a `ScrollView` that respects window insets (needed for edge-to-edge on Android 15).
- Asks for `POST_NOTIFICATIONS` on Android 13+.
- Status: accessibility, the server connection ("connected to …", "connecting", "not connected (why); retrying", or what to set up), pairing fingerprint, unlock pattern, time since the last command.
- Buttons: **Open accessibility settings**, **Start/Stop Rigsby** (signs in first when there is no key, and starts Rigsby once signed in), **Sign in with email** / **Sign out** (one button; sign-in asks for the email, runs `Enrollment` on a background thread, asks for the emailed code in a dialog, again with the error after a wrong code, then saves the key and reconnects the link), **Set unlock pattern** (opens `PatternSetupActivity`), and **Clear unlock pattern**. Sign out stops Rigsby and deletes the key.
- `refresh()` runs every second while the screen is visible: whether Rigsby runs (and for how long), the connection, account and fingerprint, memory (`MemoryReplica.summary()`: notes, last change, last sync, read every 5 s off the main thread), accessibility, unlock pattern, time since the last command, and the `OperatorLog` entries.
- `localIpv4()` returns the first non-loopback IPv4 address, preferring `wlan*` interfaces.

### `accessibility/RigsbyAccessibilityService.kt`
The accessibility service. It has no logic of its own; other classes reach it through the static `instance`.
- `onServiceConnected()` sets `instance`. `onUnbind()` and `onDestroy()` clear it only if it is still the current instance (this avoids a race when the service rebinds).
- `onAccessibilityEvent()`: on window-state changes (ignoring System UI), it records the foreground package when the event is a real Activity or an application window.
- Companion object: a list of the 5 most recent foreground apps (`recentForegroundApp(excluding)` and `recentForegroundApps()`) used to tell which app an unlock prompt belongs to, `require()` (throws `accessibility_disabled` if the service isn't running) and `isEnabledInSettings()`.

### `accessibility/UiTreeDumper.kt`
Flattens the active window's node tree. It keeps up to 500 nodes, to a depth of 80, visible elements only, and only "meaningful" nodes (those with text or a description, or that are clickable, long-clickable, editable, scrollable or checkable).
- Each node includes `index`, short `class`, `bounds` [l, t, r, b], and when present `text`, `desc`, `hint` (300 characters max), `resource_id` and the flags `clickable`, `long_clickable`, `editable`, `scrollable`, `checked`, `focused`, `selected`, `password` and `enabled:false`.
- Returns `{package, nodes, truncated, timestamp_ms}`.

### `apps/AppLauncher.kt`
- `list()` queries MAIN/LAUNCHER activities, removes duplicate packages and sorts by label.
- `launch(context, launcher, pkg)` uses `getLaunchIntentForPackage` with `NEW_TASK | RESET_TASK_IF_NEEDED`. Starting from the accessibility service's context allows launching while the app is in the background. Errors: `app_not_found`, `launch_failed`.

### `device/DeviceInfo.kt`
- `screenSize()` returns the real pixel size of the default display in its current rotation (the coordinate space for gestures), its density and its rotation in degrees.
- `collect()` returns manufacturer, model, Android version, SDK level, operator version, screen, `accessibility_connected`, `screenshot_supported` and `text_submit_supported` (both API ≥ 30), battery percentage and a timestamp.

### `device/LockState.kt`
`collect()` returns `locked` and `secure` (KeyguardManager), `screen_on` (PowerManager), `pattern_saved`, `pattern_paused`, `app_prompt` (from `LockScreenUnlocker.appUnderPrompt()`), `app_prompt_allowed` and `recent_apps`.

### `input/InputController.kt`
Input primitives in physical screen pixels.
- `tap(x, y, durationMs=60)`, `swipe(...)` and `drawPath(points, durationMs)` (one continuous stroke, used to draw patterns). Each builds a `GestureDescription`, dispatches it and waits for the completion callback (duration + 3 s timeout).
- Validation: points must be on screen and durations must be 1–10,000 ms (`MAX_GESTURE_MS`).
- `back()` and `home()` use `performGlobalAction`.
- `typeText(text, submit)` finds the focused input and refuses password fields (`password_field`) and non-editable fields. It uses `ACTION_SET_TEXT`, and if `submit` is set, `ACTION_IME_ENTER` (API 30+).
- Error codes: `invalid_coordinates`, `invalid_duration`, `gesture_rejected`, `gesture_timeout`, `gesture_cancelled`, `no_focused_input`, `type_failed`, `submit_failed`, `unsupported`, `action_failed`.

### `alerts/WhatsAppAlertService.kt`
A notification listener, off until the user allows notification access. For a new, not silenced WhatsApp message while the phone is locked or its screen is off, it sends the server the nudge `whatsapp_message`, with no content. `MessageFilter` takes chats by their MessagingStyle (WhatsApp gives them no category) and skips group summaries and calls. `MessageGate` drops re-posted notifications and sends at most one nudge per 30 s. `POST /input/notifications` opens the notification shade.

### `input/LockScreenUnlocker.kt`
Draws the saved pattern in only two places, with one attempt per call. A failure pauses replay so the phone's attempt limit can't be used up.
- `unlockLockScreen()` acquires a wake lock and looks for the pattern grid. If the clock screen hides it, it swipes up first. It draws the pattern and waits up to 3 s for the keyguard to clear. Errors: `pattern_view_not_found` (for example if the lock is a PIN), `unlock_failed` (which pauses replay).
- `unlockAppPrompt()` requires the phone to be unlocked, a prompt to be showing, (any app: each use is approved on the laptop, with the user's fingerprint where the laptop has a reader). If it's a biometric prompt, it taps "Use pattern" (`button_use_credential`, or a label matching `use … pattern|pin|password|screen lock`). Right before drawing it checks again that the app under the prompt hasn't changed (`prompt_changed`).
- `waitForSteadyGrid()` runs before either draws: the grid's bounds, window and focus must stay unchanged for 600 ms (`SteadyState`, up to 5 s). A new prompt's grid is readable before its window takes touches, and a gesture started then goes to the window behind it. If it never settles, nothing is drawn and replay isn't paused (`pattern_view_not_found`).
- `appUnderPrompt()` uses the most recent foreground app other than the prompt's host (System UI or a vendor biometric app). If there isn't one, it falls back to the top application window.
- `findPatternNode()` searches all window roots for resource ids `lockpattern*`, `lock_pattern*` or `pattern_view`, or for classes ending in `LockPatternView` or `PatternView`.
- `drawPattern()` maps dots 0–8 onto a 3×3 grid in the centred square of the view, at 250 ms per dot (minimum 800 ms).

### `models/ApiModels.kt`
- `ApiException(code, message)` is a command failure, reported as `success:false`.
- `RouteResult` is either `Json(data)` or `Binary(meta, bytes)`.
- `Responses.envelope(requestId, data, error)`.
- JSON helpers that throw `invalid_request`: `requireInt`, `requireLong`, `requireString`, `requireObject`.

### `screenshot/ScreenCapturer.kt`
`capture()` uses `AccessibilityService.takeScreenshot` (API 30+) on a single-thread executor. It copies the hardware buffer into an ARGB_8888 bitmap, saves it as PNG and returns `RouteResult.Binary` with `{format, width, height, timestamp_ms}`.
- If capture is rate-limited (`ERROR_INTERVAL_TOO_SHORT`), it retries up to 3 times, 400 ms apart. `ERROR_SECURE_WINDOW` becomes `secure_window`. Other errors: `screenshot_failed`, `screenshot_timeout` (10 s), `unsupported`.

### `security/RigsbyCrypto.kt`
Pure-JVM wire crypto that matches `core/rigsby_core/crypto.py`, including the connect proofs (`helloProof`, `welcomeProof`: HMAC-SHA256 over role and challenge).
- `generatePairingCode()` creates 12 Crockford base32 characters shown as `XXXX-XXXX-XXXX`. `normalizeCode()` maps O→0 and I/L→1.
- `deriveKey()` uses PBKDF2WithHmacSHA256 with 200k iterations and salt `rigsby-pairing-v1`, producing 256 bits. `keyId()` is the first 4 bytes of SHA-256, as hex.
- `seal()` and `open()` use AES/GCM/NoPadding with a 128-bit tag. Helpers: `newNonce`, `requestAad`, `responseAad`, `binaryResponseAad`, `b64`, `unb64`.
- `ReplayGuard(windowMs=120_000)` rejects requests whose timestamp is outside the window or whose nonce was already seen. It forgets entries older than 2× the window.

### `security/PairingStore.kt`
A singleton that keeps the shared key and the signed-in email in SharedPreferences (`rigsby_pairing`) with an in-memory copy. `save(key, email)` after signing in; signing in again replaces the key (and the server replaces the phone's old one). `unpair()` signs out, `isPaired()`, `keyId()`, `email()`.

### `security/EnrollCrypto.kt`
The device side of signing in (`rigsby_core/enroll.py`), pure JVM: P-256 key pairs and their uncompressed encoding, ECDH, HKDF-SHA256, the key bound to the email, the code and both public keys, and the `confirm` proofs. `EnrollCryptoTest` checks the vectors shared with `core/tests/test_enroll.py`.

### `memory/MemoryReplica.kt`
The phone's copy of Rigsby's memory: a bare git repository (JGit 5.13) in the app's files directory, holding `memory.md` on branch `main`. The server syncs it like a laptop's repo, through the sealed commands `/memory/state` (head and commits), `/memory/bundle {exclude}` (a bundle of what a peer lacks), `/memory/apply {bundle}` and `/memory/read`. The phone never edits the memory and never merges: it fast-forwards, and reports history that diverged from it as `deferred` so a laptop merges it instead. It lets a new or long-offline laptop recover the whole history when no other laptop is online. `MemoryReplicaTest` checks it against bundles from the real `git` CLI, both ways.

### `voice/PhoneVoice.kt`, `voice/VoiceCommandActivity.kt`, `voice/VoiceTileService.kt`
Push-to-talk on the phone.

- **Starting it:** **Speak a command** in the app, the notification's **Speak** action, or the **Speak to Rigsby** Quick Settings tile. Each opens `VoiceCommandActivity`, an invisible activity.
- **Transcribing:** the activity runs Android's `SpeechRecognizer` in a small panel and keeps listening (starting a new session after each pause) until you tap **Done**, then sends everything it heard. It asks for the microphone permission once; if that is refused it falls back to the system recognizer screen (`RecognizerIntent`), which stops by itself when you stop speaking.
- **Sending:** `PhoneVoice.send` keeps the transcript and nudges the server with a `voice` event. The server fetches the transcript with `/voice/outbox` and runs it like a laptop's voice command.
- **Answers:** `/voice/started` (or why it didn't start) and `/voice/finished` show as toasts and in the activity log.
- **Questions (`PhoneQuestions.kt`, `AnswerReceiver`):** a run started on the phone asks there. `/ui/ask` posts a notification on the high-importance "Rigsby questions" channel. A question has an inline reply box (`RemoteInput`) and Skip; an approval has Approve and Decline. The answer is kept for the server, the phone nudges `answer`, and the server collects it with `/ui/answer`. `/ui/ask_done` removes an unanswered one.

### `jobs/PhoneJobs.kt`
Claude Code jobs run on laptops, and the phone keeps none.

- **View jobs** (read-only, like View memory) nudges the server with a `jobs` event. The server answers with `/jobs/state {jobs, laptops}`, covering every laptop online.
- The view lists which laptops take jobs, then scheduled and running jobs, then finished ones.
- `/jobs/changed` updates the list while the view is open, and shows a toast and a log line when a job ends.
- Starting or cancelling a job is a voice command.

### `server/Enrollment.kt`
Runs `/ws/enroll` over OkHttp on a background thread: sends `start`, waits for `code_sent`, asks the UI for the code, sends `verify` proofs until the server answers `enrolled` (checking the server's proof) or ends the sign-in.

### `security/UnlockPatternStore.kt`
A singleton that stores the lock-screen pattern, encrypted with a non-exportable Android Keystore AES-256-GCM key (alias `rigsby_unlock_pattern`). No endpoint ever returns the pattern.
- `save(dots)` (validated with `isValid`: 4–9 distinct dots in 0–8, which also clears the pause), `load()`, `clear()` (also deletes the key), `isSaved()`, `isPaused()` and `pause()`.
- The pattern may go to the lock screen and to any app's unlock prompt; there is no per-app list (an old one is deleted on Clear). Every use needs the user's approval on the laptop, with their fingerprint where the laptop has a reader.

### `server/OperatorLog.kt`
An in-memory log of up to 40 timestamped entries shown in `MainActivity`, plus `lastRequestAtMs` (`markRequest()`).

### `server/CommandHandler.kt`
Opens a sealed command, routes it, seals the reply (see "How a command is handled" and the command table). Transport-independent.

### `server/ServerLink.kt`
The OkHttp WebSocket client: handshake, single-threaded command queue, reconnect with backoff, network callback. Its `state` (`NOT_SET_UP`, `CONNECTING`, `CONNECTED`, `WAITING`) and `detail` are shown on the screen.

### `server/ServerProtocol.kt`
Pure helpers, unit-tested on the JVM: `normalizeUrl` (`https://` → `wss://`, bare `host:port` → `ws://`), `binaryFrame(id, sealed)`, `backoffMs`.

### `server/ServerConfig.kt`
The server URL, fixed at build time: `BuildConfig.SERVER_URL` from `RIGSBY_SERVER_URL` (environment, else the repository's `.env`, else `https://server.rigsby.rahulbaradol.in`; see `app/build.gradle.kts`).

### `server/OperatorService.kt`
A foreground service with a low-importance notification ("Rigsby operator is running", with Open and Stop actions; `specialUse` type on API 34+).
- `onStartCommand` starts `ServerLink` (exposed as `OperatorService.link`, so the screen can ask it to reconnect) and takes a Wi-Fi lock (`FULL_LOW_LATENCY` on Q+, otherwise `FULL_HIGH_PERF`). It returns `START_STICKY` and stops itself when it receives `ACTION_STOP`.
- `onDestroy` stops the server and releases the lock.
- Companion: a `running` flag and `start(context)` / `stop(context)`.

### `ui/PatternSetupActivity.kt`
Records the unlock pattern: the user draws it twice and both must match before it is saved to `UnlockPatternStore`. It sets `FLAG_SECURE` so the pattern stays out of screenshots (including Rigsby's) and the recents preview. A "Show pattern while drawing" checkbox is off by default.

### `ui/PatternView.kt`
A custom 3×3 pattern pad with dots numbered 0–8 row by row. Like Android's own pad, passing over an unused dot between two selected dots selects it too. It is invisible by default (dots only, no lines or highlights) and vibrates on each dot. `onComplete(dots)` fires when the finger lifts.


## Tests

### `app/src/test/.../security/RigsbyCryptoTest.kt`
JUnit tests that share their test vectors with `core/tests/test_crypto.py`. They check that key derivation and fingerprint match the laptop, that code normalisation works, that sealing produces the same ciphertext and can open the laptop's ciphertext, that the wrong endpoint in the AAD is rejected, that generated codes round-trip, that the connect proofs match the server's vectors, and that `ReplayGuard` rejects repeated nonces and stale timestamps.

### `app/src/test/.../server/ServerProtocolTest.kt`
Server URL normalisation, the binary frame layout (matches `phone_link.py`), and backoff.
