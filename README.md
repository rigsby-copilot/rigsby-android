# Rigsby Android

The phone side of [Rigsby](https://github.com/rigsby-copilot), your laptop and phone co-pilot. One app
does two jobs:

- **Rigsby**: your Rigsby server operates the phone for you, through an accessibility service. It sees
  the screen, taps, types and navigates, and only a server you signed in to can send it commands. You
  can also speak or type commands to Rigsby from the phone, see your memory, jobs and rooms, and share
  the clipboard with your laptops.
- **Atlas: ride recording**: records your rides with GPS in the background and uploads them to your
  [Atlas](https://github.com/rigsby-copilot/rigsby-atlas) server. Atlas learns which roads you know, and
  Rigsby uses it for routes and navigation.

Android 8 or newer (screenshots need Android 11+).

## Install

Download the APK from the [latest release](https://github.com/rigsby-copilot/rigsby-android/releases),
or build it from this checkout and install it on a phone connected by USB (USB debugging on):

```
python3 install.py          # JDK 17+ and the Android SDK; ANDROID_SERIAL picks the phone if several
```

From 0.3.6, releases are signed with one key, so each installs over the last. Moving to 0.3.6 from an older
release, or between a release and your own build, needs an uninstall first, which deletes the app's data
(upload your rides before).

Then, on the phone:

1. **Sign in with email**: enter your Rigsby server's address (the built-in one is filled in; replace it
   with your own server's, e.g. `https://rigsby.example.com`), your email, then the code that arrives.
   Rigsby starts after signing in, and keeps using that server.
2. **Open accessibility settings** and turn on Rigsby.
3. For ride recording: **Atlas: record rides**, set your Atlas server's URL and token, allow location,
   and press Start.

The server filled in at sign-in is the one built in: `RIGSBY_SERVER_URL` from the environment, or from
this repository's `.env`, else the default server. Any other server works: type its address when signing
in. A bare host means `wss://`; plain `http://` / `ws://` are accepted only for this phone's own network
(private addresses, `.local`, `localhost`), since the sign-in code crosses the connection.

## What it can do, and what it sends

- Commands come only from the Rigsby server you signed in to, and every command and reply is sealed with
  this phone's own key. The server can see the screen while a run works, and keeps a log of each run
  with screenshots.
- Your unlock pattern, if you save one, stays on the phone; Rigsby uses it only for apps you allow.
- **WhatsApp alerts on your laptop** (off until you allow notification access): when a message arrives while
  the phone is locked, your laptops are told only that there is one, never the sender or text.
- Atlas sends your GPS fixes only to the Atlas server you typed in, with your token.

More in the [guide](docs/guide.md) and the [design notes](docs/design.md).

## Development

```
./gradlew assembleDebug testDebugUnitTest
```

Packages: `com.rigsby.operator` (the operator: `server/`, `accessibility/`, `input/`, `voice/`, …) and
`com.rigsby.operator.atlas` (ride recording, from the Atlas recorder app). The application ID is
`com.rigsby.android`.

## License

GNU Affero General Public License v3.0 or later ([LICENSE](LICENSE)).
