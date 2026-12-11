# Running a Server

A Pulse server is a normal Minecraft 26.3 Fabric server with `pulse-core` added. It publishes the mods that players need; players run the Pulse client profile.

## Setup

Install on the Minecraft 26.3 server:

- Fabric Loader 0.20.1;
- Fabric API 0.169.0+26.3;
- `pulse-core-0.1.0.jar`.

Put the server's ordinary Fabric mods in `mods/` as usual. Pulse publishes their hashes and streams missing jars during configuration, before Fabric registry synchronization.

Players need Pulse installed. See [Installing Pulse](Installing-Pulse).

## What players receive

- A manifest of the server's ordinary Fabric mods, with SHA-256 hashes.
- The jars the client does not already have. They are streamed during the configuration phase, before Fabric registry synchronization.
- The normal consent screen on the client, showing the exact mod list. No mods are loaded without consent.

Downloaded jars are kept in the client's local cache. A later join that needs the same files can reuse them instead of downloading again.

## What is not sent

Pulse does not send server-only mods or Fabric API modules.

- Server-only mods are mods that only make sense on the server, so they are not client content.
- Fabric API modules (`fabric-*` jars) are left out because the client installer already provides the matching Fabric API.

## Long loads

On 2026-12-11 the eight-mod first join had a live load of 2.965 s (4.236 s total), and the connection stayed open. Keepalive replies are sent from the network thread, which helps keep the connection open while mods are loading.

A much larger mod set can still exceed a server's configuration timeout. The 2026-12-11 result is a verified case, not a guarantee.

## A note on trust

Accepting a server manifest means running the server's code. Only put mods on your server that you would ask a player to run, and tell players what the server sends. The client shows the list and asks before loading.
