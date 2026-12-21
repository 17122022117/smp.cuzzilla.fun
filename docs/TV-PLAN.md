# TV: a screen built from parts that plays YouTube and Twitch (owner design 2026-12-21; spike first)

## What players build (owner, 2026-12-21)
- **Plastic**: 4 dried kelp + 1 slimeball → raw plastic, smelted → plastic; plastic + a dye → **plastic blocks** in any
  colour. These are the TV's case.
- **Screen blocks**: thin panels, crafted (glass pane, redstone, glowstone dust, plastic), placed **on the face of a
  plastic block**. Screens side by side that form a rectangle, each with plastic behind it, join into **one bigger TV**.
- **Cable**: crafted, **laid on the ground block by block like redstone**, from any **redstone power** (redstone block,
  lever, daylight sensor ...) to the TV's case. No power = screen off.
- Right-click a screen: paste a YouTube or Twitch link. Everyone near sees the same thing at the same moment; the sound
  fades with distance.
- **Who controls it:** whoever built it, plus people they allow; ops can switch every TV off.

## How the picture gets into the world
A page can't read a YouTube/Twitch player's pixels (cross-origin), and fetching the video ourselves breaks their terms
and would run through the homelab's upload. So the player frame sits **behind the game canvas**, seen through a hole:
the screen's face is drawn transparent, so hands, players and blocks in front still cover it correctly. A CSS
`matrix3d` from the camera places the frame each frame on the joined screen rectangle.
Needs the canvas `alpha:true` (now `alpha:false`) and every other pixel opaque: shader packs and the HUD write alpha
too, and a transparent canvas can cost frame time, mostly on phones.

## Keeping everyone in step
The server stores per TV: source (YouTube id / Twitch channel), start time, paused/playing, and sends it to players in
range. Each client seeks if > 1.5 s off (Twitch is live: everyone just joins the stream). Ads are per viewer.

## Limits
- One TV plays per client at a time (the nearest); others show a poster. Out of range or behind you: paused, frame removed.
- Phones: one picture; iOS needs a tap before sound. Below a set frame rate: "open in YouTube/Twitch" instead.
- YouTube wants a visible player of at least 200x200 px: from far away we show the poster. Read both embed terms before building.
- Only YouTube video ids and Twitch channel names are accepted, never a free address. Videos that forbid embedding say so.

## Security policy + privacy
`frame-src https://www.youtube-nocookie.com https://player.twitch.tv` (Twitch needs `parent=play.smp.cuzzilla.fun`),
poster hosts in `img-src`. Driven by `postMessage`; no Google/Twitch script in our page. Every viewer's browser talks to
Google/Twitch directly, so the first TV in range asks once ("play videos on TVs?") and remembers.

## Steps
1. **Spike:** transparent canvas + one fixed frame behind it. Frame time on PC and phone, with and without a shader
   pack. Stop and report if it costs more than ~5 % or the hole leaks.
2. Plastic, screens, cable (Paper side: vanilla block states + display entities; client look from our pack), joining,
   power, the link screen, server sync, permissions.
3. Sound falloff, the one-time question, limits, and the discovery path below.

## Discovery path (owner, 2026-12-21: "my friends are pretty stupid, so make sure new features are advertised properly but not too in their face")
The TV is a multi-part build, so every step teaches the next one, once per player, never repeated:
- Recipe-book entries for every part (raw plastic, plastic, plastic blocks, screen panel, cable).
- Item lore on each part saying what it is for ("the TV's case: put screen panels on it", "carries redstone power to a TV").
- One-time contextual hints at each step: first plastic block → "now put screen panels on the plastic"; first screen
  placed → "a screen needs power: lay cable to a redstone block or lever"; first powered screen → "right-click the
  screen to paste a YouTube or Twitch link".
- A clear message when something is missing: no power, a screen not on plastic, screens that don't make a rectangle.
- A `/help` Features entry with the whole build in 4 short lines.
