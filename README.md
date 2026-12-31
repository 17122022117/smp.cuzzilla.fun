<div align="center">

# SMP.CUZZILLA.FUN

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

## Intercepted

<table>
<tr>
<td width="50%"><img src="docs/img/signal-acquired.jpg" alt="" width="100%"><br><sub><i>signal acquired</i></sub></td>
<td width="50%"><img src="docs/img/feeling-lucky.jpg" alt="" width="100%"><br><sub><i>odds are posted. nobody reads them.</i></sub></td>
</tr>
<tr>
<td width="50%"><img src="docs/img/youve-got-mail.jpg" alt="" width="100%"><br><sub><i>someone left you something.</i></sub></td>
<td width="50%"><img src="docs/img/you-can-look.jpg" alt="" width="100%"><br><sub><i>you can look.</i></sub></td>
</tr>
</table>

<p align="center"><img src="docs/img/this-is-a-browser-tab.jpg" alt="" width="100%"><br><sub><i>this is a browser tab.</i></sub></p>

## How it works

```
browser ──► login page (Discord OAuth) ──► real Java client (WasmGC, in the tab)
                                              │ Minecraft protocol over a WebSocket
                                              ▼
                              gateway bridge ──► Velocity ──► Paper (the world) + smp-polish
```

- **Discord is the whitelist.** If you're in the server, you're in the season. Leave the Discord and the game kicks you within minutes.
- **Identity is enforced server-side.** The gateway rewrites the login packet with the name bound to your Discord ID,
  so nobody can log in as someone else, even with a modified client.
- **A locked-down client.** It goes straight into the server: no singleplayer, no server list, no mods.
- **Vanilla gameplay.** Players see no plugin commands beyond the ones meant for them.
- **Self-hosted** on a homelab, with TLS via Let's Encrypt DNS-01. The teaser runs on a Cloudflare Worker, so its reveal
  schedule can't be read from the source.
- **Tested in a real browser.** A Playwright suite boots the whole stack and drives the actual game client.

Everything else is classified.

## Stack

| Layer | Tech |
|---|---|
| Client | [webcraft](https://github.com/chiikabu/webcraft) (Minecraft Java 26.3 → WasmGC via TeaVM), with our overlay patches applied at build time |
| Gateway | Python 3.12, aiohttp, Pillow: Discord OAuth, sessions, WebSocket↔TCP bridge, PROXY protocol v2 |
| Server | Paper, Velocity (modern forwarding), NanoLimbo, TAB + PlaceholderAPI, LuckPerms, Chunky, squaremap, **smp-polish** (Java 25, Paper API, Gradle, JUnit + JaCoCo) |
| Proxy plugin | **smp-return** (Java 25, Velocity API): automatic return from the waiting room, newest tab wins |
| Bot | Python 3.12, discord.py, aiohttp |
| Infra | Docker Compose, nginx, Let's Encrypt (DNS-01), ufw, Cloudflare (DNS + Workers for the teaser site and an outside uptime probe) |
| Tests | pytest, Playwright (Chromium), JUnit, `node --test`, with the whole stack spun up locally |
| Languages | Python · Java · JavaScript · Bash · CSS · a frankly irresponsible amount of YAML |

## Who's cooking

Designed by **cuzzilladaspinna** and built together with **Claude** (Anthropic's AI, running in Claude Code).
The design decisions were made by a human. Most of the code, the test suites and the 3 a.m. debugging of the
TeaVM compiler were done by Claude.

| Claude usage so far (from the Claude Code session logs) | |
|---|---|
| Tokens written (code, tests, docs, commands) | 56.9 million+ |
| Tokens read (the context is re-read every step) | 14.4 billion+, ~95% of it from cache |
| …of which subagents (research, reviews, parallel builders and testers) | ~50.5M written, ~11.3B read |
| Model responses | 63,300+ |
| Lines in the repo | ~107.0k Python · ~187.0k Java · ~3.6k JavaScript · ~1.8k Bash · ~0.6k CSS |

_Updated as the project goes. The "+" is honest: a few days of session logs weren't kept, so those sessions aren't counted._

## Repo map

```
gateway/   Discord auth + WebSocket bridge + login pages (Python)
client/    build pipeline + overlay patches on top of upstream webcraft, Playwright tests
smp/       Paper config, plugins/ (TAB config), polish/ (our Paper plugin)
bot/       Discord bot (Python)                            velocity-return/  our Velocity plugin
velocity/  proxy config        limbo/  waiting room        nginx/  TLS site + CSP
museum/, kitpvp/, fps/, race/, brawl/, plots/  side servers' config
tools/     operations helpers
cars/      vehicle physics + netcode (shared by server and client)
brand/     shared fonts, favicon, page CSS                  teaser/ smp.cuzzilla.fun (Cloudflare Worker)
deploy/    one-time homelab root setup                      ops.sh  day-to-day operations
heartbeat/ outside uptime probe (Cloudflare Worker)         docs/   plan, decisions, status, deploy runbook
```

## Credits & legal

- Client engine: [chiikabu/webcraft](https://github.com/chiikabu/webcraft) (Apache-2.0). We pin a commit and patch on top of it.
- Server plugins: [TAB](https://github.com/NEZNAMY/TAB) by NEZNAMY, [PlaceholderAPI](https://github.com/PlaceholderAPI/PlaceholderAPI) by HelpChat, [squaremap](https://github.com/jpenilla/squaremap) by jpenilla, [LuckPerms](https://github.com/LuckPerms/LuckPerms) by lucko, [Chunky](https://github.com/pop4959/Chunky) by pop4959,
  [FastAsyncWorldEdit](https://github.com/IntellectualSites/FastAsyncWorldEdit) by IntellectualSites (on the plot server).
- Optional packs, downloaded by each player's browser straight from Modrinth (never re-hosted here):
  [Complementary Reimagined](https://modrinth.com/shader/complementary-reimagined),
  [MakeUp Ultra Fast](https://modrinth.com/shader/makeup-ultra-fast-shaders),
  [Miniature Shader](https://modrinth.com/shader/miniature-shader),
  [Fast Better Grass](https://modrinth.com/resourcepack/fast-better-grass),
  [Better Leaves](https://modrinth.com/resourcepack/better-leaves),
  [Default Dark Mode](https://modrinth.com/resourcepack/default-dark-mode),
  [Faithful 32x](https://modrinth.com/resourcepack/faithful-32x). All credit to their authors.
- KitPvP map: "Simple KitPvP" by iHasTechno (map files not in this repo).
- Brawl: a remake of "Super Craft Bros: Brawl" by SethBling (January 2013), on his original map (map files not in this repo).
- Cars: Immersive Vehicles Official Content Pack by DonBruce64 and the Immersive Vehicles team, and Official Automobile
  Pack by Mr_Mulle and the Immersive Vehicles team. Used with the authors' permission on this private server only
  (none of their files are in this repo).
- Gateway + bot: [aiohttp](https://github.com/aio-libs/aiohttp) (Apache-2.0), [Pillow](https://github.com/python-pillow/Pillow) (MIT-CMU), [discord.py](https://github.com/Rapptz/discord.py) (MIT).
- Fonts: [Anton](https://github.com/googlefonts/AntonFont) and [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono), SIL Open Font License 1.1 (licences in `brand/fonts/`). The drift points
  use [Arimo](https://github.com/googlefonts/arimo) and [Noto Sans Arabic](https://github.com/notofonts/arabic) where a device has no Arial (same licence).
- The game client is only served behind a Discord login, to people who own Minecraft: Java Edition. This repo ships no game files: the client is built locally from your own copy of the game.
- Not affiliated with Mojang or Microsoft. Minecraft is a trademark of Mojang Studios.

<div align="center"><sub>it's not a phase, mom. it's a season.</sub></div>
