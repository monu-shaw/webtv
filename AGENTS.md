# WebTV agent guide

## Product and agreed scope

WebTV is a home media server: play videos stored on the user's computer from a web browser or Android TV on the same LAN. The Android phone app can share one selected local video through the server without storing a full copy there. Keep the computer awake and the server running during playback.

- Build and maintain the web version first.
- The user has requested Android TV and phone video sharing under `app/`. Maintain both clients there.
- The Android plan is one project supporting TV and phone, with shared playback/data logic and device-appropriate interfaces. TV UI has priority.
- Keep the architecture small: one Node.js server, SQLite, and existing media folders. Cloud hosting, subscriptions, DRM, and microservices are outside the current scope.
- The user prefers concise replies and practical changes inside this project.

## Repository layout

`web/` is the standalone root for the entire web version. Keep its npm manifest, lockfile, dependencies, build configuration, source, tests, generated data, and documentation inside it. Do not reintroduce a repository-root npm workspace.

```text
web/
  src/
    app.ts          Fastify setup, API routes, streaming, static UI serving
    server.ts       Startup, environment configuration, LAN address logging
    db.ts           Built-in node:sqlite database, schema, queries
    scanner.ts      Recursive video discovery and sequential media processing
    media.ts        Optional ffprobe metadata and FFmpeg thumbnails
    paths.ts        Path containment and byte-range parsing
    types.ts        Shared UI/API types
  ui/               HTML, CSS, TypeScript dashboard built with Vite
  test/             API, streaming, path, and library tests
  data/             Runtime SQLite database and thumbnails; gitignored
  dist/             Compiled server and UI; gitignored
app/                Standalone Android Gradle project: tv/, phone/ and core/
```

## Run and verify

Use Node.js 24+ and npm. Run these commands inside `web/`:

```sh
npm install           # Use npm ci for a clean installation from the lockfile
npm run check         # Strict server and UI TypeScript checks
npm run build         # Compile server and build dashboard
npm test              # Existing API and streaming tests
npm start             # Start compiled server
```

`npm run dev` builds once and starts Node watch mode; frontend edits still require a rebuild. The server serves built UI files, so rebuild before checking UI changes. Use checks appropriate to the change; documentation-only edits do not need app tests.

- Default: `http://localhost:3000`, listening on `0.0.0.0` for LAN clients.
- Environment: `PORT`, `HOST`, and `DATA_DIR`; see `web/.env.example`. The example file is documentation, not automatically loaded.
- Determine the computer's current LAN IP rather than hardcoding earlier addresses.
- Check `/api/health` before starting another server to avoid port conflicts.
- FFmpeg/ffprobe are optional external executables. Missing tools must not prevent basic indexing or direct playback. Do not assume they are installed.

## Existing behavior and API

The dashboard supports adding/removing library roots, file cards, search, sort, rescan status, native browser playback, and continue watching. Folder paths refer to the server computer, even when entered from a phone.

| Endpoint | Purpose |
| --- | --- |
| `GET /api/health` | Server health |
| `GET/POST /api/folders` | List/register library roots; registration starts scanning |
| `DELETE /api/folders/:id` | Remove library records, never source files |
| `GET /api/videos` | List/search/filter, with offset/limit pagination |
| `GET /api/videos/:id` | Video metadata |
| `GET/HEAD /api/videos/:id/stream` | Original-file streaming with byte ranges |
| `GET /api/videos/:id/thumbnail` | Cached thumbnail, or 404 when unavailable |
| `PUT /api/progress/:id` | Save position in seconds and completion state |
| `GET /api/continue-watching` | Incomplete videos with saved progress |
| `POST /api/library/scans` | Start a background scan |
| `GET /api/library/scans/current` | Current in-memory scan status |
| `GET/POST /api/phone-shares` | Online shared videos / register source metadata |
| `GET /api/phone-shares/:id/source` (WebSocket) | Capability-authenticated phone control connection |
| `POST /api/phone-shares/:id/chunks/:requestId` | Capability-authenticated response to one requested byte range |
| `DELETE /api/phone-shares/:id` | Capability-authenticated stop sharing |

SQLite tables are `folders`, `videos`, and `progress`. Scan state currently resets on server restart. Watch history is shared across clients, with no user profiles. Video IDs derive from absolute paths, so moving files changes their IDs. Scanning is triggered by adding a folder, loading/reloading the web dashboard, connecting/opening the TV library, or manual refresh. Clients wait for scan completion before loading updated results. Concurrent requests join the existing server scan; there is no filesystem watcher.

## Data and implementation rules

- Original videos stay in user-selected folders (for example `/home/monu/Videos`). Do not copy them into the repository or delete/move them during library maintenance.
- Preserve `web/data/`, watch progress, and configured folders during changes. Never commit runtime databases, thumbnails, dependencies, or build outputs.
- Keep source videos read-only. Folder removal deletes index/progress records, not media.
- Retain server-side ID-to-path lookup, real-path containment checks, symlink protections, request validation, and parameterized SQL.
- Stream from disk without buffering whole videos in memory. Preserve normal GET, HEAD, valid `206` ranges, and invalid-range `416` behavior.
- Run FFmpeg/ffprobe as bounded subprocesses with argument arrays and timeouts. Keep scanning and media processing from overwhelming the host.
- Maintain one shared `/api` contract for browser, Android TV, and Android phone clients. Coordinate API changes with `src/types.ts` and UI callers.
- This is currently an unauthenticated trusted-LAN service. Origin checking is not authentication. Do not expose it publicly or add port forwarding as part of routine development.
- Direct playback depends on client codec support. Transcoding, remuxing, uploads, external subtitle delivery, pairing/authentication, and profiles are not implemented.

## Android TV implementation

- `app/tv/` contains the Kotlin/Compose for TV launcher, configurable server connection, folder/library browsing, continue watching and Media3 direct playback.
- `app/core/` contains shared models, API access, the phone source protocol and private LAN address validation.
- Build from `app/` with Java 17+, Android SDK 36 and `./gradlew :tv:assembleDebug :core:testDebugUnitTest`. Run `:tv:lintDebug` for static checks.
- Keep `.tools/`, `.gradle/`, `local.properties` and module build outputs untracked. Root `platform-tools/` is also local-only.
- HTTP is deliberately permitted for configurable private IPv4 LAN servers; the client rejects public/hostname addresses, disables redirects for API/artwork/playback, and retains system HTTPS trust.
- Remote playback controls: OK play/pause, left/right seek 10s, up/down show controls, Back returns to library. Progress uses the existing shared server contract.

## Android phone sharing

- `app/phone/` is the Compose phone sender (API 26+): connect to a private LAN server, select a local video with the system document picker, share, and stop from the app or foreground notification.
- The server requests ranges over a capability-authenticated WebSocket; the phone answers with bounded HTTP chunk responses. Existing GET/HEAD/range streaming endpoints relay those bytes with backpressure. No whole-video buffer or disk copy is created.
- Only the selected content URI is read. Sharing requires a seekable descriptor and known size. Cloud/pipe-only documents are rejected. Original files remain read-only.
- A connected-device foreground service and bounded, renewed partial wake lock keep the selected source available while the app is backgrounded. Do not auto-start sharing on boot or after process death.
- Source capabilities never appear in video listings. They are session ownership tokens, not general server authentication. Keep the entire service on a trusted LAN.
- Active phone shares appear in the existing video/continue-watching APIs with `source: 'phone'`, `folderId: 'phone-shares'` and `sharedBy`. TV and browser expose Shared from phone and poll the lightweight source list every five seconds while browsing.
- Phone metadata and progress are in memory, separate from SQLite. Disconnected sources are hidden immediately when detected, with a 45-second reconnect grace period. Stop/expiry/server restart removes the session and its progress; re-sharing creates a new ID.
- Relay limits: 256 KiB per read, four streams per source, 15-second read timeout, 32 registered sources. Heartbeats detect stale sockets. Cancelled viewers must release pending reads and stream slots.
- Build/check: from `app/`, run `./build.sh` (both APKs, shared unit tests and lint). Phone output: `phone/build/outputs/apk/debug/phone-debug.apk`; TV output: `tv/build/outputs/apk/debug/tv-debug.apk`.
- Device tests use generated silent footage, private test files and a disposable server database. Never use personal watch history for automation.

## Future Android scope — remaining plans

- Kotlin, Jetpack Media3 ExoPlayer, Compose for TV, and Jetpack Compose for phone.
- Share API access, library models, player/session logic, subtitles/audio selection, and progress synchronization where appropriate.
- TV-first flow: connect to the computer → browse library → play → resume.
- TV controls must work with a remote/D-pad, predictable focus, clear focus highlights, readable text, and large targets. Phone UI uses touch layouts and controls.
- Start with a configurable server address and direct playback over the existing API. Discovery, pairing, richer subtitle/audio features, and transcoding are later work requiring implementation decisions.
- Plan Android LAN/network configuration deliberately; do not broadly relax network security by default.

## Other ideas discussed

WebRTC, direct peer-to-peer transport and live re-encoding remain unimplemented. The approved phone sharing implementation uses an original-file server relay. Broader phone library/playback UI, discovery, pairing and transcoding remain future work.

Update this guide when architecture, commands, implemented features, or agreed scope changes. Clearly distinguish working features from plans.
