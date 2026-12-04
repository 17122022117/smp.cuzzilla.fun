<div align="center">

# SMP.CUZZILLA<sub>.FUN</sub>

**A month-long Minecraft season. Coming soon.**

[smp.cuzzilla.fun](https://smp.cuzzilla.fun) · no launcher · no IP · no password · no excuses

</div>

---

## What is this?

The real **Minecraft: Java Edition** client, running in a browser tab and joined to a private survival server.
Everyone in the season gets one link. They click **Enter with Discord** once and spawn in.
Nothing to install, no server address to type, no "bro what's the IP again" in the group chat for the 40th time.

Everything else is classified. Check [smp.cuzzilla.fun](https://smp.cuzzilla.fun) from time to time.

> **Signal test is open.** Until the season starts, the server is a flat creative test plot, so you can check that your
> browser and connection make the jump. Nothing built there carries over. The link is on the site.
> (Yes, it's lag-machine-proof. Please stop trying.)

## How it works

```
browser ──► login page (Discord OAuth) ──► real Java client (WasmGC, in the tab)
                                              │ Minecraft protocol over a WebSocket
                                              ▼
                              gateway bridge ──► Velocity ──► Paper (the world) + smp-polish
                                                │       └──► limbo (waiting room)
                                                └ smp-return: back from the waiting room by itself

Discord #general ◄──► bot ◄──► the server (chat bridge)        bot ◄── smp.cuzzilla.fun (transmissions)
```

- **Discord is the whitelist.** If you're in the server, you're in the season. Leave the Discord and the game kicks you within minutes.
- **Identity is enforced server-side.** The gateway rewrites the login packet with the name bound to your Discord ID,
  so nobody can log in as someone else, even with a modified client.
- **A locked-down client.** It goes straight into the server: no singleplayer, no server list, no mods. You get settings,
  skins and a curated set of shader and resource packs. The only link the client offers is this repo.
- **Vanilla gameplay, custom polish.** A small Paper plugin of our own (`smp/polish`) plus TAB handle the presentation
  side of the server. Gameplay stays vanilla, and players see no plugin commands beyond the ones meant for them.
- **Never stuck in the waiting room.** If the server restarts, players drop into a limbo ("SIGNAL LOST") and a small
  Velocity plugin of ours (`velocity-return/`) pulls them back the moment it's up again ("SIGNAL RESTORED"). No refresh.
- **A bot that's part of the show.** It's online with a status that counts down, posts each new transmission from
  the site to the Discord without giving anything away, and bridges the Discord chat and the game chat both ways
  (flairs included, pings defused, formatting can't be injected in either direction).
- **A test plot that can't be lagged out.** During the signal test, a guard in smp-polish blocks mobs and explosives,
  caps entities per chunk, cleans hand-made items from modified clients, and freezes redstone that runs too fast.
- **One look everywhere.** The teaser site, the login and error pages, the loading screen and the in-game screens share
  one set of tokens, self-hosted fonts and a strict CSP (`brand/`).
- **Self-hosted** on a homelab, on an ISP that blocks ports 80 and 443 (which explains the non-standard port), with TLS
  via Let's Encrypt DNS-01. The teaser runs on a Cloudflare Worker, so its reveal schedule can't be read from the source.
- **Tested in a real browser.** Around 125 automated tests. A Playwright suite boots the full stack (fake Discord → gateway →
  Velocity → Paper + plugins) and drives the actual game client: lockdown, reconnects, kicks, the waiting-room return,
  the chat bridge, the hidden commands, the GitHub link in the pause menu, and the loading screen.

## Stack

| Layer | Tech |
|---|---|
| Client | [webcraft](https://github.com/chiikabu/webcraft) (Minecraft Java 26.3 → WasmGC via TeaVM), with our overlay patches applied at build time |
| Gateway | Python 3.12, aiohttp: Discord OAuth, sessions, WebSocket↔TCP bridge, PROXY protocol v2, skins API, branded pages |
| Server | Paper, Velocity (modern forwarding), NanoLimbo, TAB + PlaceholderAPI, **smp-polish** (Java 25, Paper API, Gradle, JUnit) |
| Proxy plugin | **smp-return** (Java 25, Velocity API): automatic return from the waiting room |
| Bot | Python 3.12, discord.py, aiohttp: status, transmission posts, chat bridge (RCON into the server) |
| Infra | Docker Compose, nginx, Let's Encrypt (DNS-01), ufw, Cloudflare (DNS + Workers for the teaser site) |
| Tests | pytest, Playwright (Chromium), JUnit, `node --test`, with the whole stack spun up locally |
| Languages | Python · Java · JavaScript · Bash · CSS · a frankly irresponsible amount of YAML |

## Who's cooking

Designed by **cuzzilladaspinna** and built together with **Claude** (Anthropic's AI, running in Claude Code).
The design decisions were made by a human. Most of the code, the test suites and the 3 a.m. debugging of the
TeaVM compiler were done by Claude.

| Claude usage so far (from the Claude Code session logs) | |
|---|---|
| Tokens written (code, tests, docs, commands) | ~920k |
| Tokens read (the context is re-read every step) | ~230 million, 99% of it from cache |
| …of which research subagents | ~80k written, ~20M read |
| Model responses | ~990 |
| Lines in the repo | ~4.3k Python · ~2.9k Java · ~0.9k JavaScript · ~0.7k Bash · ~0.3k CSS |

_Updated as the project goes._

## Repo map

```
gateway/   Discord auth + WebSocket bridge + login pages (Python)
client/    build pipeline + overlay patches on top of upstream webcraft, Playwright tests
smp/       Paper config, plugins/ (TAB config), polish/ (our Paper plugin)
bot/       Discord bot (Python)                            velocity-return/  our Velocity plugin
velocity/  proxy config        limbo/  waiting room        nginx/  TLS site + CSP
brand/     shared fonts, favicon, page CSS                  teaser/ smp.cuzzilla.fun (Cloudflare Worker)
deploy/    one-time homelab root setup                      ops.sh  day-to-day operations
docs/      plan, decisions, status, deploy runbook
```

## Credits & legal

- Client engine: [chiikabu/webcraft](https://github.com/chiikabu/webcraft) (Apache-2.0). We pin a commit and patch on top of it.
- Server plugins: [TAB](https://github.com/NEZNAMY/TAB) by NEZNAMY, [PlaceholderAPI](https://github.com/PlaceholderAPI/PlaceholderAPI) by HelpChat.
- Bot: [discord.py](https://github.com/Rapptz/discord.py) (MIT).
- Fonts: [Anton](https://github.com/googlefonts/AntonFont) and [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono), SIL Open Font License 1.1 (licences in `brand/fonts/`).
- The game client is only served behind a Discord login, to people who own Minecraft: Java Edition. This repo ships no game files: the client is built locally from your own copy of the game.
- Not affiliated with Mojang or Microsoft. Minecraft is a trademark of Mojang Studios.

<div align="center"><sub>it's not a phase, mom. it's a season.</sub></div>
