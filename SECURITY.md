# Security Policy

## Reporting a vulnerability

Please do not open a public issue for a security problem. Open a private security advisory on GitHub:

`https://github.com/ali975/pulse/security/advisories/new`

Include:

- the affected Pulse version and Minecraft/Fabric versions;
- your operating system;
- steps to reproduce the problem;
- the impact you believe it has;
- relevant logs, with server addresses and personal data removed.

Please keep the report private while it is investigated.

## Scope

The consent and download path is security critical. Examples of in-scope problems:

- a server can cause a mod to be downloaded or loaded without the player's consent;
- a downloaded jar is loaded even though its SHA-256 does not match the manifest;
- manifest data can make the consent screen show a different mod list from what is loaded;
- accepted hashes in `.pulse/trust.json` are applied to the wrong server or the wrong files (0.2.0 keys trust by normalized server address/port, never the MOTD, and verifies jar metadata before loading);
- the installer accepts a corrupt or substituted runtime archive despite its SHA-512 check;
- the installer writes a launcher profile in a way that damages unrelated profiles.

## Out of scope

- A mod that the player consented to running. Mods are programs; Pulse does not sandbox them. Report malicious mod behaviour to the mod's author and the server owner.
- Misuse of `pulse.autoTrust`. It is for automated tests only and must never be used for real play.
- Problems on versions or platforms outside the game-tested set may not be actionable. The installer supports Windows, Linux and macOS on x64 and ARM, but only Windows x64 was run in a real game.

## Supported versions

Current game testing covers Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and JetBrains Runtime 25. Only Windows x64 was run in a real game; the Linux and macOS runtimes were extracted and verified, but the game was not run there. This is an experimental project.
