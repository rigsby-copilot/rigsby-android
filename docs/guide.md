# Rigsby Android: the guide

Setting up the phone app, speaking or typing commands, and the commands the server sends the phone.

### Phone (Android 8+, screenshots need Android 11+)

1. Connect the phone by USB (USB debugging on) and run `python3 install.py`.
2. Open **Rigsby Android** → **Open accessibility settings** → enable *Rigsby Android*.
   On Android 13+ a sideloaded app's accessibility toggle may be greyed out as a *restricted setting*:
   open App info → ⋮ → **Allow restricted settings**, then try again.
3. **Start Rigsby**: the first time, enter your email, then the 6-digit code that arrives; Rigsby
   starts once you're signed in and the key stays on the phone. After that **Start Rigsby** /
   **Stop Rigsby** just start and stop it. The screen shows whether it's running, the connection, your
   account and fingerprint (`rigsby-server devices` shows the same one), and how old the memory is and
   when it last synced. It reconnects by itself after network changes, with backoff.


## Commands on the phone: speak or type

Speak to Rigsby on the phone the way you hold Fn on a laptop. Use **Speak a command** in the app, the
**Speak** action on Rigsby's notification, or the **Speak to Rigsby** Quick Settings tile. Rigsby keeps listening, even through pauses, until you tap
**Done** (or **Cancel**), and Android's speech recognizer transcribes what you say. The first time,
allow the microphone. Or use **Type a command** in the app and type it; typed
commands are taken exactly as written, not treated as possibly misheard speech. The text goes to the server, sealed like every command,
and runs like a laptop's push-to-talk. The run shows on your laptops, and the phone tells you how it
ended. If Rigsby needs an answer or an approval during the run, it asks on the phone with a
notification. Reply in it (type, or use the keyboard's microphone), or tap **Approve** / **Decline**. A
laptop gets the question only when the phone is offline. A laptop can also answer questions from runs
it didn't start, on its panel (hold fn and speak, or use the buttons) or in the portal.


## Phone API

The server sends each command down the phone's WebSocket as a sealed envelope plus a path and an id,
`{"id","path","v":1,"ts","nonce","ct"}`, and the phone answers with the sealed response tagged with
the same id (screenshots as a binary frame). The decrypted request/response bodies follow SPECS.md §4
(`request_id`, `success`, `data`, `error`). The protocol is in [rigsby-server's `phone_link.py`](https://github.com/rigsby-copilot/rigsby-server/blob/main/rigsby_server/phone_link.py)
and `app/src/main/java/com/rigsby/operator/server/ServerLink.kt`; the connect handshake in [rigsby-core's `handshake.py`](https://github.com/rigsby-copilot/rigsby-core/blob/main/rigsby_core/handshake.py).

| Command | Body | Notes |
|---|---|---|
| `/device/info` | – | Model, Android version, screen size, accessibility state |
| `/device/lock_state` | – | `locked`, `secure`, `screen_on`, `pattern_saved`, `pattern_paused` |
| `/device/unlock` | – | Draws the saved pattern on the lock screen (one attempt; never returns the pattern) |
| `/screen/capture` | – | Binary: sealed `u32 len ‖ meta JSON ‖ PNG` |
| `/ui/tree` | – | Visible elements with text, ids, bounds, flags (M6 groundwork) |
| `/input/tap` | `x, y, duration_ms?` | Long press via `duration_ms` |
| `/input/swipe` | `from{x,y}, to{x,y}, duration_ms` | |
| `/input/double_tap` | `x, y` | Two taps 100 ms apart, sent as one gesture |
| `/device/lock` | – | Turns the screen off and locks the phone (Android 9+) |
| `/input/back`, `/input/home` | – | |
| `/input/text` | `text, submit?` | Replaces focused field's text; refuses password fields |
| `/app/list` | – | Launchable apps |
| `/app/launch` | `package` | Name → package resolution happens on the server |

Differences from [the specs](https://github.com/rigsby-copilot/.github/blob/main/docs/specs.md) §4: `/device/info` is `POST` (it carries a sealed body), and
`/ui/tree`, `/input/home`, `/input/text` and `/app/list` were added because the use cases need
them (searching requires typing; "open the authenticator" requires finding the app).

The wire crypto is pinned by shared test vectors in
`app/src/test/.../RigsbyCryptoTest.kt` and [rigsby-core's `tests/test_crypto.py`](https://github.com/rigsby-copilot/rigsby-core/blob/main/tests/test_crypto.py).

