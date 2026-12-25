@~/.agents/instructions/agents.md
@./README.md
@./memory.md
@../server/AGENTS.md

- Red-green: write the failing test first, then the minimum code. Unit and
  end-to-end tests are both first class. Judge coverage by the defects
  caught at seams: the API boundary, device capability parsing, downloads
  against a real server.
- Comments explain intent, invariants and side effects of non-obvious code.
  Never what the code does, never history or rationale.
- No Markdown beyond `README.md`, `AGENTS.md`, `memory.md` and
  `docs/manual-checks.md`. No ADRs, no decision logs.
- Never edit `openapi.yaml` (`make spec` replaces it whole) or
  `api/src/main/kotlin` (`make generate` regenerates it). `API_VERSION` in
  `BuildConfig` is the spec's `info.version`, the server release the app is
  built and tested against; the app may assume that release's API.
- `ActionQueue.REPLAY_VERSION` is the `apiVersion` every queued batch
  carries: the oldest server release that replays each request the app
  queues as the app records it, so a server from it to the spec's version
  takes the queue. `ReplayVersionTest` hashes those requests from the spec
  and compares `ActionQueue.REPLAY_FINGERPRINT`. When it fails, a queued
  request changed or the app queues another operation: set `REPLAY_VERSION`
  to the spec's version and `REPLAY_FINGERPRINT` to the hash it prints.
  Nothing else changes either; `make spec` leaves both alone.
- A server release that changes the sync schema, `fixtures/watch-step.json`
  or `fixtures/possessive.json` needs `scripts/replica-schema.sh` run after
  `make spec`: it rewrites `kit/ReplicaShipped.kt`,
  `app/src/test/resources/replica/`, `app/src/test/resources/watch-step.json`
  and `app/src/test/resources/possessive.json`, which are never edited by
  hand. Stale, `make test-e2e` fails on the drift.
- The app's version is `M.m.N`, its `versionName`. `M.m` is stated once,
  in `versionName` in `app/build.gradle.kts`, and only the owner raises it;
  nothing automated does. `N`, also the `versionCode`, is
  `git rev-list --count HEAD`, read by Gradle at build time and never
  committed. A shipped bundle or a tag needs full history; a shallow clone
  builds with a wrong `N`.
- Store temporal values as UTC instants.
