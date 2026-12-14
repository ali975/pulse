# Security and Consent

Pulse asks before it runs a server's mods. This page explains what that decision means and what Pulse checks.

## Mods are programs

A Fabric mod can do anything the game can do. It runs in the same process, with the same permissions and the same access to your files and network. Accepting a server manifest is therefore a trust decision about the server, not a formality.

Pulse does not make an untrusted mod safe. It gives you the information and the choice.

## The consent screen

The client shows every mod the server wants to load, as a scrollable list with its mod id, name, version, size and a SHA-256 prefix. The title is the connection's real server address, not the server-controlled MOTD. You can accept with **Load and join** or decline.

- Accept only if you trust the server and the mods it lists.
- Declining means the server's mods are not loaded.

## trust.json

Pulse remembers the SHA-256 hashes you accepted for each server **address and port** (normalized from the server entry or the connection; never the MOTD) in `.pulse/trust.json`. Entries are written only after the mods loaded successfully, so a failed or rejected server cannot poison the trust file.

This file is a record of your decisions. It is not a safety rating for a mod, and it does not make a server trustworthy.

## What Pulse verifies

- The server manifest lists the mods and their SHA-256 hashes; malformed ids, hashes, sizes and absurd entry counts are rejected while decoding.
- Every downloaded jar is checked against the hash in the manifest before it is cached, and again before it is loaded.
- The jar's own `fabric.mod.json` id and version must match the manifest entry that was shown on the consent screen; otherwise the load is refused.
- File payloads are only decoded for files the client requested, up to the declared size, and never before consent (Fabric's payload decode predicate).
- Data sent to the server does not include local mod versions or filesystem paths in error messages.
- Accepted hashes are stored per server address in `.pulse/trust.json`.

A hash match proves that the file is the one the server listed. It does not prove that the code is safe. The server controls both the jar and the hash it publishes.

## `pulse.autoTrust`

`pulse.autoTrust` exists only for automated tests. It lets test runs proceed without a person using the consent screen.

It must never be used for real play. A real session should always make the trust decision on the consent screen. The verified consent test ran without `pulse.autoTrust`.

## Installer integrity

The installer downloads the pinned JetBrains Runtime and checks its SHA-512 before use. A corrupt archive is rejected before any live game file is replaced or a launcher profile is written. Archive extraction refuses paths and symbolic-link chains that escape the extraction root and caps entry counts and expanded sizes. The Fabric Meta profile is validated (expected id/game/main class, allowed library hosts, checksums, no unexpected fields or dangerous JVM arguments such as `-javaagent`) before it is installed. This is separate from the per-mod SHA-256 checks.

## Reporting a security problem

Do not open a public issue for a vulnerability. See `SECURITY.md` in the repository for the private reporting process.
