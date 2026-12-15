# Pulse

Pulse is an experimental Fabric 26.3 loader that downloads the mods required by a server and loads them into the **running** Minecraft client during the configuration phase. It is installed as a profile in the official Minecraft launcher, not as a custom launcher.

## Modules

- `agent`: publishes JVM `Instrumentation` before Fabric starts.
- `core`: live mod containers, mixin redefinition, registry session, entrypoints, client refresh, server manifest and secure join flow.
- `installer`: dependency-free Swing/CLI installer. Its jar embeds Pulse, the agent and the matching Fabric API.
- `testmods`: small mixin, block and entity mods used by the in-game integration harness.

## Build

Java 25 and the included Gradle wrapper are required:

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-25.0.4'
.\gradlew.bat build --warning-mode all
```

`build` also runs the unit tests (`core` and `installer`, JUnit 5).

The one-file installer is produced at:

```text
installer/build/libs/pulse-installer-0.2.0.jar
```

## Install

Run the installer with Java 17 or newer:

```powershell
java -jar installer\build\libs\pulse-installer-0.2.0.jar
```

The installer:

1. creates an isolated `.minecraft/pulse` game directory;
2. installs Pulse, its agent and Fabric API there;
3. downloads and SHA-512-verifies the pinned JetBrains Runtime 25;
4. downloads Fabric Loader 0.20.1's official 26.3 profile from Fabric Meta (or reuses an already validated copy) and checks its fields, library hosts and JVM arguments;
5. adds **Pulse 26.3** to `launcher_profiles.json`, preserving other profiles and writing `.pulse-backup` once, before the first Pulse change.

Open the official launcher and select **Pulse 26.3**. Do not copy the agent into `mods/`.

For an unattended or isolated installation:

```powershell
java -jar installer\build\libs\pulse-installer-0.2.0.jar --cli --minecraft-dir C:\path\to\test-minecraft
```

`--runtime-archive C:\path\to\jbr.zip` supplies the pinned runtime archive locally; its SHA-512 is still enforced. A re-run reuses the installed runtime and a valid Fabric profile, so an already installed setup can be re-installed without network access. Running the installer with no arguments in a headless environment prints help instead of installing.

## Server

Install Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and `pulse-core-0.2.0.jar` on the 26.3 server. Put the server's ordinary Fabric mods in `mods/` as usual. Pulse publishes their hashes and streams missing jars during configuration, before Fabric registry synchronization. Fabric API's own module jars are left out (the client installer provides the same Fabric API); other mods, including standalone libraries such as `fabric-language-kotlin`, are sent normally.

The client shows every mod the server wants (a scrollable list with id, name, version, size and SHA-256 prefix) and asks for consent. Mods are executable programs: accepting a server manifest is a trust decision. Before anything is loaded, each downloaded jar is re-checked against its SHA-256 and its `fabric.mod.json` id/version must match the manifest entry that was shown. Accepted SHA-256 hashes are remembered per **server address** (not its MOTD) in `.pulse/trust.json`, and only after a successful load; `pulse.autoTrust` exists only for automated tests. A transfer that delivers no complete file for 120 s fails cleanly (`-Dpulse.transferTimeoutMs`), and the loading screen can be cancelled with Esc.

## Verified in game

Pulse was exercised with Minecraft 26.3, JBR 25 and a dedicated server, with no client restart:

- synthetic mixin, block and entity mods, including the real consent screen;
- Lithium 0.26.6 (with the three synthetic mods): 287 mixins and 109 rebuilt loaded classes;
- Sodium 0.9.4 (on top of Lithium and the three synthetic mods): 371 mixins and 174 rebuilt loaded classes;
- an eight-mod join with AppleSkin, JEI, MezzConfig, Lithium, Sodium and the three synthetic mods: 390 mixins, 191 rebuilt classes (196 with batch redefinition), 40 late key mappings and JEI's visible inventory overlay.
- 0.2.0 re-run on 2026-12-15 with an empty cache: the same eight-mod join loaded 390 mixins and rebuilt 196 classes in 3.9 s (5.7 s total) with 0 errors; on hopping to a three-mod server AppleSkin switched off (8 classes) and back on at the first server in 0.6 s, 0 errors.

Since 2026-12-11 all rebuilt classes are redefined in one batch, which brought the eight-mod load from about 27 s down to about **3 s**, and the window keeps processing events during a load so Windows never marks the game as "Not responding".

Server hopping was exercised in one client process: server A (eight mods) → A again (instant, nothing to do) → server B (the three synthetic mods) → A again. Commands, logs, screenshots and remaining limitations are recorded in [TESTING.md](TESTING.md).

## Moving between servers

Leaving a server changes nothing. The **next** server's manifest decides:

- mods it does not need are switched off: their mixins are taken out of the loaded classes, their Fabric event listeners and key bindings are removed, their assets disappear after a resource reload;
- mods it needs that were switched off earlier are switched back on from the cache, without running their initializers again (measured: 316 ms and 568 ms in two runs);
- a vanilla server or singleplayer world switches every live mod off.

Jar-in-jar libraries are tracked as children of the mod that bundles them: they stay, switch off and come back together with their parent. Switch-off and switch-on are transactional: if a class rebuild or listener removal fails, the mod stays in its previous state and the join is reported as failed instead of leaving a half-switched mod behind. A batch whose entrypoint or mixin setup fails is rolled back completely, so reconnecting retries it.

A mod is switched off completely or not at all. It **stays on until restart** when:

- it replaces an engine part (renderer plugins such as Sodium);
- its mixins added fields to classes that are already loaded (Lithium and JEI in the test), because those fields cannot be taken away from a running class;
- a mod that stays on depends on it (MezzConfig for JEI);
- its mixins added fields to a target class that loaded after the mod arrived.

`-Dpulse.keepStructuralMixins=false` opts into the experimental member-preserving switch-off: fields/methods added to classes Pulse itself rebuilt are kept in place while mixin behaviour is removed. Classes loaded later still keep their mod on until restart.

Block, item and entity registry entries stay registered (unused) until restart. Two different versions of the same mod cannot be loaded in one session; switching versions needs a restart. `-Dpulse.switchOffOnLeave=true` switches mods off as soon as you leave; `-Dpulse.neverSwitchOff=true` keeps everything loaded.

## Current limits

This is a working prototype, not a claim of universal mod compatibility.

- Only Minecraft 26.3 and Fabric are covered. The installer supports Windows, Linux and macOS (x64 and ARM); only Windows x64 was run in a real game.
- Mixins that would add fields to an already loaded **enum** are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test): redefining an enum with a new layout corrupts its constants.
- Pulse initializes late-mixin static fields (including mixin inner classes and record targets), and instance fields of known objects reachable from the registries and the client (blocks, items, block entity types, screens, renderers, …), including abstract mixins; `@Shadow` instance field reads and writes are routed through a reflection bridge. Constructor hooks with primitive arguments or captured locals and `<clinit>` handlers that take more than a CallbackInfo are not replayed; `@Inject(target = @Desc(...))` selectors and simple `<clinit>` handlers are. A few mods keep state in objects created before their mixin arrived and need small adapters (FerriteCore fast maps, Sodium Extra animation sprite links).
- Very long loads can still exceed a server's configuration timeout. Mod jars are capped at 64 MiB each; a larger jar is skipped by the server with a warning.
- Forge/NeoForge and mods without a compatible 26.3 Fabric build are not covered. Supporting Forge/NeoForge would be a separate loader backend, not a small addition.

`build` works with any JDK 25. The development client/server need JetBrains Runtime 25: point `org.gradle.java.installations.paths` at it in your user `~/.gradle/gradle.properties` (see the wiki's *Building from Source*). Run directories are local-only and git-ignored.

## Changes in 0.2.0

The complete list is in [CHANGELOG.md](CHANGELOG.md). Highlights:

- Consent shows the full scrollable mod list with ids, versions, sizes and hash prefixes, titled by the real server address; trust is keyed by server address/port instead of the server-controlled MOTD, is written atomically, and is saved only after a successful load.
- Downloaded jars are verified against the manifest twice (before caching and before loading) and their `fabric.mod.json` id/version must match the entry the player saw. Duplicate manifests/ids/hashes and closed-connection manifests are rejected.
- Payload decoding is bounded and file payloads are only decoded for files the client requested; a background transfer timeout and a Cancel button prevent stuck loading screens; server errors are sanitized.
- Jar-in-jar libraries (including shared nested jars) are switched off and back on with their parents; dependency validation checks versions, `provides`, `conflicts`/`breaks`; failed loads roll back instead of staying half-registered, and same-process retries work.
- Late mixin compatibility covers abstract mixins, `$self()` constructors, renamed fields, `@Shadow` static and instance fields (reflection bridge, including primitives), record static fields, mixin inner classes in static initializers, `<clinit>` `@Inject` handlers and `@Inject(target = @Desc(...))` selectors. Rebuilt classes keep earlier existing-object guards.
- Late loads take Mixin's transformer lock before its processor lock (fixing a deadlock when mods such as c2me start worker threads), reopen Fabric API's picture-in-picture registry for late mods (Xaero's Minimap), clear a finished fading loading overlay before the late resource reload (Xaero's World Map), and repair existing FerriteCore and Sodium Extra state.
- Client refresh rebuilds resources after every live load and replays lifecycle events (`CLIENT_STARTED`, etc.) after that reload completes. A live object pool catches up instance fields on existing objects.
- The installer has download watchdogs and size caps, link-safe archive extraction, validated/reused Fabric profiles, pristine backups, offline re-install reuse and a headless no-argument guard. Build metadata comes from `gradle.properties`.
- Unit tests (JUnit 5, 34 tests) cover payload limits, trust storage, consent scrolling, installer JSON/archive/profile logic and the late-mixin alias machinery. The compatibility scan records 36 OK out of 38 mods (see [TESTING.md](TESTING.md) and [wiki/Compatibility.md](wiki/Compatibility.md)); the two failures are Iris (a clean startup-only rejection) and Entity Model Features (a JetBrains Runtime C2 compiler bug after enhanced redefinition). CI builds and tests on Ubuntu and runs the real installer on Linux, macOS and Windows.

## Documentation

User and server guides live in the [wiki](https://github.com/ali975/pulse/wiki) (sources in [wiki/](wiki/)). Release notes and the full change list are in [CHANGELOG.md](CHANGELOG.md). Contributions: [CONTRIBUTING.md](CONTRIBUTING.md). Security reports: [SECURITY.md](SECURITY.md).

## License

Pulse is released under the [Apache License 2.0](LICENSE). Minecraft is a trademark of Mojang/Microsoft; Pulse is not affiliated with them. Pulse does not ship Minecraft, and the mods a server sends keep their own licenses.
