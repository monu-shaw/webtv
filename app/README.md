# WebTV for Android TV and phone sharing

Native Kotlin app using Compose for TV and Media3 ExoPlayer. Android 6.0+ (API 23).

- `tv/`: TV launcher, server setup, library/folder browsing, continue watching, remote controls and playback.
- `phone/`: Compose phone sender (Android 8.0+, API 26), document picker and foreground sharing service.
- `core/`: shared API, library models, phone relay protocol and LAN address validation.
- Phone library browsing/playback, discovery, pairing, WebRTC, transcoding and external subtitles are not implemented.

## Build

Open this directory in Android Studio, or use Java 17+ and Android SDK 36:

```sh
./gradlew :tv:assembleDebug :phone:assembleDebug :core:testDebugUnitTest
```

Set `ANDROID_HOME` to your SDK or set `sdk.dir` in an untracked `local.properties`.
On this computer, `./build.sh` also picks up the local JDK/Gradle in `.tools/` and runs build, unit tests and lint.
APKs: `tv/build/outputs/apk/debug/tv-debug.apk` and `phone/build/outputs/apk/debug/phone-debug.apk`.
Local tools in `.tools/`, Gradle caches, build outputs and `local.properties` are ignored by Git.

```sh
../platform-tools/adb connect TV_IP:5555
../platform-tools/adb -s TV_IP:5555 install -r tv/build/outputs/apk/debug/tv-debug.apk
../platform-tools/adb -s TV_IP:5555 shell am start -n com.webtv.app/.MainActivity
```

## Use

Start the web server from `../web/`. On TV, enter the computer's current private LAN IPv4 and port, for example `192.168.1.10:3000`. Add/remove media folders using the web dashboard. Connecting or reopening the TV library automatically rescans folders and refreshes the list; **Refresh** also rescans. The last successfully connected server is remembered.

Use the D-pad to browse and **OK** to play. During playback: **OK** toggles pause/play, **left/right** seek 10 seconds, **up/down** show controls, and **Back** returns to the library. Media play/pause and seek keys are supported. Leaving the app pauses playback. Progress is saved every 10 seconds, on pause, on completion, and when leaving playback, using the same shared history as the web client. A failed save displays a warning; pending saves are not durable across process termination.

Direct playback depends on the TV's codecs. Unsupported files show a retry message. Keep the computer awake and connected.

## Share from the phone

1. Install the phone APK and open **WebTV Share**.
2. Connect to the computer's LAN address. The computer must run the updated server with phone sharing support.
3. Tap **Choose video & share**, allow notifications if requested, and select a local video with the system picker.
4. On TV or in the browser, open **Shared from phone**. The video appears automatically within five seconds.
5. Play/seek normally. Use **Stop sharing** in the phone app or notification when finished.

All three devices must be on a reachable home network. Selecting a file grants access to that document only; the app does not request full gallery access. Only seekable local videos with a known size are supported. Closing the phone activity leaves its foreground service sharing; force-stop, process death or Stop ends sharing. OEM battery/network restrictions can interrupt background use.

The original stays read-only on the phone. The server asks for byte ranges over a WebSocket, and the phone returns chunks of at most 256 KiB over HTTP. The server relays with backpressure and creates no permanent video copy. TV codec support still applies.

Phone sessions and resume progress are temporary. A dropped connection hides the video while the phone reconnects; its session survives for 45 seconds. Explicit Stop, expiry or server restart removes it. Sharing again starts a new session. Computer-library watch history remains in SQLite and is unchanged by phone sharing.

## LAN access

The existing server uses HTTP and has no authentication. The app accepts only explicit private IPv4 addresses in `10/8`, `172.16/12`, or `192.168/16`; public addresses and hostnames are rejected. HTTP is permitted in the app's network security configuration because user-selected LAN hosts cannot be enumerated there. API, image and playback clients disable redirects, and HTTPS retains normal system certificate validation. Use only a trusted home network.

## Checks

`./build.sh` checks both APKs, shared unit tests and lint. Tests cover the API contract, address restrictions, redirect policy, capability headers and bounded random reads at offsets beyond 2 GB. Server tests in `../web/` cover relay ranges, HEAD, timeouts, cancellation and reconnection.

The instrumented journey requires a disposable server/database with a playable video. It exercises setup, initial card focus, remote playback/seek/pause, shared progress and focus restoration:

```sh
ANDROID_SERIAL=TV_IP:5555 ./gradlew :tv:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.testServer=http://COMPUTER_LAN_IP:3001
```

Do not point this test at personal watch history. The server address preference is restored after the test.

`PhoneShareJourneyTest` generates its own silent AVC video in a debug-only private FileProvider, starts the actual sharing service, compares streamed ranges with the file, checks progress and stops sharing. It never reads gallery media. Supply the disposable server using `testServer`; `waitForTv=true` holds the source for the TV journey. The TV journey supports `skipSetup=true`, `restoreServer=...` and `completionMarker=true` for coordinated two-device testing.
