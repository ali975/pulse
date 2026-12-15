# FAQ

### What is Pulse?

Pulse is an experimental Fabric 26.3 loader. It downloads the mods a Pulse server needs and loads them into the running Minecraft client, during the configuration phase, after the player consents.

### Is Pulse a different launcher?

No. Pulse is installed as a profile in the official Minecraft launcher. You select **Pulse 26.3** and start the game normally.

### Do I need to restart Minecraft to join a Pulse server?

No. Start the Pulse profile as usual; the server's mods load while the game is running. Switching between two versions of the same mod still needs a restart. Some mods also stay loaded until restart for other reasons: they replace an engine part (such as Sodium), their mixins added fields to already loaded classes, they are needed by another mod that stays on, or their mixins added fields to a target class that loaded later. `-Dpulse.keepStructuralMixins=false` opts into the experimental member-preserving switch-off for classes Pulse itself rebuilt.

### Do I have to install the server's mods myself?

No. Pulse downloads the jars you are missing, with your consent, and checks each one with SHA-256. Downloaded files are cached, so a later join that needs the same files does not download them again.

### Is it safe to accept a server's mod list?

Only if you trust the server. Mods are programs and run with the game's permissions. The client shows every mod in a scrollable list with its id, name, version, size and a SHA-256 prefix, and Pulse remembers the SHA-256 hashes you accepted for each server address in `.pulse/trust.json` (only after a successful load). Before loading, each jar's `fabric.mod.json` id and version must match the entry you saw. A matching hash proves which file you received; it does not prove that the mod is safe. `pulse.autoTrust` exists only for automated tests and must never be used for real play.

### What happens when I leave a server?

Leaving changes nothing by itself. The next server's manifest decides. Mods it does not need are switched off (with their jar-in-jar libraries): their mixins are removed from loaded classes, their event listeners and key bindings are removed, and their assets disappear after a resource reload. Switch-off is transactional; an error keeps the mod in its previous state and fails the join cleanly. Mods it needs that were switched off earlier are switched back on from the cache without running their initializers again. A vanilla server or singleplayer world switches every live mod off. Switched-off mods' block/item/entity registry entries stay registered but unused until restart.

### Why is Sodium still loaded after I leave?

Sodium is a renderer plugin, so it replaces an engine part and cannot be switched off in a running game; it stays until restart. The same applies to any mod that replaces an engine part. Other mods can also stay until restart because their mixins added fields to already loaded classes, or because a mod that stays on depends on them.

### Can I switch between two versions of the same mod?

No. Two different versions of the same mod cannot be loaded in one game session. Restart Minecraft to switch versions.

### Can I keep the mods loaded after leaving?

By default, leaving changes nothing, so the mods stay loaded until the next server's manifest switches some of them. Use the JVM flag `-Dpulse.switchOffOnLeave=true` to switch mods off as soon as you leave, or `-Dpulse.neverSwitchOff=true` to keep everything loaded.

### Which versions and platforms are supported?

The verified game setup is Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25 on Windows x64. The installer supports `windows-x64`, `windows-aarch64`, `linux-x64`, `linux-aarch64`, `osx-x64` and `osx-aarch64`, and picks the right runtime automatically; only Windows x64 was run in a real game. The Linux and macOS runtimes were extracted and verified, but the game was not run there. Pulse is experimental and does not claim universal mod compatibility. Forge/NeoForge and mods without a compatible 26.3 Fabric build are not covered; supporting Forge/NeoForge would be a separate loader backend, not a small addition.
