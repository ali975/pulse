# Verification record

Date: 2026-12-09. All game tests used Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25.0.4 with `-XX:+AllowEnhancedClassRedefinition` and the Pulse agent.

## Build

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25.0.4'
.\gradlew.bat build --warning-mode all
```

Result: **BUILD SUCCESSFUL**, 20 tasks, no compiler or Gradle deprecation warnings.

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

### Lithium 0.26.6+mc26.3

- `core/run/lithium-run-4.log`
- `core/run/pulse-test-lithium/report-join.txt`
- `core/run/pulse-test-lithium/screenshots/shot-join.png`

Result: 287 mixins in three configs, 109 loaded classes rebuilt, 26 late static fields initialized, two existing-object guards, **0 load errors**. Live load: 15.209 s; total join content time: 16.478 s. The game remained running and the block/entity/HUD checks passed.

The test exposed and fixed two genuine late-load issues: static field initializers do not run during JVM redefinition, and constructor-injected fields are absent in objects created before the mixin arrived.

### Sodium 0.9.4+mc26.3

- `core/run/sodium-run-9.log`
- `core/run/pulse-test-sodium/report-join.txt`
- `core/run/pulse-test-sodium/screenshots/shot-join.png`

Result: 371 mixins in six configs, 174 loaded classes rebuilt, **0 load errors**. Live load: 25.400 s; total: 27.051 s. Sodium's world renderer, block colors, projection/fog state and sprite animation state were verified in the running world.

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

## Download verification

The real mod jars came from the official Modrinth CDN and were checked against the SHA-512 values returned by the Modrinth API before use. Create had no Fabric 26.3 version in the API response and was therefore not tested.

## Notes and remaining limits

- Mixin logs `loaded too early` while Pulse registers a late config. Pulse subsequently rebuilds those targets, except loaded enums whose mixins would add fields (logged as "Not rebuilding enum …").
- Only the listed mods and interactions were verified. This is not a universal-compatibility claim.
- Forge/NeoForge and arbitrary constructor-time state in objects that are not registered still need work.
- No user `.minecraft` installation or launcher profile was modified during testing; installer tests used an isolated directory.
