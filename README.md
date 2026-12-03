<div align="center">

# SMP.CUZZILLA<sub>.FUN</sub>

**A two-week Minecraft season. Coming soon.**

[smp.cuzzilla.fun](https://smp.cuzzilla.fun) · no launcher · no IP · no password · no excuses

</div>

---

## What is this?

The real **Minecraft: Java Edition** client, running in a browser tab and joined to a private survival server.
Everyone in the season gets one link. They click **Login with Discord** once and spawn in.
Nothing to install, no server address to type, no "bro what's the IP again" in the group chat for the 40th time.

Everything else is classified. Check [smp.cuzzilla.fun](https://smp.cuzzilla.fun) from time to time.

## How it works

```
browser ──► login page (Discord OAuth) ──► real Java client (WasmGC, in the tab)
                                              │ Minecraft protocol over a WebSocket
                                              ▼
                              gateway bridge ──► Velocity ──► Paper (the world)
                                                        └──► limbo (waiting room)
```

- **Discord is the whitelist.** If you're in the server, you're in the season. Leave the Discord and the game kicks you within minutes.
- **Identity is enforced server-side.** The gateway rewrites the login packet with the name bound to your Discord ID,
  so nobody can log in as someone else, even with a modified client.
- **A locked-down client.** It goes straight into the server: no singleplayer, no server list, no mods. You get settings,
  skins and a curated set of shader and resource packs.
- **Self-hosted** on a homelab, on an ISP that blocks ports 80 and 443 (which explains the non-standard port), with TLS
  via Let's Encrypt DNS-01.
- **Tested in a real browser.** A Playwright suite boots the full stack (fake Discord → gateway → Velocity → Paper)
  and checks the lockdown, reconnects and kicks.

## Stack

| Layer | Tech |
|---|---|
| Client | [webcraft](https://github.com/chiikabu/webcraft) (Minecraft Java 26.3 → WasmGC via TeaVM), with our overlay patches applied at build time |
| Gateway | Python 3.12, aiohttp: Discord OAuth, sessions, WebSocket↔TCP bridge, PROXY protocol v2, skins API |
| Server | Paper (anti-xray, vanilla parity settings), Velocity (modern forwarding), NanoLimbo |
| Infra | Docker Compose, nginx, Let's Encrypt (DNS-01), Cloudflare (DNS + Workers for the teaser site) |
| Tests | pytest, Playwright (Chromium), with the whole stack spun up locally |
| Languages | Python · Java · JavaScript · Bash · a frankly irresponsible amount of YAML |

## Who's cooking

Designed by **cuzzilladaspinna** and built together with **Claude** (Anthropic's AI, running in Claude Code).
The design decisions were made by a human. Most of the code, the test suites and the 3 a.m. debugging of the
TeaVM compiler were done by Claude.

| Claude usage so far (approx.) | |
|---|---|
| Tokens written (code, tests, docs) | ~150–250k |
| Tokens read (context re-read every step) | ~25–50 million, mostly from cache |
| Research agents during client planning | ~530k |

_Updated as the project goes._

## Repo map

```
gateway/   Discord auth + WebSocket bridge (Python)
client/    build pipeline + overlay patches on top of upstream webcraft, Playwright tests
smp/       Paper config        velocity/  proxy config        limbo/  waiting room
nginx/     TLS site + CSP      teaser/    smp.cuzzilla.fun site (Cloudflare Worker)
docs/      plan, decisions, status
```

## Credits & legal

- Client engine: [chiikabu/webcraft](https://github.com/chiikabu/webcraft) (Apache-2.0). We pin a commit and patch on top of it.
- The game client is only served behind a Discord login, to people who own Minecraft: Java Edition. This repo ships no game files: the client is built locally from your own copy of the game.
- Not affiliated with Mojang or Microsoft. Minecraft is a trademark of Mojang Studios.

<div align="center"><sub>it's not a phase, mom. it's a season.</sub></div>
