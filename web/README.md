# WebTV

A local video server and web dashboard. Android TV playback and phone video sharing live in [`../app/`](../app/README.md).

## Run

Requires Node.js 24+ and npm. From the `web/` folder:

```sh
npm install
npm run build
npm start
```

Open http://localhost:3000. Add an absolute folder path from the computer running the server. The server prints network addresses for other devices on the same home network. The computer must stay awake.

- `npm run dev` builds and starts Node watch mode. Rebuild after frontend edits.
- `npm run check` checks server and UI TypeScript.
- `npm test` runs API, streaming, and library tests.
- `PORT=4000 npm start` changes the port.
- `HOST=127.0.0.1 npm start` restricts access to this computer.
- `DATA_DIR=/absolute/path npm start` changes the SQLite/thumbnail directory.

## Features

Folder registration/removal, automatic rescan on page load/reload, recursive scans, search, sorting, file listing, cached thumbnails when FFmpeg is available, native browser player, byte-range streaming, and shared resume progress. Removing a folder never removes source files. Symlinks are skipped during scans and resolved paths checked before streaming. Repeated scans preserve progress and remove entries for missing files after successful traversal.

Install `ffmpeg` and `ffprobe` on your computer for thumbnails, duration, and resolution. Playback and indexing still work without these tools. Browser codec support varies: unsupported files display a player error. Transcoding, profiles, and pairing are not implemented.

## Layout

- `src/`: Fastify API, SQLite, scanner, media tools, streaming, and phone sharing relay.
- `ui/`: Vite + TypeScript dashboard.
- `data/`: Generated database and thumbnails (ignored by git).
- `../app/`: Android TV client, phone sharing sender and shared Android API/models.

## Phone video sharing

Install WebTV Share on the Android phone and connect it to this computer's LAN address. Choose a local video and keep sharing active. It appears under **Shared from phone** on the TV and browser within five seconds. The phone, computer and viewer must be on the same reachable home network.

The phone supplies only requested byte ranges. The server forwards small chunks with backpressure, without saving a full copy. Seeking uses the same byte-range endpoints as disk playback. A sharing notification provides Stop; closing the activity leaves the foreground service running, while force-stopping the app ends access.

Phone sessions and their progress are temporary, held in memory. A disconnected phone is hidden when detected and can reconnect within 45 seconds; explicit Stop, expiry or server restart removes the session. Sharing again creates a new session. Library folders and SQLite watch history are unaffected.

The source WebSocket and chunk responses require a private session capability. Viewers still use the existing trusted-LAN, unauthenticated library API. The relay limits source reads to 256 KiB, four streams per phone and 15 seconds per read. Original codec compatibility still applies; there is no transcoding or WebRTC.

## Local access

This initial version has no authentication and binds to your local network by default. Use it on a trusted home network; do not port-forward it. Shared watch progress belongs to the library, not separate users. Folder settings change paths on the server computer, even when the dashboard is opened from another device.
