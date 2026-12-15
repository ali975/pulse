# Pulse

Pulse is an experimental Fabric 26.3 loader. When a player joins a Pulse server, the server's mods are downloaded and loaded into the running Minecraft client during the configuration phase, after the player consents. Pulse is installed as a profile in the official Minecraft launcher, not as a custom launcher.

Pulse is a working prototype. The verified game setup is Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25 on Windows x64. The installer supports Windows, Linux and macOS on x64 and ARM and picks the right runtime automatically; only Windows x64 was run in a real game. The project does not claim universal mod compatibility.

## How Pulse differs from a normal Fabric install

A normal Fabric install loads the jars in `mods/` when Minecraft starts. Changing the set of mods means closing the game, changing the folder and starting again.

Pulse keeps Fabric as the mod platform, but changes where the jars come from and when they load:

- the server publishes the mods it needs, with their hashes;
- the client shows the full scrollable list (id, name, version, size, hash prefix) and asks for consent before loading anything; trust is remembered per server address, and each jar's metadata must match the manifest;
- missing jars are downloaded during the configuration phase and checked with SHA-256;
- mixins are applied to classes that are already loaded, using enhanced class redefinition in JetBrains Runtime;
- downloaded jars are cached locally, so a later join that needs the same files does not download them again;
- leaving a server changes nothing by itself; the next server's manifest decides what happens;
- unneeded mods are switched off, previously switched-off mods that are needed are switched back on from the cache without re-running their initializers, and a vanilla server or singleplayer world switches every live mod off.

| | Normal Fabric install | Pulse |
|---|---|---|
| Source of mods | your `mods/` folder | the server manifest, downloaded with consent |
| When mods load | at game startup | during the configuration phase, into the running game |
| Changing the mod set | edit `mods/` and restart | join a server with the set you want; a different version needs a restart |
| Integrity | no server-supplied hash to check | SHA-256 checked against the server manifest |

Under the hood, the installed profile is based on Fabric Loader 0.20.1's official 26.3 profile. Pulse's agent and core are installed into the game directory; the agent publishes JVM `Instrumentation` before Fabric starts, and the core handles live mod containers, mixin redefinition, registries, entrypoints, client refresh, the server manifest and the secure join flow.

## What Pulse is not

- It is not a custom launcher. You start it from the official Minecraft launcher.
- It is not a sandbox. Mods are programs and run with the game's permissions.
- It is not a universal compatibility layer. Only the versions and mods recorded in the testing notes have been verified.

## Wiki pages

- [Installing Pulse](Installing-Pulse)
- [Running a Server](Running-a-Server)
- [How It Works](How-It-Works)
- [Security and Consent](Security-and-Consent)
- [Compatibility](Compatibility)
- [Troubleshooting](Troubleshooting)
- [Building from Source](Building-from-Source)
- [FAQ](FAQ)
- [Changelog](https://github.com/ali975/pulse/blob/main/CHANGELOG.md)
- [Ana Sayfa (Türkçe)](Ana-Sayfa-TR)

`README.md` and `TESTING.md` in the repository are the source of truth for these pages. If a page and those files disagree, the files win.
