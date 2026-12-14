# Compatibility

This page records what was actually verified. It is not a list of every mod that might work, and it is not a universal compatibility claim.

## Test environment

All game tests used Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25.0.4 with `-XX:+AllowEnhancedClassRedefinition` and the Pulse agent. The game tests ran on Windows x64.

## Verified mods

| Date | Test | Mods and versions | Mixins | Loaded classes rebuilt | Load errors | Live load | Total |
|---|---|---|---|---|---|---|---|
| 2026-12-09 | Lithium | Lithium 0.26.6+mc26.3 | 287 in 3 configs | 109 | 0 | 15.209 s | 16.478 s |
| 2026-12-09 | Sodium | Sodium 0.9.4+mc26.3 | 371 in 6 configs | 174 | 0 | 25.400 s | 27.051 s |
| 2026-12-09 | Eight-mod join | AppleSkin 3.0.10, JEI 31.25.0.136, MezzConfig 0.7.3, Lithium 0.26.6, Sodium 0.9.4 and three synthetic mods | 390 in 9 configs | 191 | 0 | 26.535 s | 27.826 s |
| 2026-12-11 | Eight-mod join, batch redefinition | AppleSkin 3.0.10, JEI 31.25.0.136, MezzConfig 0.7.3, Lithium 0.26.6, Sodium 0.9.4 and three synthetic mods | not recorded | 196 | 0 | 2.965 s | 4.236 s |
| 2026-12-15 | Pulse 0.2.0 eight-mod join (empty cache) | same eight mods | 390 in 9 configs | 196 | 0 | 4.419 s | 6.360 s |
| 2026-12-15 | Hop B (three synthetic mods) | AppleSkin switched off; JEI/MezzConfig/Lithium/Sodium stay on | — | 8 rebuilt | 0 | — | — |
| 2026-12-15 | Hop back to A (reactivation) | AppleSkin switched back on | — | 8 rebuilt | 0 | 1.489 s | 3.323 s |
| 2026-12-15 | Local load (no server), nested + abstract mixins | lambdynamiclights 4.13.1, PresenceFootsteps 1.15.0 and 7 nested libraries (spruceui, kirin, yumi_*, pridelib, lambdynlights_api) | 49 in 8 configs | 52 | 0 | 1.9 s | — |
| 2026-12-15 | Local load (no server), nested jar | balm 26.3.0.4 and nested kuma_api | 55 in 5 configs | 35 | 0 | 1.5 s | — |
| 2026-12-15 | Compat scan | iris 1.12.3+26.3 (with sodium 0.9.4) | — | — | — | rejected cleanly (enum extension: StartupOnly) | — |
| 2026-12-15 | Compat scan | jade 26.3.5+fabric | — | 51 | 0 | 1.902 s | 3.094 s |
| 2026-12-15 | Local load, Kotlin | fabric-language-kotlin 1.14.4+kotlin.2.5.0, libIPN 6.9.0, InventoryProfilesNext 2.3.8 (FLK's 13 nested Kotlin libs) | 23 in 2 configs | 20 | 0 | 1.1 s | — |

The 2026-12-09 eight-mod join also recorded five registry entries and 40 late key mappings. JEI's inventory overlay was visible in the running game; the screenshot was inspected, not just the mod list.

On 2026-12-11 all rebuilt classes were redefined in one batch. The eight-mod first join rebuilt 196 classes with a live load of 2.965 s (4.236 s total), and 49 existing `BlockEntityType` objects received Sodium's render-predicate array. The 2026-12-09 and 2026-12-11 rows are earlier records (the Lithium and Sodium totals include the synthetic test mods loaded alongside them). The 2026-12-15 rows are the 0.2.0 result: a fresh-cache join downloaded all jars through the bounded transfer path, then hopped A → A → B → A in one client process with 0 load errors and no more mods staying on than in the 2026-12-11 run.

## Consent test

The consent test used the three synthetic mods and ran without `pulse.autoTrust`. It captured the real consent screen, pressed **Load and join**, saved the accepted SHA-256 hashes in `trust.json`, loaded all three mods and entered the world. In the 2026-12-15 0.2.0 run the trust entry was keyed by the normalized server address (`server:localhost:25566`), not the MOTD, and was written only after a successful load; the screen showed id, version, size and hash prefix for each mod.

## Known limits

These limits come from the README and the test record:

- Only Minecraft 26.3 and Fabric are covered. The installer supports `windows-x64`, `windows-aarch64`, `linux-x64`, `linux-aarch64`, `osx-x64` and `osx-aarch64`; only Windows x64 was run in a real game. The Linux and macOS runtimes were extracted and verified, but the game was not run there.
- Only the mods and interactions listed on this page were verified. Other mods may work, but they have not been tested.
- Mixins that would add fields to an already loaded enum are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test): redefining an enum with a new layout corrupts its constants.
- Pulse initializes late-mixin static fields, and instance fields of registered objects (blocks, items, block entity types, …). Other objects created before a mixin arrived can still need individual adapters.
- Very long loads can still exceed a server's configuration timeout.
- Forge/NeoForge and mods without a compatible 26.3 Fabric build are not covered. Supporting Forge/NeoForge would be a separate loader backend, not a small addition.
- Create had no Fabric 26.3 version in the Modrinth API response at test time and was not tested.

## Moving between servers

Leaving a server changes nothing. The next server's manifest decides:

- mods it does not need are switched off: their mixins are taken out of the loaded classes, their Fabric event listeners and key bindings are removed, and their assets disappear after a resource reload;
- mods it needs that were switched off earlier are switched back on from the cache, without running their initializers again (measured: 316 ms and 568 ms in two runs);
- a vanilla server or singleplayer world switches every live mod off.

Switch-off is all-or-nothing per mod. A mod stays on until restart when:

- it replaces an engine part (renderer plugins such as Sodium);
- its mixins added fields to classes that are already loaded (Lithium and JEI in the test), because those fields cannot be taken away from a running class;
- a mod that stays on depends on it (MezzConfig for JEI).

Block, item and entity registry entries stay registered (unused) until restart. Two different versions of the same mod cannot be loaded in one session; switching versions needs a restart.

`-Dpulse.switchOffOnLeave=true` switches mods off as soon as you leave; `-Dpulse.neverSwitchOff=true` keeps everything loaded. `-Dpulse.keepStructuralMixins=false` opts into the experimental member-preserving switch-off for classes Pulse itself rebuilt; a target class loaded later still keeps its mod on until restart. Switch-off and switch-on are transactional: an error leaves the mod in its previous state and fails the join cleanly.

TESTING.md records the flow on 2026-12-11: server A (eight mods) → A again (nothing to do) → server B (three synthetic mods) → A again. AppleSkin switched off at B; at A it was switched back on in 316 ms. JEI, Lithium, MezzConfig and Sodium stayed on for the reasons above.

The table above is a record of specific runs, not a support matrix. A successful launch alone does not show that every feature of a mod works; the tests checked in-game results such as Sodium's renderer and JEI's inventory overlay. The 2026-12-15 local-load rows exercised nested jar extraction and constructor catch-up for abstract mixins (`spruceui`'s `$self()` constructor and `kirin`'s Minecraft-superclass mixin) on existing `Screen` objects: 18 field values were copied onto the two existing screens with no load errors and no rendering exception afterwards.
