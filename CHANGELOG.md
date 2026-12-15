# Changelog

All notable changes to Pulse are recorded in this file. The project is an experimental
prototype; version numbers follow `gradle.properties`.

## [0.2.0] - 2026-12-15

### Security, consent and trust

- Consent is now a scrollable list of every mod the server wants, with the mod id, name,
  version, size and a SHA-256 prefix for each; the title is the connection's real server
  address. Mouse wheel, PageUp/PageDown and Home/End scroll the list (keyboard handling uses
  SDL scancodes through `event.input()` and `InputConstants.KEY_*`); long text is fitted and
  the footer stays visible.
- Trust entries are keyed by the normalized server address and port read from the real
  `ServerData` or the remote socket (including Realms/LAN prefixes), never by the
  server-controlled MOTD. An entry is written only after a successful load, using a temporary
  file followed by an atomic move.
- Downloaded jars are validated twice: the SHA-256 is re-checked before loading, and the
  jar's own `fabric.mod.json` id and version must match the manifest entry the player saw
  (including truncated `MAX_VERSION` strings). A mismatch rejects the load.
- Manifest decoding is bounded: entry counts, VarInt values, ids, SHA-256 formats and strings
  are checked; `MAX_FILE` was reduced to 64 MiB. `FileData` is decoded only for files the
  client requested and only up to their declared size (`PulseTransferGuard`), and Fabric's
  shared `allowPayloadDecode` predicate rejects large payloads before consent/request.
- Duplicate manifests are ignored, manifests on closed connections are ignored, duplicate
  ids or duplicate hashes in a manifest are rejected, and stale finish/load tasks are guarded
  when the connection is reset or replaced.
- The transfer watchdog fails cleanly if no complete file arrives for 120 s
  (`-Dpulse.transferTimeoutMs`; a per-file timeout is cancelled as data arrives). The loading
  screen can be cancelled with Esc or its Cancel button. A failed join closes the connection
  within five seconds if the server does not close it. Server-facing errors and metadata
  mismatches are sanitized so local paths and version numbers are not leaked.
- Installer hardening: download watchdogs and a 512 MiB cap, SHA-512 verification of the
  runtime archive, ZIP/TAR traversal protection, deferred symlink/hardlink creation with
  component-wise `resolvesInsideRoot` checks and copy budgets, root `.`/`./` entry support,
  entry-count/expanded-size limits, and strict validation/reuse of Fabric profiles (expected
  fields, main class, allowed library hosts and checksums, dangerous JVM arguments rejected;
  the Pulse loader library is exempt from the host checksum rule). A corrupt runtime archive
  is rejected before anything is replaced, even with a runtime already installed. Stale
  `.pulse-jbr-*` temporary folders are cleaned up, a fresh install without an existing
  profile writes an empty `{}` backup, and running the installer headless with no arguments
  prints help instead of installing.

### Networking and server

- The server excludes only real Fabric API module ids (discovered from the Fabric API jar's
  nested jars and contained mods) instead of every `fabric-*` id, so standalone mods such as
  `fabric-language-kotlin` are sent normally.
- Oversized jars (over `MAX_FILE`) are skipped with a warning. Requests are validated and
  deduplicated, each connection sends a file once, and file reads/packet building run on
  virtual threads instead of the Netty event loop; completion is scheduled on the server
  thread. LAN-published integrated servers are no longer skipped.

### Live loading, mixins and session

- Jar-in-jar libraries track all parent ids (`parentIds`); revive/keep closure includes
  nested children. Dependency validation treats only `DEPENDS` as hard dependencies, checks
  version ranges and `provides`, and validates `conflicts`/`breaks` in both directions
  against the batch, installed mods and already loaded mods. Sorting resolves `provides`.
- Switch-off/switch-on is transactional: a failure leaves the mod in its previous state and
  fails the join. A failed first load rolls back completely instead of remaining half
  registered, and never enters `LOADED`. `LiveMixins.forget` clears Mixin's pending queue,
  registered/active config caches and `MixinConfig.globalMixinList`, so a same-process retry
  after rollback works.
- Rebuilt classes keep earlier existing-object guards from every active Pulse configuration.
  `-Dpulse.keepStructuralMixins=false` opts into member-preserving `keepShape` switch-off;
  the default keeps structural mods on until restart. Mixins that add fields to a loaded
  enum stay unapplied until restart (with a warning) because redefining an enum corrupts its
  constants.
- Class tweaker parsing now handles `inject-interface`/`extend-enum` target positions.
  Startup-only mods are rejected before load using environment-specific mixin lists,
  `extend-enum` tweakers and a narrowed enum-constant heuristic (for example Iris).
- Late mixin compatibility: abstract mixins are aliased with concrete stubs and `$self()`
  calls return the real target; constructors with non-Object superclasses and renamed mixin
  fields are handled; `@Shadow` static values are copied before alias static initialization;
  `@Inject(target = @Desc(...))` selectors and simple `<clinit>` `@Inject` handlers are
  supported/replayed; constructor injections replay on existing objects (all objects on
  first load, only default-valued kept fields on reactivation); `locals=CAPTURE_*` handlers
  are skipped.
- `@Shadow` instance fields are rewritten through generated helpers backed by the
  `LateAccess` reflection bridge (including primitive box/unbox), record static fields fall
  back to reflection, and mixin inner/anonymous classes are aliased into
  `dev.pulse.lateinit` (nest attributes removed, private access opened) so static
  initializers that reference them work.
- A live object pool (`LivePool`) walks registries and the client object graph to catch up
  instance fields on existing objects, with class-level field caching (`ClassValue`),
  `Optional`/`AtomicReference` unwrapping, bounded traversal and event pumping. Late-load
  lock order is fixed: Mixin's transformer monitor is taken before the processor monitor,
  preventing deadlocks when a mod starts worker threads (found with c2me).
- Compatibility adapters repair state created before a mod arrived: FerriteCore existing
  block-state FastMaps (grouped by block owner), Sodium Extra animation-state sprite links
  and Sodium animation `parent` links, and Fabric API's picture-in-picture renderer registry
  for late mods (Xaero's Minimap). A finished but fading startup `LoadingOverlay` is cleared
  before the late resource reload so quick-play cannot defer it past a mod's first tick
  (Xaero's World Map).
- Client refresh: key mappings and their Fabric registry are added/removed, creative tab
  parameters reset, JEI's resource listener replayed, Sodium's late renderer/block-colour/
  projection/fog state initialized, and a resource reload runs after every live load.
  Lifecycle events (`CLIENT_STARTED`, server events) are replayed after that reload
  completes, matching normal startup order.

### Compatibility and verification

- End-to-end compatibility scan: **38 rows, 36 OK, 2 FAIL**.
  Newly verified/fixed in 0.2.0: Sodium Extra (3 mods, 95 classes, 2704 ms),
  FerriteCore (1 mod, 11 classes, 1062 ms), c2me-fabric (29 mods, 95 classes, 3080 ms),
  Xaero's Minimap (2 mods, 28 classes, 2477 ms), Xaero's World Map (2 mods, 22 classes,
  2311 ms), Zoomify (24 mods, 12 classes, 1875 ms).
- `iris` is rejected cleanly as startup-only (`StartupOnly`: `GpuFormat` enum constant).
- `entity-model-features` / `entitytexturefeatures` live-load their mixins (104 mixins in 2
  configs, 95 loaded classes rebuilt, 0 Pulse errors), but JBR 25.0.4 b508.27's C2 compiler
  aborts with `ciMethod.cpp:749 guarantee(CURRENT_THREAD_ENV->jvmti_state_changed()) failed:
  old method not detected` after enhanced redefinition propagates to 1095 classes. This is a
  JVM/runtime limit, reproduced with local load and the scan, not a Pulse mixin error.
- Verification record: `./gradlew build --warning-mode all` succeeds with 0 warnings;
  34/34 JUnit 5 tests pass (12 installer, 22 core). The eight-mod hop test (A -> A -> B -> A)
  still passes with AppleSkin switching off/on (0 errors).
- New CI workflow (`.github/workflows/ci.yml`): builds and tests on Ubuntu, uploads jars,
  and runs the real installer on Linux x64/arm64, macOS arm64 and Windows x64. The v0.2.0
  public push passed all five jobs (build + four installer platforms).

### Tooling and documentation

- `tools/compat-scan.ps1`: generates `core/run-server-scan/server.properties`, cleans
  world/config per mod, resolves dependencies from Modrinth and jar metadata, tolerates
  missing 404/bundled dependency ids with warnings, captures crashes/`Join content FAILED`,
  merges results by slug and writes `results.md`.
- Added unit tests for payload bounds, trust storage, consent scroll helpers, late-mixin
  aliases/static init/shadow fields/record statics, class-tweaker parsing and installer
  archive/profile/backup logic.
- Added `CHANGELOG.md`; expanded `README.md`, `TESTING.md`, `GECE-NOTLARI.md` and wiki pages
  with the verified results and remaining limits.

## [0.1.0] - 2026-12-11

- First public pre-release: Pulse profile installer for Minecraft 26.3 / Fabric Loader
  0.20.1, configuration-phase manifest/download with player consent, live mod loading with
  Mixin redefinition, jar-in-jar handling, server hopping and the synthetic test mods.
