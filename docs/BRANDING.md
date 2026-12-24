# Branding: smp.cuzzilla.fun

Every surface should feel like it was built for this one server, not like a generic Minecraft host.
The name is always **smp.cuzzilla.fun**, never bare "cuzzilla.fun" (that domain hosts the owner's other servers).
The Discord server is a friend's existing server with its own name: not branded, never called smp.cuzzilla.fun. Pages
name it via `GUILD_NAME` (homelab .env only).
This file is public: no player names, inside jokes or dates here (those live in gitignored `teaser/private/`).

## Surfaces
| Surface | Where | Status |
|---|---|---|
| Teaser site | `teaser/` → https://smp.cuzzilla.fun (Cloudflare Worker) | live |
| GitHub repo | README.md | live (deliberately low-key) |
| Login / auth | gateway login + error pages (`brand/gate.css`, strict CSP, self-hosted fonts) | built |
| Client | page title, favicon, loading splash (`client/smp-brand.css`), SmpScreen wordmark; map + GitHub links via pause → Server Links… | built |
| Server | TAB tab list, chat + flair, /stats, milestone lines (smp-polish); MOTD | built (limbo text open) |

## Visual language (from the teaser)
- Mood: cinematic announcement. Black void, drifting smoke and dust, a single cold light, slow camera moves.
- Colour tokens: void `#050607`, iron `#9aa3a8`, doom green `#4f7a52` → glow `#8fd19e`, text `#e9ecef`, ember accent `#c8a24a`, blood `#c0504d` (muted, errors, danger).
- Type: heavy condensed caps for titles (Google Font: "Anton"/"Oswald"), small mono for timers/terminal text ("JetBrains Mono").
- Wordmark: `SMP.CUZZILLA.FUN` all caps, wide letter-spacing; `SMP.` in the glow green, `.FUN` slightly dimmer.
- Original assets only: no third-party film logos, fonts, music or sound effects; sounds are synthesized with WebAudio.

## Rules
- Reuse the same tokens on every surface (teaser, login page, client splash) so it reads as one product.
- The client UI's only links are our web map (/map/, behind the same Discord login) and the GitHub repo: vanilla server
  links sent by smp-polish (pause → Server Links…),
  opened through vanilla's confirm screen with `noopener,noreferrer`. Covered by client/test/test_polish.py. (Links players paste
  in chat still work through the same confirm screen, as the lockdown plan allows.)
- Shared assets live in `brand/` (fonts, favicon, gateway CSS); the teaser keeps its own copies.
- Server features must stay vanilla-feeling: polish (tab, chat, small stats), not gameplay changes.

## Server polish (decided 2026-12-03, details in DECISIONS.md)
- Tab list (TAB): wordmark header + brand line; rows `name ☠ deaths ⏱ playtime ping`; footer `DAY n / <length> · online · ping`.
- Deaths under name tags; `/stats [player]` in chat.
- Chat: `[SMP] ✦flair✦ name » msg`, with a hover card (flair, deaths, playtime, first-join day). Players pick flair with `/flair`.
- Milestone broadcasts (deaths, playtime, season firsts, daily title at 21:00, daily.zone): the lines are inside jokes, kept in gitignored `smp/private/`.
- Every plugin: commands hidden via `ops.sh perms`, plus a command audit.

## Two registers (review DOC-23, 2026-12-13)
- In game and in Discord: lowercase, "·"-separated, ▚-led, brand colour tags only.
  One exception (owner 2026-12-21): lucky block rarity labels use CS2-like tier colours (`<tier-common>` `#b0c3d9`,
  `<tier-uncommon>` `#4b69ff`, `<tier-rare>` `#8847ff`, `<tier-epic>` `#d32ce6`, `<tier-jackpot>` `#ffd700`; a trap is blood).
- Web pages (login, errors, gallery, schematics, stats): sentence case with full stops ("We couldn't reach Discord.").
- The login button says **Enter with Discord**; docs say "log in with Discord" for the action. Ellipses: "…" (one character).

## HUD (in-game overlays; owner 2026-12-23)
Every overlay of one of our features is drawn by the game, never by the page: overlay `SmpHudKit` (client/overlay/…/smp/).
- **Where:** in the HUD pass (SmpHud.draw = `Hud.webHudExtra`; `Hud.webHudLate` after chat is for the voice badge and
  the finale's static only). So F1 hides it, the GUI scale applies (design in GUI pixels) and screens cover it like the
  hotbar. Hide it while the chat screen is open if it sits in the chat's corner.
- **Slots** (`SmpHudKit.slot`): LOOK_AT + RACE top left, MAP top right, VOICE bottom left (left of the hotbar and its
  offhand slot, under the chat's lowest line), CAR / AMMO bottom right, FEED on the right edge between the map and the
  car. Stay inside your rect; stack inside it, never on top of a neighbour.
- **Panel:** `SmpHudKit.panel` = vanilla's tooltip shape in brand colours (void fill, glow-to-doom border); an accent bar
  (`panel(..., accent)`) for state: glow = ready/active, blood = live/danger, iron = idle, ember = reward.
- **Icons:** pixel grids (`SmpHudKit.grid` + `drawGrid`): one character = one GUI pixel, ~16x16, white/grey shapes,
  the black outline is computed (reads on snow and in caves). Our own art, never traced from a mod.
- **Text:** the game font with vanilla's shadow (`SmpHudKit.text`), brand text `#e9ecef`, dim `#b4babe`; lowercase,
  "·"-separated like chat. Short; cut with "…" (`fit`) rather than overflow a slot.
- **One-time hints:** a tutorial-style toast (SmpVoiceHud.HintToast is the model), not text in a slot.
- **Phones:** touch controls stay page elements (they need input); nothing of the HUD sits under the thumbs.

