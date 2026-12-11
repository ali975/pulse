# How It Works

Pulse loads server mods during Minecraft's configuration phase. The client is already running; the mods are added to it. This page describes the join flow and the session behaviour that follows.

## Join flow

1. **Manifest.** During the configuration phase, the server publishes a manifest of its ordinary Fabric mods and their SHA-256 hashes.
2. **Consent.** The client shows the exact mod list. Nothing is downloaded or loaded until the player accepts.
3. **Download and verification.** Missing jars are streamed from the server. Each jar is checked against the SHA-256 in the manifest before it is accepted. Accepted files go into the local cache.
4. **Live load.** Pulse creates live mod containers, registers the mods' mixin configurations and rebuilds classes that are already loaded. Mod entrypoints run, registries receive new entries, and late key mappings are added.
5. **Resource reload.** A client resource reload makes the new textures and other assets visible.
6. **Join.** The manifest and jar transfer happen during the configuration phase, before Fabric registry synchronization. The normal join then completes and the player enters the world.

## Live mixins

The `agent` module publishes JVM `Instrumentation` before Fabric starts. The `core` module uses it to apply mixin configurations to classes that Minecraft has already loaded.

This needs enhanced class redefinition in JetBrains Runtime, with `-XX:+AllowEnhancedClassRedefinition`. The installer pins that runtime and adds the argument to the profile.

Several details matter for late loading:

- JVM redefinition does not run static field initializers, so Pulse initializes late-mixin static fields itself. It also initializes instance fields of registered objects (blocks, items, block entity types, …).
- Other objects created before a mixin arrived can still need individual adapters.
- Mixins that would add fields to an already loaded enum are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test): redefining an enum with a new layout corrupts its constants.

Numbers from the test record: on 2026-12-09, Lithium rebuilt 109 loaded classes, Sodium rebuilt 174, and the eight-mod join rebuilt 191. On 2026-12-11, all rebuilt classes were redefined in one batch; the eight-mod first join rebuilt 196 classes, with a live load of 2.965 s (4.236 s total). See [Compatibility](Compatibility).

## Live registries

Pulse adds blocks, items and entities through a registry session while the game is running. The 2026-12-09 eight-mod test recorded five registry entries.

Registry entries are not removed when a server's mods are switched off; they stay registered but unused until restart.

## Lifecycle event replay

A mod that arrives late has missed Fabric lifecycle events. Pulse replays the relevant events so the mod can initialize against the running game.

In the 2026-12-09 eight-mod test, this included JEI's constructor-time resource-listener event and `CLIENT_STARTED`. JEI then logged `Starting JEI`, its ingredient/category/recipe registration and `Starting JEI GUI`, and its inventory overlay was visible.

## Moving between servers

Leaving a server changes nothing. The next server's manifest decides:

- mods it does not need are switched off: their mixins are taken out of the loaded classes, their Fabric event listeners and key bindings are removed, and their assets disappear after a resource reload;
- mods it needs that were switched off earlier are switched back on from the cache, without running their initializers again (measured: 316 ms and 568 ms in two runs);
- a vanilla server or singleplayer world switches every live mod off.

Switch-off is all-or-nothing per mod. A mod stays on until restart when:

- it replaces an engine part (renderer plugins such as Sodium);
- its mixins added fields to classes that are already loaded (Lithium and JEI in the test), because those fields cannot be taken away from a running class;
- a mod that stays on depends on it (MezzConfig for JEI).

Block, item and entity registry entries stay registered but unused until restart. Two different versions of the same mod cannot be loaded in one session; switching versions needs a restart.

`-Dpulse.switchOffOnLeave=true` switches mods off as soon as you leave. `-Dpulse.neverSwitchOff=true` keeps everything loaded.

## Keepalive

On 2026-12-11 the eight-mod first join had a live load of 2.965 s (4.236 s total), and the connection stayed open. Keepalive replies are sent from the network thread during the load. The window also keeps processing events during a load, so Windows no longer marks the game "Not responding".

Long loads can still exceed a server's configuration timeout. That limitation remains, and the 2026-12-11 result is not a guarantee for larger sets.
