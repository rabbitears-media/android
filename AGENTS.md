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
- The app keeps the client side of the server's client/server compatibility
  rules (`../server/AGENTS.md` defines them):
  - Unknown fields, enum values, replica tables and replica columns never
    fail a read. A generated enum decodes a value it lacks to its
    `unknown_default_open_api` case; a replica column read as an enum skips
    the row or reads it as unknown. An absent optional field is its
    documented default.
  - Something new is sent only to a server whose Health lists its feature.
    `Features.known` declares each gate with the server release that added
    it, and `AppModel.has` answers it; a new response field is gated by its
    presence. The one version comparison is the floor,
    `ActionQueue.REPLAY_VERSION`: `FeaturesTest` fails on a gate at or below
    it, which is dead code to remove.
  - A part of an answer that does not read stays local: its default, or its
    feature hidden, and one report per operation to the server's Logs
    through `ClientErrors.unread`. Launch and sign-in need only Me's device,
    account and active profile (`Lenient`); nothing signs out or shows a
    global error for the rest.
  - `app/src/test/resources/contract/` holds a server's recorded answers,
    which `ContractFixturesTest` decodes, launches on and adopts the replica
    of: `current/` and `future/` are `make -C server fixtures`' output, from
    `server/build/contract-fixtures/` at the release `openapi.yaml` names,
    taken with each `make spec`; the set named for `REPLAY_VERSION` is the
    floor's `current/`, replaced when the floor rises.
