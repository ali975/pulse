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

The one-file installer is produced at:

```text
installer/build/libs/pulse-installer-0.1.0.jar
```

## Install

Run the installer with Java 17 or newer:

```powershell
java -jar installer\build\libs\pulse-installer-0.1.0.jar
```

The installer:

1. creates an isolated `.minecraft/pulse` game directory;
2. installs Pulse, its agent and Fabric API there;
3. downloads and SHA-512-verifies the pinned JetBrains Runtime 25;
4. downloads Fabric Loader 0.20.1's official 26.3 profile from Fabric Meta;
5. adds **Pulse 26.3** to `launcher_profiles.json`, preserving other profiles and writing a `.pulse-backup` first.

Open the official launcher and select **Pulse 26.3**. Do not copy the agent into `mods/`.

For an unattended or isolated installation:

```powershell
java -jar installer\build\libs\pulse-installer-0.1.0.jar --cli --minecraft-dir C:\path\to\test-minecraft
```

`--runtime-archive C:\path\to\jbr.zip` can supply the pinned runtime archive offline; its SHA-512 is still enforced.

## Server

Install Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and `pulse-core-0.1.0.jar` on the 26.3 server. Put the server's ordinary Fabric mods in `mods/` as usual. Pulse publishes their hashes and streams missing jars during configuration, before Fabric registry synchronization.

The client shows the exact mod list and asks for consent. Mods are executable programs: accepting a server manifest is a trust decision. Accepted SHA-256 hashes are remembered per server in `.pulse/trust.json`; `pulse.autoTrust` exists only for automated tests.

## Verified in game

Pulse was exercised with Minecraft 26.3, JBR 25 and a dedicated server, with no client restart:

- synthetic mixin, block and entity mods, including the real consent screen;
- Lithium 0.26.6: 287 mixins and 109 rebuilt loaded classes;
- Sodium 0.9.4: 371 mixins and 174 rebuilt loaded classes;
- an eight-mod join with AppleSkin, JEI, MezzConfig, Lithium, Sodium and the three synthetic mods: 390 mixins, 191 rebuilt classes, 40 late key mappings and JEI's visible inventory overlay.

Since 2026-12-11 all rebuilt classes are redefined in one batch, which brought the eight-mod load from about 27 s down to about **3 s**, and the window keeps processing events during a load so Windows never marks the game as "Not responding".

Server hopping was exercised in one client process: server A (eight mods) → A again (instant, nothing to do) → server B (the three synthetic mods) → A again. Commands, logs, screenshots and remaining limitations are recorded in [TESTING.md](TESTING.md).

## Moving between servers

Leaving a server changes nothing. The **next** server's manifest decides:

- mods it does not need are switched off: their mixins are taken out of the loaded classes, their Fabric event listeners and key bindings are removed, their assets disappear after a resource reload;
- mods it needs that were switched off earlier are switched back on from the cache, without running their initializers again (measured: 316 ms and 568 ms in two runs);
- a vanilla server or singleplayer world switches every live mod off.

A mod is switched off completely or not at all. It **stays on until restart** when:

- it replaces an engine part (renderer plugins such as Sodium);
- its mixins added fields to classes that are already loaded (Lithium and JEI in the test), because those fields cannot be taken away from a running class;
- a mod that stays on depends on it (MezzConfig for JEI).

Block, item and entity registry entries stay registered (unused) until restart. Two different versions of the same mod cannot be loaded in one session; switching versions needs a restart. `-Dpulse.switchOffOnLeave=true` switches mods off as soon as you leave; `-Dpulse.neverSwitchOff=true` keeps everything loaded.

## Current limits

This is a working prototype, not a claim of universal mod compatibility.

- Only Minecraft 26.3 and Fabric are covered. The installer supports Windows, Linux and macOS (x64 and ARM); only Windows x64 was run in a real game.
- Mixins that would add fields to an already loaded **enum** are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test): redefining an enum with a new layout corrupts its constants.
- Pulse initializes late-mixin static fields, and instance fields of registered objects (blocks, items, block entity types, …). Other objects created before a mixin arrived can still need individual adapters.
- Very long loads can still exceed a server's configuration timeout.
- Forge/NeoForge and mods without a compatible 26.3 Fabric build are not covered. Supporting Forge/NeoForge would be a separate loader backend, not a small addition.

`build` works with any JDK 25. The development client/server need JetBrains Runtime 25: point `org.gradle.java.installations.paths` at it in your user `~/.gradle/gradle.properties` (see the wiki's *Building from Source*). Run directories are local-only and git-ignored.

## Documentation

User and server guides live in the [wiki](https://github.com/ali975/pulse/wiki) (sources in [wiki/](wiki/)). Contributions: [CONTRIBUTING.md](CONTRIBUTING.md). Security reports: [SECURITY.md](SECURITY.md).

## License

Pulse is released under the [Apache License 2.0](LICENSE). Minecraft is a trademark of Mojang/Microsoft; Pulse is not affiliated with them. Pulse does not ship Minecraft, and the mods a server sends keep their own licenses.
