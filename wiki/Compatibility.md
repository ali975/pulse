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

## 0.2.0 compatibility scan (38 rows, 2026-12-15)

`tools/compat-scan.ps1` started a dedicated server per mod (with required Modrinth/jar dependencies), joined with a Pulse dev client, watched the live load and saved a screenshot. Environment: Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3, JBR 25.0.4 b508.27, Windows x64. Summary: **36 OK, 2 FAIL**.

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
| `iris` | iris 1.12.3+26.3-fabric; sodium mc26.3-0.9.4-fabric | **FAIL** | clean rejection (StartupOnly: enum constant) |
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
| `entity-model-features` | entity-model-features 3.3.16-fabric-26.3; entitytexturefeatures 7.2.9-fabric-26.3 | **FAIL** | JBR 25.0.4 C2 crash (old method not detected); 0 Pulse mixin errors |
| `xaeros-world-map` | xaeros-world-map fabric-26.3-1.47.3 | **OK** | ok: 2 mods, 4 registry entries, 22 classes rebuilt, load 2311 ms, total 3484 ms |
| `zoomify` | zoomify 2.17.2+mc26.3; fabric-language-kotlin 1.14.4+kotlin.2.5.0; yacl 3.9.12+26.3-fabric | **OK** | ok: 24 mods, 0 registry entries, 12 classes rebuilt, load 1875 ms, total 3219 ms |
| `jade` | jade 26.3.5+fabric | **OK** | ok: 1 mods, 1 registry entries, 51 classes rebuilt, load 1450 ms, total 2624 ms |

Newly fixed or verified after the initial scan:

- **Sodium Extra**: existing animation states are paired with their sprites in atlas order; both Sodium Extra's sprite link and Sodium's `parent` field are filled (63 states / 63 parents).
- **FerriteCore**: existing block-state groups are initialized per owning block (1286 groups / 35 723 states).
- **c2me-fabric**: Mixin transformer/processor lock order prevents a deadlock with mod worker threads; mixin inner classes used by static initializers are aliased. Local load: 214 mixins / 21 configs, 94 classes rebuilt; end-to-end scan OK with 29 live mods.
- **Xaero's Minimap**: Fabric API's picture-in-picture renderer registry is reopened for late mods and the new renderers are added to the running GUI renderer.
- **Xaero's World Map**: a finished but fading startup `LoadingOverlay` is cleared before the late resource reload, so quick-play does not defer loading `vanilla_states.dat`.
- **Zoomify**: verified OK with Fabric Language Kotlin and YACL (24 live mods).
- **iris**: intentionally rejected as startup-only (`GpuFormat` enum extension; `StartupOnly`).
- **entity-model-features**: 104 mixins in 2 configs and 95 classes rebuilt by Pulse with 0 errors, then a JBR C2 crash (`ciMethod.cpp:749`) after enhanced redefinition propagated to 1095 classes. This is a JBR 25.0.4 runtime bug; attempted on this runtime only.

## Known limits

These limits come from the README and the test record:

- Only Minecraft 26.3 and Fabric are covered. The installer supports `windows-x64`, `windows-aarch64`, `linux-x64`, `linux-aarch64`, `osx-x64` and `osx-aarch64`; only Windows x64 was run in a real game. The Linux and macOS runtimes were extracted and verified, but the game was not run there.
- Only the mods and interactions listed on this page were verified. Other mods may work, but they have not been tested.
- Mixins that would add fields to an already loaded enum are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test): redefining an enum with a new layout corrupts its constants.
- Pulse initializes late-mixin static fields (including mixin inner classes and record targets) and instance fields of objects reachable from the registries and client; `@Shadow` instance fields use a reflection bridge. Constructor hooks with primitive arguments or captured locals and `<clinit>` handlers taking more than a CallbackInfo are not replayed. A few mods needed dedicated adapters for state created before their mixin arrived (FerriteCore fast maps, Sodium Extra/Sodium animation links, Xaero minimap picture-in-picture registration, and Xaero world map resource reload under quick play).
- Entity Model Features / Entity Texture Features live-load without Pulse mixin errors, but JBR 25.0.4 b508.27's C2 compiler crashes after enhanced redefinition (`ciMethod.cpp:749`, "old method not detected"). This is a JVM/runtime limit, not a Pulse compatibility fix yet.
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
