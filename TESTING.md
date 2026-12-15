# Verification record

Date: 2026-12-09; 0.2.0 verification added 2026-12-15. All game tests used Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25.0.4 with `-XX:+AllowEnhancedClassRedefinition` and the Pulse agent (Pulse 0.1.0 for the 2026-12-09/11 records, 0.2.0 for the 2026-12-15 records).

## Build

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25.0.4'
.\gradlew.bat build --warning-mode all
```

Result: **BUILD SUCCESSFUL**, no compiler or Gradle deprecation warnings. `./gradlew test` runs 34 JUnit 5 unit tests (12 installer, 22 core), all passing; `build` includes them.

## Installer

Artifact: `installer/build/libs/pulse-installer-0.2.0.jar`.

An isolated launcher directory was created at `build/installer-test/minecraft`. The CLI installer was run with the pinned local JBR archive. Assertions verified:

- the pre-existing profile, selected profile and Unicode launcher settings were preserved;
- the `pulse-26.3` profile points to `fabric-loader-0.20.1-26.3` and contains the enhanced-redefinition and agent JVM arguments;
- the JBR, agent, Fabric API and Fabric profile JSON exist;
- the installed core jar's SHA-256 equals `core/build/libs/pulse-core-0.2.0.jar`, including the latest compatibility code;
- a second run reuses the installed runtime and succeeds;
- a deliberately corrupt runtime archive is rejected by SHA-512 before a launcher profile is written.

The official launcher's GUI was not automated. The generated `launcher_profiles.json` and all installed files were verified directly.

### 2026-12-11: Linux and macOS runtimes

The installer now has a runtime table for `windows-x64`, `windows-aarch64`, `linux-x64`, `linux-aarch64`, `osx-x64` and `osx-aarch64`. The SHA-512 values come from JetBrains' own `.checksum` files; the `windows-x64` value matches the one pinned earlier. `.tar.gz` archives are extracted by a small built-in tar reader (path-escape and symlink-escape checks, executable bits on POSIX file systems).

- `--platform linux-x64` with the real JBR archive, into an isolated directory: all 411 files are byte-identical (SHA-256) to an extraction by `tar`; the launcher profile points to `bin/java`, and the existing profile was preserved.
- `--platform osx-aarch64`: 415 of 415 files extracted, `lib/modules` size identical, profile points to `Contents/Home/bin/java`.
- Windows x64 with auto-detection and a real download: SHA-512 verified, and the installed `javaw.exe`'s `java.exe` runs with `-XX:+AllowEnhancedClassRedefinition`.

Not verified: running the game on Linux or macOS. Those runtimes were only extracted and checked on Windows.

## Real in-game tests

### Consent and three synthetic mods

- `core/run/consent-run-4.log`
- `core/run/pulse-test-consent/report-join.txt`
- `core/run/pulse-test-consent/screenshots/shot-consent.png`

The test ran without `pulse.autoTrust`. It captured the actual consent screen, pressed **Load and join**, saved the accepted SHA-256 hashes in `trust.json`, loaded all three mods and entered the world. The UI was visually inspected: no clipped warning text or startup-overlay artifacts remain.

### 2026-12-15: consent screen and trust keying (0.2.0)

- `core/run/overnight-consent/report-join.txt`, `core/run/overnight-consent/screenshots/shot-consent.png`, `core/run/logs/latest.log`.
- Ran without `pulse.autoTrust`; the harness accepted via the **Load and join** button (`pulsetest.consent.shown=true`, `pulsetest.consent.accepted=true`), the three synthetic mods loaded with 949 ms live load (5276 ms total, 1 class rebuilt, 0 errors; a second run after the footer layout fix loaded in 1172 ms / 5267 ms and produced the final screenshot).
- `core/run/.pulse/trust.json` was written with the key `server:localhost:25566` — the normalized server address, not the MOTD (`Pulse Test Server B`) — and only after the load succeeded. The consent screenshot now shows the server address, per-mod id/name/version/size/hash prefix in a scrollable list; a clipped footer found in the first screenshot was fixed and re-checked.

### Lithium 0.26.6+mc26.3

- `core/run/lithium-run-4.log`
- `core/run/pulse-test-lithium/report-join.txt`
- `core/run/pulse-test-lithium/screenshots/shot-join.png`

Result: 287 mixins in three configs, 109 loaded classes rebuilt, 25 late static fields initialized (16 passes; the run included Lithium plus the three synthetic mods, whose config is the third), two existing-object guards, **0 load errors**. Live load: 15.209 s; total join content time: 16.478 s. The game remained running and the block/entity/HUD checks passed.

The test exposed and fixed two genuine late-load issues: static field initializers do not run during JVM redefinition, and constructor-injected fields are absent in objects created before the mixin arrived.

### Sodium 0.9.4+mc26.3

- `core/run/sodium-run-9.log`
- `core/run/pulse-test-sodium/report-join.txt`
- `core/run/pulse-test-sodium/screenshots/shot-join.png`

Result: 371 mixins in six configs, 174 loaded classes rebuilt, **0 load errors**. (This run loaded Sodium on top of Lithium and the three synthetic mods; the totals are for all five mods, not Sodium alone.) Live load: 25.400 s; total: 27.051 s. Sodium's world renderer, block colors, projection/fog state and sprite animation state were verified in the running world.

Compatibility work verified by this test includes nested-jar selection, Indigo-to-Sodium renderer handoff and late initialization of existing `LevelRenderer`, `GameRenderer`, `BlockColors` and sprite animation objects.

### Eight-mod join and JEI inventory overlay

Mods: AppleSkin 3.0.10, JEI 31.25.0.136, MezzConfig 0.7.3, Lithium 0.26.6, Sodium 0.9.4 and the three synthetic mods.

- `core/run/content-ui-run-3.log`
- `core/run/pulse-test-content-ui-3/report-join.txt`
- `core/run/pulse-test-content-ui-3/screenshots/shot-join.png`

Result: 390 mixins in nine configs, 191 loaded classes rebuilt, five registry entries, 40 late key mappings, **0 load errors**. Live load: 26.535 s; total: 27.826 s. JEI's own constructor-time resource-listener event and `CLIENT_STARTED` were replayed. The log records `Starting JEI`, ingredient/category/recipe registration and `Starting JEI GUI`.

The screenshot was visually inspected and shows JEI's item pages, search field and navigation controls beside the inventory. It is not merely a mod-list assertion.

## 2026-12-11: faster loads and server hopping

Servers: A on port 25565 (the eight mods above), B on port 25566 (the three synthetic mods). The client visits them in one process with `-Dpulse.test.hops=localhost:25565,localhost:25566,localhost:25565`.

- `core/run/hops-run8.log`
- `core/run/pulse-test-hops/report-*.txt`
- `core/run/pulse-test-hops/screenshots/shot-join.png`, `shot-hop1.png` … `shot-hop3.png`

Results:

- First join to A: 8 mods, 196 classes rebuilt, live load **2.965 s** (was 26.5 s before batch redefinition), total 4.236 s, 0 errors. Late instance fields: 49 existing `BlockEntityType` objects received Sodium's render-predicate array.
- Hop 1, A again: "all content already present", nothing loaded or switched.
- Hop 2, B: AppleSkin switched off (1 listener parked, 8 classes rebuilt without its mixins, 0 errors). JEI and Lithium stayed on because their mixins added fields to loaded classes; MezzConfig stayed on because JEI needs it; Sodium stayed on as a renderer. The B world rendered correctly (screenshot inspected: glow cubes, critter, HUD mixin text).
- Hop 3, A: AppleSkin switched back on in 316 ms (1 listener restored, 0 errors).

A final regression run after the documentation and build changes (`core/run/final-run.log`) repeated the whole sequence with the same outcome: live load 2.881 s, the same mods stayed on or were switched off, AppleSkin switched back on in 568 ms, 0 errors.

Problems found and fixed on the way:

- A long load on the render thread made Windows close the window ("AppHangB1"); the load now pumps window events.
- Repeated one-by-one redefinitions crashed the JBR (`old method not detected`); classes are now redefined in one batch, and late static fields are initialized in repeated passes so their order does not matter.
- Removing some of a mod's mixins while keeping others broke Sodium's chunk meshing; switch-off is now all-or-nothing per mod.
- Rebuilding a class dropped the access an access widener had given it (JEI's `HolderSet$Named` constructor). Rebuilds now never narrow the running class's member access, and every class an access widener names is rebuilt.
- Redefining `net.minecraft.core.Direction` with mixins that add fields changed `Direction.NORTH.name()` to `"north"`, so every `switch` over `Direction` threw `MatchException`. Such enums are now left alone (see README limits).

## 2026-12-15: Pulse 0.2.0 verification

### Unit tests

`./gradlew test` → 34 tests, 0 failures: payload count/size/format bounds and the file-transfer guard
(`PulsePayloadsTest`), trust store persistence and address normalization (`TrustStoreTest`), consent screen scroll key mapping/clamping (`ConsentScreenScrollTest`), abstract
`$self()` mixin aliasing, reactivation catch-up, `@Shadow` static reads during alias class
initialization, `@Shadow` instance field get/set through the reflection bridge (including primitive
fields), record static field initialization fallback, static initializer aliases with mixin inner
classes and `<clinit>` `@Inject` handler replay (`LateMixinCompatTest`), class-tweaker target parsing
and enum-constant heuristics (`LiveHelpersTest`), and installer JSON, Fabric profile validation/reuse,
TAR/ZIP traversal, component-wise symlink-chain resolution, root-directory entries, download limits/timeout, pristine launcher profile backup (including a fresh install without an existing profile) and re-install behaviour (`InstallerTest`).

### In-game hop test (eight mods → three synthetic mods → eight mods)

Client: `core/run/overnight-hop` reports/screenshots, `core/run/logs/latest.log`; server A on 25565
(AppleSkin 3.0.10, JEI 31.25.0.136, MezzConfig 0.7.3, Lithium 0.26.6, Sodium 0.9.4, three synthetic
mods), server B on 25566 (three synthetic mods). Cache was emptied first, so the first join downloaded
all eight jars through the new bounded file-transfer path. `pulse.autoTrust=true`.

- First join to A: 390 mixins in 9 configs, 196 loaded classes rebuilt, 5 registry entries, 40 late key
  mappings, **0 load errors**, live load **4419 ms**, total **6360 ms** (object pool: 176 763 objects in
  422 ms). JEI's inventory overlay and Sodium's renderer initialised as before; `CLIENT_STARTED` replayed.
- Hop 1, A again: "all content already present", nothing loaded or switched.
- Hop 2, B: AppleSkin deactivated — 1 listener parked, 8 classes rebuilt without its mixins, 0 errors.
  JEI, MezzConfig, Lithium and Sodium stayed on (structural fields / dependency / renderer).
- Hop 3, A: AppleSkin reactivated — 1 listener restored, 8 classes rebuilt, 0 errors, live load
  **1489 ms**, total **3323 ms** (including a 175 938-object pool walk of 597 ms for objects created
  while the mod was off). The final join reported `1 mods, 0 registry entries, 8 classes rebuilt`.
- Final build: `BUILD SUCCESSFUL in 1m 19s`.

### Nested jars and abstract mixins (localLoad, no server)

- `core/run/overnight-local-abs/report-local.txt` (lambdynamiclights 4.13.1+26.3 and PresenceFootsteps 1.15.0+26.3 with their nested `spruceui`, `kirin`, `yumi_*`, `pridelib`, `lambdynlights_api` jars): 10 live mods (7 nested), 49 mixins in 8 configs, 52 loaded classes rebuilt, **0 load errors**. The log records `18 instance field value(s) ... caught up on 2 existing net.minecraft.client.gui.screens.Screen objects`: the constructors of the abstract `spruceui` `ScreenMixin` (which calls `$self()`) and the `kirin` `MixinScreen` (which extends a Minecraft superclass) ran against the existing screens and their fields were copied over. No exception occurred while the title screen kept rendering after the load; the run ended with `result: ok: []`.
- `core/run/overnight-local/report-local.txt` (balm 26.3.0.4 with nested kuma_api): 55 mixins in 5 configs, 35 classes rebuilt, 186 instance field values caught up on 62 existing KeyMapping objects, **0 load errors**.

### Fabric Language Kotlin (manifest and local load)

- Scan server with `fabric-language-kotlin 1.14.4+kotlin.2.5.0`, `InventoryProfilesNext 2.3.8` and `libIPN 6.9.0` in `mods/`: the server logged `Pulse manifest: 3 mods for clients [fabric-language-kotlin, inventoryprofilesnext, libipn]` — the standalone Kotlin language adapter is no longer dropped by the old `fabric-*` prefix filter.
- Local load of those three jars: 16 live mods (FLK plus its 13 nested Kotlin libraries, libIPN, InventoryProfilesNext), 23 mixins in 2 configs, 20 loaded classes rebuilt, 14 instance field values caught up on 14 existing `CreativeModeTab` objects, **0 load errors**, `result: ok: []` (`core/run/overnight-local-flk/report-local.txt`). Both Kotlin mods ran through the Kotlin language adapter (`entrypoints=1`).

### Compatibility scan tooling

- `tools/compat-scan.ps1 -Slugs iris` (2026-12-15): generated `core/run-server-scan/server.properties` with port 25567, `online-mode=false`, flat world; started a fresh world; server log recorded `Pulse manifest: 2 mods for clients [sodium, iris]`; the client exited in 30 s (previously 420 s timeout) with `Join content FAILED: Loading failed: Iris can only be loaded when Minecraft starts: MixinGpuFormat adds the constant IRIS_RGB565_UNORM to com.mojang.renderpearl.api.GpuFormat, an enum the running game already uses`; the row was recorded as `FAIL clean rejection: ...`; the earlier 36 rows in `results.json` were preserved (37 rows total).
- `tools/compat-scan.ps1 -Slugs jade`: `jade 26.3.5+fabric` live-loaded 1 registry entry, 51 classes, 0 errors, 1902 ms live load (3094 ms total) and was recorded `OK`; the scan server stopped cleanly.
- `tools/compat-scan.ps1 -Slugs inventory-profiles-next`: `OK` — server manifest included `fabric-language-kotlin`, `inventory-profiles-next` and `libipn`; the client live-loaded 16 mods (FLK plus its Kotlin libraries, libIPN and Inventory Profiles Next), 22 classes rebuilt, 0 errors, 1934 ms live load (3717 ms total). This is the end-to-end check of the `fabric-*` manifest fix.
- `tools/compat-scan.ps1 -Slugs lambdynamiclights` (after the jar-dependency resolution fix): `lambdynamiclights 4.13.1+26.3` was recorded `OK`; the server manifest carried the single top-level mod and the client downloaded and live-loaded 8 mods (lambdynamiclights plus its 7 nested libraries), 37 mixins in 6 configs, 39 classes rebuilt, 7 fields caught up on the existing `Screen`, 0 errors, 2848 ms live load (4203 ms total). Nested/unknown jar dependency ids no longer abort the row.

### Late-mixin, client-refresh and compatibility fixes (0.2.0)

- **Mixin lock order (c2me):** `LiveMixins.apply`/`toggle` now take Mixin's transformer monitor before the processor monitor, matching `MixinTransformer.transformClass`. Previously a c2me config plugin that starts worker threads while Mixin selects configs deadlocked (render thread held the processor and needed the transformer to load the next plugin class; a worker held the transformer and waited for the processor). Local load: 214 mixins in 21 configs, 94 loaded classes rebuilt, 29 live mods, 0 errors, `result: ok: []`; end-to-end `tools/compat-scan.ps1 -Slugs c2me-fabric`: **OK**, 29 mods, 95 classes rebuilt, 3080 ms live load (4439 ms total).
- **Mixin inner classes in late static initializers:** aliases now copy a mixin's inner/anonymous classes into `dev.pulse.lateinit` (nest attributes dropped, private members opened) and remap references to them. c2me's static `ThreadLocal` field (`MixinBlock$1`) now initializes. Unit test `staticFieldInitializerUsingMixinInnerClassIsAliased` covers it; the 34-test suite passes.
- **FerriteCore:** `FerriteCoreCompat.initializeExistingStates` calls `FastMapStateHolderImpl.initializeFastMap` per owning block (StateHolder's `owner` identity) for existing states: 1286 block-state groups, 35 723 states; end-to-end scan **OK** (1 mod, 11 classes rebuilt, 1062 ms live load, 2312 ms total).
- **Sodium Extra:** `SodiumExtraCompat.initializeExistingAnimations` pairs `TextureAtlas.animatedTexturesStates` with the animated sprites in `sprites` order and sets both Sodium Extra's sprite back-reference and Sodium's `parent` field on existing states (63 states / 63 parents linked in the test). End-to-end scan **OK** (3 mods, 95 classes rebuilt, 2704 ms live load, 4007 ms total).
- **Xaero's Minimap:** the late picture-in-picture registry reopen (`LatePictureInPicture`) registers the mod's two pip renderers on the running GUI renderer; scan **OK** (2 mods, 8 registry entries, 28 classes rebuilt, 2477 ms live load, 4401 ms total).
- **Xaero's World Map:** quick-play starts while the initial `LoadingOverlay` is fading out; `ClientRefresh.clearFadingLoadingOverlay` removes a fading overlay (`fadeOutStart != -1`, reload already complete) before calling `reloadResourcePacks`, so the late mod's own resource pack is reloaded before its first client tick looks for `assets/xaeroworldmap/vanilla_states.dat`. Scan **OK** (2 mods, 4 registry entries, 22 classes rebuilt, 2311 ms live load, 3484 ms total).
- **Event replay ordering:** `ClientRefresh.afterLoad` now replays lifecycle listeners (including `CLIENT_STARTED`) only after the late resource reload completes, matching normal startup; the flags/scan rows were re-verified after this change.
- **Zoomify:** `tools/compat-scan.ps1 -Slugs zoomify` → **OK** (zoomify 2.17.2+mc26.3 with Fabric Language Kotlin and YACL: 24 live mods, 12 classes rebuilt, 1875 ms live load, 3219 ms total; dependency warning for `1vrSzlao` is non-fatal).
- The complete 38-row scan table is below; `CHANGELOG.md` records the full 0.2.0 change list, and `wiki/Compatibility.md` mirrors these results for users.
- **Entity Model Features / Entity Texture Features (known VM limit):** live load applies 104 mixins in 2 configs and rebuilds 95 loaded classes with 0 Pulse errors, but JBR 25.0.4 b508.27 then aborts in C2: `Internal Error (ciMethod.cpp:749) guarantee(CURRENT_THREAD_ENV->jvmti_state_changed()) failed: old method not detected` (JBR enhanced redefinition marks indirectly affected subclasses' methods old; a later C2 compilation resolves one of them). Reproduced twice with localLoad and the compat scan, including with `-Xlog:redefine+class*=info` (1095 classes redefined via subclass propagation). Not a Pulse mixin failure; tracked as a runtime limitation.

### GitHub Actions CI (public repository)

The first public push of 0.2.0 ran `.github/workflows/ci.yml` on GitHub Actions run
`49480748675`: the `build` job (Ubuntu, Temurin JDK 25, `./gradlew build --warning-mode all
--no-daemon`, jar artifact upload) and all four `installer` jobs (`ubuntu-latest`,
`ubuntu-24.04-arm`, `macos-latest`, `windows-latest`, installing the released installer jar
into an isolated Minecraft directory and re-running it) completed successfully.

### Full compatibility scan results (2026-12-15, 38 rows)

Environment: Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3, JBR 25.0.4 b508.27, Windows x64. Each row came from `tools/compat-scan.ps1` (dedicated server with the mod and required dependencies; Pulse dev client connecting, live-loading, taking a screenshot and quitting). Result summary: **36 OK, 2 FAIL** (`iris` is an intentional clean rejection; `entity-model-features` hits the JBR C2 bug described above).

| Mod slug | Mods and versions | Result | Live load / detail |
|---|---|---|---|
| `entityculling` | entityculling 1.12.3 | **OK** | ok: 3 mods, 0 registry entries, 17 classes rebuilt, load 1158 ms, total 2767 ms |
| `cloth-config` | cloth-config 26.3.172+fabric | **OK** | ok: 2 mods, 0 registry entries, 2 classes rebuilt, load 383 ms, total 2000 ms |
| `yacl` | yacl 3.9.12+26.3-fabric | **OK** | ok: 9 mods, 0 registry entries, 7 classes rebuilt, load 673 ms, total 2099 ms |
| `entitytexturefeatures` | entitytexturefeatures 7.2.9-fabric-26.3 | **OK** | ok: 1 mods, 0 registry entries, 49 classes rebuilt, load 857 ms, total 2075 ms |
| `not-enough-animations` | not-enough-animations 1.12.8 | **OK** | ok: 3 mods, 0 registry entries, 19 classes rebuilt, load 1139 ms, total 2655 ms |
| `reeses-sodium-options` | reeses-sodium-options mc26.3-2.2.9+fabric; sodium mc26.3-0.9.4-fabric | **OK** | ok: 2 mods, 0 registry entries, 72 classes rebuilt, load 2198 ms, total 4299 ms |
| `3dskinlayers` | 3dskinlayers 1.12.0 | **OK** | ok: 3 mods, 0 registry entries, 18 classes rebuilt, load 1166 ms, total 2976 ms |
| `continuity` | continuity 3.0.1+26.3 | **OK** | ok: 1 mods, 0 registry entries, 8 classes rebuilt, load 695 ms, total 1951 ms |
| `geckolib` | geckolib 5.5.7 | **OK** | ok: 1 mods, 1 registry entries, 31 classes rebuilt, load 848 ms, total 2156 ms |
| `simple-voice-chat` | simple-voice-chat fabric-2.6.28+26.3 | **OK** | ok: 2 mods, 0 registry entries, 8 classes rebuilt, load 1576 ms, total 3186 ms |
| `dynamic-fps` | dynamic-fps 3.11.11 | **OK** | ok: 3 mods, 0 registry entries, 12 classes rebuilt, load 725 ms, total 2004 ms |
| `collective` | collective 26.3.0-8.97-fabric+forge+neo | **OK** | ok: 1 mods, 0 registry entries, 66 classes rebuilt, load 1350 ms, total 2578 ms |
| `mouse-tweaks` | mouse-tweaks 26.3-2.31-fabric | **OK** | ok: 1 mods, 0 registry entries, 1 classes rebuilt, load 273 ms, total 2225 ms |
| `balm` | balm 26.3.0.4+fabric-26.3 | **OK** | ok: 2 mods, 0 registry entries, 35 classes rebuilt, load 1331 ms, total 2580 ms |
| `no-chat-reports` | no-chat-reports Fabric-MC26.3-v2.21.3 | **OK** | ok: 1 mods, 0 registry entries, 25 classes rebuilt, load 701 ms, total 2166 ms |
| `sound-physics-remastered` | sound-physics-remastered fabric-1.5.5+26.3 | **OK** | ok: 1 mods, 0 registry entries, 9 classes rebuilt, load 681 ms, total 2024 ms |
| `chat-heads` | chat-heads 1.3.3 | **OK** | ok: 1 mods, 0 registry entries, 10 classes rebuilt, load 415 ms, total 2177 ms |
| `krypton` | krypton 0.3.2 | **OK** | ok: 2 mods, 0 registry entries, 5 classes rebuilt, load 387 ms, total 2640 ms |
| `clumps` | clumps 26.3.2 | **OK** | ok: 1 mods, 0 registry entries, 1 classes rebuilt, load 360 ms, total 2244 ms |
| `controlling` | controlling 26.3.4; searchables 1.0.3 | **OK** | ok: 2 mods, 0 registry entries, 4 classes rebuilt, load 405 ms, total 1908 ms |
| `shulkerboxtooltip` | shulkerboxtooltip 5.4.3+26.3-fabric | **OK** | ok: 1 mods, 0 registry entries, 7 classes rebuilt, load 637 ms, total 2169 ms |
| `moreculling` | moreculling 1.9.2; cloth-config 26.3.172+fabric | **OK** | ok: 4 mods, 0 registry entries, 55 classes rebuilt, load 1442 ms, total 2834 ms |
| `terrablender` | terrablender 26.3.0.0.9 | **OK** | ok: 3 mods, 1 registry entries, 10 classes rebuilt, load 696 ms, total 2299 ms |
| `iris` | iris 1.12.3+26.3-fabric; sodium mc26.3-0.9.4-fabric | **FAIL** | clean rejection: Iris can only be loaded when Minecraft starts (StartupOnly: GpuFormat enum constant) |
| `lambdynamiclights` | lambdynamiclights 4.13.1+26.3 | **OK** | ok: 8 mods, 0 registry entries, 39 classes rebuilt, load 2848 ms, total 4203 ms |
| `inventory-profiles-next` | inventory-profiles-next fabric-26.3-2.3.9; fabric-language-kotlin 1.14.4+kotlin.2.5.0; libipn fabric-26.3-6.10.0 | **OK** | ok: 16 mods, 0 registry entries, 22 classes rebuilt, load 1934 ms, total 3717 ms |
| `presence-footsteps` | presence-footsteps 1.15.0+26.3; kirin 1.22.2+26.3 | **OK** | ok: 2 mods, 0 registry entries, 17 classes rebuilt, load 1769 ms, total 3274 ms |
| `architectury-api` | architectury-api 22.1.7+fabric | **OK** | ok: 1 mods, 0 registry entries, 157 classes rebuilt, load 2208 ms, total 3387 ms |
| `badoptimizations` | badoptimizations 3.0.2 | **OK** | ok: 1 mods, 0 registry entries, 16 classes rebuilt, load 1010 ms, total 2392 ms |
| `immediatelyfast` | immediatelyfast 1.17.2+26.3-fabric | **OK** | ok: 1 mods, 0 registry entries, 19 classes rebuilt, load 805 ms, total 2035 ms |
| `sodium-extra` | sodium-extra mc26.3-0.9.7+fabric; sodium mc26.3-0.9.4-fabric | **OK** | ok: 3 mods, 0 registry entries, 95 classes rebuilt, load 2704 ms, total 4007 ms |
| `ferrite-core` | ferrite-core 9.0.0-fabric | **OK** | ok: 1 mods, 0 registry entries, 11 classes rebuilt, load 1062 ms, total 2312 ms |
| `c2me-fabric` | c2me-fabric 0.4.2-alpha.0.126+26.3 | **OK** | ok: 29 mods, 0 registry entries, 95 classes rebuilt, load 3080 ms, total 4439 ms |
| `xaeros-minimap` | xaeros-minimap fabric-26.3-26.6.3 | **OK** | ok: 2 mods, 8 registry entries, 28 classes rebuilt, load 2477 ms, total 4401 ms |
| `entity-model-features` | entity-model-features 3.3.16-fabric-26.3; entitytexturefeatures 7.2.9-fabric-26.3 | **FAIL** | JBR 25.0.4 C2 compiler crash (ciMethod.cpp:749, old method not detected) after 95 classes rebuilt / 1095 classes redefined; 0 Pulse mixin errors |
| `xaeros-world-map` | xaeros-world-map fabric-26.3-1.47.3 | **OK** | ok: 2 mods, 4 registry entries, 22 classes rebuilt, load 2311 ms, total 3484 ms |
| `zoomify` | zoomify 2.17.2+mc26.3; fabric-language-kotlin 1.14.4+kotlin.2.5.0; yacl 3.9.12+26.3-fabric | **OK** | ok: 24 mods, 0 registry entries, 12 classes rebuilt, load 1875 ms, total 3219 ms |
| `jade` | jade 26.3.5+fabric | **OK** | ok: 1 mods, 1 registry entries, 51 classes rebuilt, load 1450 ms, total 2624 ms |

### Rollback and same-process retry (0.2.0, synthetic mod)

A temporary client-only mod (`pulse_retrytest`) declared one Hud mixin and a client entrypoint that
throws on its first invocation and succeeds on its second. With `-Dpulse.test.retries=1
-Dpulse.test.retryAddress=localhost:25567`, the first join applied 1 mixin / rebuilt Hud, then the
entrypoint failed and the batch was rolled back (container, mixin and Mixin's config caches). The
client reconnected in the same process: the same mixin config was registered and prepared again
(this also required clearing Mixin's static `MixinConfig.globalMixinList`), 1 mixin / 1 class was
rebuilt, the second entrypoint call printed `second attempt succeeded`, and the join reported
`ok: 1 mods, 1 classes rebuilt, load 702 ms, total 2189 ms` with 0 errors
(`core/run/overnight-retry/report-join.txt`; log copied to `build/overnight/client-retry3-run.log`).
Earlier runs of this scenario without the `globalMixinList` cleanup exposed the gap and are why
the fix is in `LiveMixins.forget`.

### Installer end-to-end (0.2.0)

In `build/overnight/inst-e2e` with a pre-existing `launcher_profiles.json` (a `keep` profile and
`settings.lang=tr_TR`), using the pinned local JBR archive:

- fresh install succeeded; `keep` profile and settings were preserved; `.pulse-backup` contains the
  original file (no `pulse-26.3`); profile points at `fabric-loader-0.20.1-26.3`, the installed Java
  executable and `-javaagent:".../pulse-agent.jar"`;
- a second run logged "JetBrains Runtime zaten kurulu" and "Fabric profili zaten kurulu" (runtime and
  validated Fabric profile reused; no network needed) and left the original `.pulse-backup` untouched;
- a 4-byte wrong `--runtime-archive` with the runtime already installed exited 1 with a SHA-512 mismatch
  before changing anything;
- headless no-argument invocation printed help and exited instead of install.

### Re-run after the self-review fixes (2026-12-15)

The eight-mod hop test (A → A → B → A, empty cache, `pulse.autoTrust=true`) was repeated with the
fixed build: first join 390 mixins in 9 configs, 196 classes rebuilt, 5 registry entries, 0 load
errors, live load **3882 ms** (total **5699 ms**); A again instant; B switched AppleSkin off (1
listener, 8 classes, 0 errors); back on A AppleSkin reactivated (1 listener, 8 classes, 0 errors,
live load **596 ms**, total **2411 ms**; the narrower catch-up source list removed the previous
1.5 s reactivation cost). The only new log line is a warning, not an error:
`jei.mixins.json: 1 of 12 declared mixins were not prepared` for JEI's optional Amecs compatibility
mixin, which Mixin legitimately drops because Amecs is not installed.

The installer was also re-run into a fresh directory without a pre-existing `launcher_profiles.json`:
the first run wrote an empty `{}` `.pulse-backup`, the second run reused the runtime and Fabric
profile and left that backup unchanged, and the profile contained `pulse-26.3`.

### keepShape opt-in hop test (`-Dpulse.keepStructuralMixins=false`)

A temporary client-only mod (`pulse_structtest`) adds one `@Unique` field to `Hud`. With the opt-in
flag and the hop A (structtest, 25567) → B (three synthetic mods, 25566) → A:

- first join to A: 1 mixin / 1 class rebuilt, the field was caught up on the existing `Hud` object,
  0 errors, live load 813 ms (2116 ms total);
- B: `pulse_structtest` deactivated (1 class rebuilt without its mixins, 0 errors) while `keepShape`
  kept the added field declared; B's own `HudMixin` then loaded and rebuilt `Hud` again with 0 errors;
- back on A: `pulse_structtest` reactivated (1 class rebuilt, 0 errors, 774 ms / 3467 ms total) and the
  join completed with no exception (`core/run/overnight-keeps/report-hop2.txt`).

This exercised the member-preserving switch-off path in a real client, including a second mod
rebuilding the same class while the first mod was off.

### Follow-up self-review

After the first 0.2.0 verification, an adversarial review of the diff produced 16 findings (16 confirmed
by an independent verifier pass). Fixes: the multi-file download completion race (main-thread completion
count instead of `waiting.isEmpty()`), rollback forgetting Mixin's static `registeredConfigs`, `Config.allConfigs`, the pending queue and
`MixinConfig.globalMixinList` so a reconnecting retry can register and prepare the same mixin
configs again (verified in-game with the synthetic fail-first mod below), catch-up limited
to the newly applied/ reactivated configs while guards still use every active config, the prepared-mixin
count check now reads the real `IMixinConfig.getPlugin()` and logs a warning rather than failing (JEI's
optional Amecs compatibility mixin is legitimately dropped during preparation), conflict/breaks
validation in both directions for installed and revived mods, shared nested jars tracking all parent ids,
deferred TAR symlink/hardlink creation with component-wise resolution, root `.` entries accepted,
pristine backup for fresh installs, compat-scan tolerating unknown jar-declared ids/Modrinth 404s,
duplicate manifest hashes rejected, wire-truncated versions matched consistently, and docs corrected
(per-completed-file timeout, field-adding rather than any late-loaded target).
The full build/test suite and the in-game hop test were re-run after these fixes (see the final log
summaries in `build/overnight/`).

### Remaining limits for this record

- All 2026-12-15 game tests ran on Windows x64.
- `keepShape` (`-Dpulse.keepStructuralMixins=false`) was exercised with a synthetic field-adding
  mixin on a loaded class; it has not been run against large structural mods such as Lithium or JEI
  with that flag.
- Nested jar-in-jar lifecycle was verified by loading nested libraries live (`balm`/`kuma_api`,
  `lambdynamiclights`/`spruceui`/…); switching a nested library off and back on across a server hop
  was not exercised in-game.
- `StartupOnly` class-tweaker rejection was not exercised by a tweaker-only mod; `iris` was rejected
  through its enum mixin as before. The compat-scan script was run for `iris` and `jade` only, not
  across the 15 remaining mods.

## Download verification

The real mod jars came from the official Modrinth CDN and were checked against the SHA-512 values returned by the Modrinth API before use. Create had no Fabric 26.3 version in the API response and was therefore not tested.

## Notes and remaining limits

- Mixin logs `loaded too early` while Pulse registers a late config. Pulse subsequently rebuilds those targets, except loaded enums whose mixins would add fields (logged as "Not rebuilding enum …").
- Only the listed mods and interactions were verified. This is not a universal-compatibility claim.
- Forge/NeoForge and arbitrary constructor-time state in objects that are not registered still need work.
- No user `.minecraft` installation or launcher profile was modified during testing; installer tests used an isolated directory.
