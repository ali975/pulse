# How It Works

Pulse loads server mods during Minecraft's configuration phase. The client is already running; the mods are added to it. This page describes the join flow and the session behaviour that follows.

## Join flow

1. **Manifest.** During the configuration phase, the server publishes a manifest of its ordinary Fabric mods and their SHA-256 hashes.
2. **Consent.** The client shows the full mod list as a scrollable page (mod id, name, version, size and a SHA-256 prefix), titled by the server's address. Nothing is downloaded or loaded until the player accepts.
3. **Download and verification.** Missing jars are streamed from the server. Each jar is checked against the SHA-256 in the manifest before it is accepted, and again right before loading together with its `fabric.mod.json` id/version (which must match the manifest entry the player approved). Accepted files go into the local cache. A server can only send files the client requested, up to the declared size; waiting fails cleanly if no complete file arrives for 120 s (`-Dpulse.transferTimeoutMs`) and can be cancelled.
4. **Live load.** Pulse creates live mod containers, registers the mods' mixin configurations and rebuilds classes that are already loaded. Mod entrypoints run, registries receive new entries, and late key mappings are added.
5. **Resource reload.** A client resource reload makes the new textures and other assets visible.
6. **Join.** The manifest and jar transfer happen during the configuration phase, before Fabric registry synchronization. The normal join then completes and the player enters the world.

## Live mixins

The `agent` module publishes JVM `Instrumentation` before Fabric starts. The `core` module uses it to apply mixin configurations to classes that Minecraft has already loaded.

This needs enhanced class redefinition in JetBrains Runtime, with `-XX:+AllowEnhancedClassRedefinition`. The installer pins that runtime and adds the argument to the profile.

Several details matter for late loading:

- JVM redefinition does not run static field initializers, so Pulse initializes late-mixin static fields itself, including mixin inner/anonymous classes used by static initializers and record targets, and replays simple `@Inject(method = "<clinit>")` handlers (CallbackInfo-only). `@Inject(target = @Desc(...))` selectors are recognized. It also initializes instance fields of objects reachable from registries and the client; `@Shadow` static and instance fields are supported (instance fields through a reflection bridge, including primitives).
- Abstract mixins are made concrete with generated stubs and `$self()` calls return the real existing target. Constructor hooks replay on existing objects; hooks with primitive arguments or captured locals are not replayed. A few mods need small adapters for state created before their mixin arrived: FerriteCore fast maps, Sodium Extra/Sodium animation links, and Fabric API's picture-in-picture registry for late mods (Xaero's Minimap).
- Late loads take Mixin's transformer lock before its processor lock. This prevents a deadlock when a mod's config plugin starts worker threads while Pulse registers its mixins (seen with c2me).
- Mixins that would add fields to an already loaded enum are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test): redefining an enum with a new layout corrupts its constants. Startup-only mods such as Iris are rejected before load with a clear message.
- After a live load, a client resource reload refreshes models, textures, sounds and languages. A finished but still fading startup `LoadingOverlay` (for example under quick-play) is cleared first so Minecraft does not defer that reload; the reloaded mod packs then include the late mods' own assets (needed by Xaero's World Map). Lifecycle events such as `CLIENT_STARTED` are replayed after the reload completes.

Numbers from the test record: on 2026-12-09, Lithium rebuilt 109 loaded classes, Sodium rebuilt 174, and the eight-mod join rebuilt 191. On 2026-12-11, all rebuilt classes were redefined in one batch; the eight-mod first join rebuilt 196 classes, with a live load of 2.965 s (4.236 s total). The 0.2.0 re-run on 2026-12-15 rebuilt the same 196 classes in 4.419 s (6.360 s total), and the compatibility scan verified 36 of 38 mods OK. See [Compatibility](Compatibility) and `TESTING.md` for the full records.

## Live registries

Pulse adds blocks, items and entities through a registry session while the game is running. The 2026-12-09 eight-mod test recorded five registry entries.

Registry entries are not removed when a server's mods are switched off; they stay registered but unused until restart.

## Lifecycle event replay

A mod that arrives late has missed Fabric lifecycle events. Pulse replays the relevant events so the mod can initialize against the running game. The replay runs after the late resource reload completes, matching the order of a normal startup.

In the 2026-12-09 eight-mod test, this included JEI's constructor-time resource-listener event and `CLIENT_STARTED`. JEI then logged `Starting JEI`, its ingredient/category/recipe registration and `Starting JEI GUI`, and its inventory overlay was visible. The same client refresh also restores late key mappings, resets creative-tab parameters, and initializes Sodium's late world renderer, block colours, projection and fog state on the existing client objects.

## Moving between servers

Leaving a server changes nothing. The next server's manifest decides:

- mods it does not need are switched off: their mixins are taken out of the loaded classes, their Fabric event listeners and key bindings are removed, and their assets disappear after a resource reload;
- mods it needs that were switched off earlier are switched back on from the cache, without running their initializers again (measured: 316 ms and 568 ms in two runs);
- a vanilla server or singleplayer world switches every live mod off.

Switch-off is all-or-nothing per mod, and it is transactional: if a rebuild or listener change fails, the mod stays in its previous state and the join fails with an error. Jar-in-jar libraries belong to their parent mod and move together with it. A mod stays on until restart when:

- it replaces an engine part (renderer plugins such as Sodium);
- its mixins added fields to classes that are already loaded (Lithium and JEI in the test), because those fields cannot be taken away from a running class;
- a mod that stays on depends on it (MezzConfig for JEI);
- its mixins added fields to a target class that loaded after the mod arrived.

`-Dpulse.keepStructuralMixins=false` opts into the experimental keepShape path: classes Pulse itself rebuilt keep the members their switched-off mixins added, so those mods can be switched off; classes loaded later still keep their mod on.

Block, item and entity registry entries stay registered but unused until restart. Two different versions of the same mod cannot be loaded in one session; switching versions needs a restart.

`-Dpulse.switchOffOnLeave=true` switches mods off as soon as you leave. `-Dpulse.neverSwitchOff=true` keeps everything loaded.

## Keepalive

On 2026-12-11 the eight-mod first join had a live load of 2.965 s (4.236 s total), and the connection stayed open. Keepalive replies are sent from the network thread during the load. The window also keeps processing events during a load, so Windows no longer marks the game "Not responding". Waiting for files fails if no complete file arrives for 120 s (`-Dpulse.transferTimeoutMs`; a single very slow transfer counts as waiting, so raise it on slow links); the loading screen can be cancelled with Esc or its Cancel button.

Long loads can still exceed a server's configuration timeout. That limitation remains, and the 2026-12-11 result is not a guarantee for larger sets.
