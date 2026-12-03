# Branding: smp.cuzzilla.fun

Every surface should feel like it was built for this one server, not like a generic Minecraft host.
The name is always **smp.cuzzilla.fun**, never bare "cuzzilla.fun" (that domain hosts the owner's other servers).
The Discord server carries the same name.
This file is public: no player names, inside jokes or dates here (those live in gitignored `teaser/private/`).

## Surfaces
| Surface | Where | Status |
|---|---|---|
| Teaser site | `teaser/` → https://smp.cuzzilla.fun (Cloudflare Worker) | live |
| GitHub repo | README.md | live (deliberately low-key) |
| Login / auth | gateway login page, error + kick pages | planned |
| Client | page title, favicon, loading splash, SmpScreen, a "smp.cuzzilla.fun on GitHub" button | planned |
| Server | MOTD, limbo screen, tab list, chat, join/leave/death messages | planned (brainstorm with owner) |

## Visual language (from the teaser)
- Mood: cinematic announcement. Black void, drifting smoke and dust, a single cold light, slow camera moves.
- Colour tokens: void `#050607`, iron `#9aa3a8`, doom green `#4f7a52` → glow `#8fd19e`, text `#e9ecef`, ember accent `#c8a24a`.
- Type: heavy condensed caps for titles (Google Font: "Anton"/"Oswald"), small mono for timers/terminal text ("JetBrains Mono").
- Wordmark: `SMP.CUZZILLA.FUN` all caps, wide letter-spacing; `SMP.` in the glow green, `.FUN` slightly dimmer.
- Original assets only: no third-party film logos, fonts, music or sound effects; sounds are synthesized with WebAudio.

## Rules
- Reuse the same tokens on every surface (teaser, login page, client splash) so it reads as one product.
- The client's only external link is the GitHub repo (exact URL, `noopener`), covered by client/test lockdown tests.
- Server features must stay vanilla-feeling: polish (tab, chat, small stats), not gameplay changes.

## Server polish backlog (to brainstorm with the owner)
- Tab list (TAB plugin by NEZNAMY): branded header/footer, ping, online count, per-player playtime and death count.
- Stats: deaths via the vanilla `deathCount` scoreboard objective (no plugin), or PlaceholderAPI + Statistic expansion for
  formatted playtime (`%statistic_time_played%`).
- Chat: custom format (name colours, optional nickname flair), branded join/leave lines, personalised messages.
- MOTD + NanoLimbo waiting room text in the brand voice.
- Every plugin: commands hidden via `ops.sh perms` (LuckPerms negations for `tab.*`, `placeholderapi.*`, …) + command audit.
