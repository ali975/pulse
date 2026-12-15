# Installing Pulse

Pulse is installed into an isolated game directory and added to the official Minecraft launcher as a profile. You do not replace your launcher.

## Before you install

- Minecraft 26.3. This is the only version covered by the current tests.
- The installer supports `windows-x64`, `windows-aarch64`, `linux-x64`, `linux-aarch64`, `osx-x64` and `osx-aarch64`, and picks the matching JetBrains Runtime automatically. Only Windows x64 was run in a real game; the Linux and macOS runtimes were extracted and verified, but the game was not run there.
- Java 17 or newer to run the installer. Building Pulse itself needs Java 25.
- Network access to download the pinned JetBrains Runtime and the Fabric profile on first install. A local runtime archive (the platform's `.zip` or `.tar.gz`) can replace the runtime download; re-running an installed setup reuses the runtime and a valid Fabric profile without network access.
- The installer jar: download `pulse-installer-0.2.0.jar` from [GitHub Releases](https://github.com/ali975/pulse/releases/tag/v0.2.0), or build it from source with [Building from Source](Building-from-Source). The local build artifact is `installer/build/libs/pulse-installer-0.2.0.jar`.

## Run the installer with the GUI

```powershell
java -jar pulse-installer-0.2.0.jar
```

The installer:

1. creates an isolated `pulse` game directory inside your Minecraft directory;
2. installs Pulse, its agent and Fabric API there;
3. downloads and SHA-512-verifies the pinned JetBrains Runtime 25 for the detected platform (25.0.4 in the verified setup);
4. downloads Fabric Loader 0.20.1's official 26.3 profile from Fabric Meta (or reuses an already validated copy) and validates it before use;
5. adds **Pulse 26.3** to `launcher_profiles.json`, preserving other profiles and writing `.pulse-backup` once, before the first Pulse change.

## Select the profile

1. Open the official Minecraft launcher.
2. Select **Pulse 26.3**.
3. Start the game.

Do not copy the agent into `mods/`. The profile already configures the agent and enhanced-redefinition JVM arguments.

The first launch starts Minecraft with the Pulse profile. Server mods arrive later, when you join a Pulse server.

## Command-line installation

For an unattended or isolated installation:

```powershell
java -jar pulse-installer-0.2.0.jar --cli --minecraft-dir C:\path\to\test-minecraft
```

| Option | What it does |
|---|---|
| `--cli` | Runs the installer without the Swing window. |
| `--minecraft-dir <path>` | Installs into the given Minecraft directory instead of the default one. The README example uses an isolated test directory. |
| `--platform <id>` | Test-only option that selects one of the platform IDs listed above instead of auto-detection. |
| `--runtime-archive <path>` | Uses a local copy of the pinned runtime archive (the selected platform's `.zip` or `.tar.gz`) instead of downloading it. Its SHA-512 is still enforced. |

Without `--minecraft-dir`, the installer uses `%APPDATA%\.minecraft` on Windows, `~/Library/Application Support/minecraft` on macOS and `~/.minecraft` on Linux.

Re-running the installer reuses the installed runtime and a valid Fabric profile, keeps the original `.pulse-backup`, and verifies a supplied `--runtime-archive` even when the runtime is already installed. Without arguments in a headless environment the installer prints help and exits instead of installing into the default directory.

## Join a server

1. Start the **Pulse 26.3** profile.
2. Join a Pulse server.
3. Read the mod list on the consent screen.
4. Choose **Load and join** if you trust the server.

See [Security and Consent](Security-and-Consent) before accepting a server you do not control.

## Uninstall

1. Remove the **Pulse 26.3** profile in the official launcher.
2. Delete the `pulse` folder inside your Minecraft directory.
3. Delete the runtime folder `runtime/jbr-25.0.4-…` inside that Minecraft directory. A downloaded runtime archive and stale `.pulse-jbr-*` temporary folders are removed by the installer itself after a successful extraction (a user-supplied `--runtime-archive` is left alone).

On Windows, the default directory makes these `.minecraft/pulse` and `.minecraft/runtime/jbr-25.0.4-…`. If you used `--minecraft-dir`, delete them inside that directory instead.

The `pulse` folder holds Pulse, its agent and Fabric API; the installer preserves your other launcher profiles.
