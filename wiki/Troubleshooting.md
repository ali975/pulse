# Troubleshooting

## Pulse reports a version conflict

**What it means:** the same mod is already loaded in a different version. Pulse cannot have two versions of one mod in the same game session.

**What to do:** restart Minecraft, then join the server whose version you want. If you switch between servers that need different versions, expect one restart per switch. Pulse also validates declared `conflicts`/`breaks` against installed and already loaded mods, so an incompatible live load is refused with a clear error instead of being applied.

## A mod says it stays on until restart

**What it means:** switch-off is all-or-nothing per mod: a mod is switched off completely or not at all, and a failed switch-off/switch-on rolls back and reports an error instead of leaving a half-switched mod. A mod stays on until restart when:

- it replaces an engine part, such as a renderer plugin like Sodium;
- its mixins added fields to classes that are already loaded (Lithium and JEI in the test), because those fields cannot be taken away from a running class;
- a mod that stays on depends on it (MezzConfig for JEI);
- its mixins added fields to a target class that loaded after the mod arrived.

**What to do:** this is expected. Restart Minecraft if you need that mod gone. Its block, item and entity registry entries also stay registered but unused until restart. `-Dpulse.keepStructuralMixins=false` opts into the experimental member-preserving switch-off for classes Pulse itself rebuilt; classes loaded later still stay on.

## The loading screen is stuck or times out

Waiting for mod files times out after 120 seconds without a complete file and reports `Timed out waiting for … file(s)`. On a slow link a single large jar can take longer than that; raise `-Dpulse.transferTimeoutMs=<ms>` or press **Cancel** / Esc on the loading screen to stop waiting. A failed join closes the connection after at most five seconds if the server does not close it first.

## I accepted a server but it asks again

Trust is keyed by the server's address and port (normalized), not by its MOTD. Editing a server's address or connecting through a different hostname asks for consent again. To forget all remembered choices, delete `.pulse/trust.json` in the Pulse game directory.

## Consent was declined

If you decline the consent screen, the server's mods are not downloaded or loaded, and you cannot use that server's mod set in that session.

Reconnect and choose **Load and join** only if you trust the server. If you do not trust it, do not accept.

## Integrity check failed

Pulse rejected a downloaded jar because its SHA-256 did not match the server manifest.

- Retry the join. An interrupted or damaged download can produce a mismatch.
- If the same file keeps failing, ask the server owner to verify the jar and the manifest.
- Do not try to bypass the check. A matching hash is what ties the downloaded file to the file the server listed.

## "loaded too early" in the Mixin log

This line is expected. Pulse registers mixin configurations after Minecraft has started, and Mixin logs `loaded too early` while that happens. Pulse then rebuilds the affected targets. The exception is loaded enums whose mixins would add fields; those are left alone and logged as `Not rebuilding enum …`.

The verified reports contain zero load errors despite these lines. Only investigate if the game crashes or the Pulse report lists actual load errors.

## "Not rebuilding enum …" in the log

This line is expected. Mixins that would add fields to an already loaded enum are not applied until restart (Lithium's and Sodium's `Direction` mixins in the test), because redefining an enum with a new layout corrupts its constants. Those mixins apply after a restart.

## The game crashes with `ciMethod.cpp` / "old method not detected"

This is a JetBrains Runtime 25.0.4 C2 compiler bug that can be triggered after Pulse's enhanced class redefinition, most reliably with Entity Model Features (EMF): EMF's 104 mixins rebuild 95 loaded classes, and JBR's enhanced redefinition also marks 1095 indirectly affected classes; a later C2 compilation then aborts with `Internal Error (ciMethod.cpp:749) guarantee(CURRENT_THREAD_ENV->jvmti_state_changed()) failed: old method not detected`. Pulse's mixin application reports 0 errors before the VM crash. It is a runtime limitation rather than a Pulse mixin failure: restart without EMF/ETF or wait for a fixed JBR build. `TESTING.md` and `GECE-NOTLARI.md` record the reproduction.

## Loads are slow or the server times out

On 2026-12-11 the eight-mod first join had a live load of 2.965 s (4.236 s total). Keepalive replies are sent from the network thread, so the connection can stay open during the load. The window keeps processing events during a load, so Windows no longer marks the game "Not responding".

A much larger mod set can still exceed the server's configuration timeout. The 2026-12-11 result is not a guarantee. If a load repeatedly times out, the server's mod set is larger than its configuration timeout allows in practice.

## Getting help

Include:

- Minecraft, Pulse, Fabric Loader and Fabric API versions;
- the server's mod list and versions, if the problem happens on join;
- the launcher log, `latest.log`, any crash report and any Pulse report;
- exact steps, and whether the problem happens on first join or after switching servers.

Use the bug report template for loader, installer or client/server problems, and the mod compatibility template for a specific mod. Remove server addresses and other secrets before posting. For security problems, follow `SECURITY.md` instead of opening a public issue.
