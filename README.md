# WebTV

WebTV streams videos from a computer to web browsers and Android TV over a local network. The Android phone app can share a selected video without copying it to the server.

## Web

Requires Node.js 24+ and npm. From `web/`:

```sh
npm install
npm run build
npm start
```

Open `http://localhost:3000`. See the [web guide](web/README.md) for configuration and tests.

## Android

The Android TV app browses and plays the library; the phone app shares local videos. Build from `app/` with Java 17+ and Android SDK 36:

```sh
./build.sh
```

See the [Android guide](app/README.md) for setup and usage.

## Network

The server has no authentication. Use it only on a trusted local network; do not expose it publicly. Keep the computer awake and the server running during playback.
