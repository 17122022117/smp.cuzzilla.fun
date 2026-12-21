# TV: a craftable screen that plays YouTube (design only, 2026-12-20)
Nothing here is built. Facts marked (checked) were read in our code; the rest is design and needs the spike in step 1.

## What a player gets
Craft a TV, hang it on a wall, right-click, paste a YouTube link. Everyone near it sees the same video at the same
moment, with sound that fades with distance.

## How the picture gets into the world
| Option | Verdict |
|---|---|
| Copy video frames into a game texture | Not possible: YouTube's player is a cross-origin frame, a page can't read its pixels. Fetching the video ourselves breaks YouTube's terms and would run through the homelab's upload. |
| Player frame on top of the game, bent to the wall with CSS | Works, but the picture covers everything in front of it: hands, players, blocks, menus. |
| **Player frame *behind* the game canvas, seen through a hole** | **Recommended.** The TV's face is drawn as "transparent", so anything in front still covers it correctly. |

For the hole the canvas needs `alpha:true` (checked: it is `alpha:false` now) and every other pixel must end up opaque.
Risks: shader packs and the HUD write alpha too, and a transparent canvas can cost frame time, mostly on phones. A CSS
`matrix3d` from the game's camera places the frame each frame; it may trail the world by a frame when turning fast.

## Keeping everyone in step
The server stores video id, start time and paused/playing per TV, and sends it to players in range. Each client seeks if
it is more than about 1.5 s off. Nobody streams to anybody; every viewer loads the video from YouTube themselves.
Ads are per viewer, so someone with an ad falls behind and then catches up.

## Who controls it
The owner of the TV, plus anyone they allow: play, pause, skip, change the link, range, lock. A server switch turns every
TV off. Only YouTube video ids are accepted, never a free address.

## Limits
- One TV plays per client at a time (the nearest); others show a still poster.
- Out of range or behind you: paused, and the frame removed after a few seconds.
- Phones: one picture at most; iOS needs a tap before sound starts. Below a set frame rate it falls back to
  "open in YouTube".
- YouTube requires a visible, uncovered player of at least 200x200 pixels, so from far away we show the poster. Whether
  an in-world player that blocks can cover fits YouTube's embed terms needs reading before building.
- Some videos forbid embedding: the TV says so.

## Security policy
Our page allows no outside frames (checked: `default-src 'self'`, `child-src 'self' blob:`). This needs
`frame-src https://www.youtube-nocookie.com` and the poster host in `img-src`. We drive the player with `postMessage`,
so no Google script runs in our page. **Privacy:** every viewer's browser talks to Google directly, so the first TV in
range should ask once ("play YouTube videos on TVs?") and remember the answer.

## Cost (proposal)
8 iron ingots, 1 redstone block, 1 glass pane row, 1 amethyst block for a 3x2 TV; one per player. Cosmetic, so mid-game.

## Steps
1. Spike: transparent canvas + one fixed frame. Measure frame time on a PC and a phone, with and without a shader pack.
   Stop here if the canvas change costs more than about 5 % or the hole leaks.
2. The block (display entity + interaction, saved per chunk), the link screen, server sync.
3. Sound falloff, the one-time question, limits, hint and `/help` entry.

## Recommendation
Do the spike first; it decides everything. If the hole doesn't work, skip the TV rather than ship the covering version:
a picture floating over hands and menus looks broken. A cheaper cousin is a jukebox that plays only the sound.
