# TV: a screen built from parts that plays YouTube and Twitch (owner design 2026-12-21; spike first)

> **Live since 2026-12-31 13:08, switched on (`tvs.enabled` in the private polish.yml; the public default stays off).** What changed against the plan below (owner):
> YouTube only (Twitch refuses to be embedded on a page with a port, see DECISIONS.md § TVs), TVs in five sizes that grow in place
> instead of loose panels, a full-screen view, a queue with votes (the TV's builder can switch them off). The current rules are in DECISIONS.md § TVs.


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
   **Result (2026-12-21, branch of the spike, not live): the idea works without shader packs; three things must be fixed
   first, so step 2 starts with them.** Code: `SmpTv` (the screen's quad drawn with the entities, depth tested, colour and
   alpha 0; the frame pinned with a CSS `matrix3d` from the same camera matrices), `SmpTvHole` (re-punch after a pack's
   post passes), canvas `alpha:true`. Test: `client/test/qol/test_tv_spike.py` (`SMP_TV=1`), with a magenta page behind
   the canvas so any leak shows.
   - Works (vanilla): the stand-in page shows through the hole; stone, stained glass (tinted picture), panes, another
     player + name tag, smoke, flames, the held item and the aimed scope ring all cover it correctly; the picture stays
     on the screen while walking with view bobbing. HUD, hand, clouds, particles, translucent blocks, aimed scope: no leak.
   - Leak 1: the hip scope lens (SmpLens) writes alpha 0, so the lens shows the page behind. Fix: force alpha 1 in the lens paint.
   - Leak 2 (vanilla): a faint band at the horizon (sky/fog writes alpha < 1). Over the near-black page it shows as a
     darker band. Fix: an alpha-only clear to 1 after the sky, or punch the hole only at the end (see 3).
     **It went live without that fix for frames with no TV in view** (the fill in step 2 only ran with a hole), and the owner saw
     the band on 2026-12-28. Now the copy to the canvas writes alpha 1 in every frame without a hole (`GlApi.smpHole`), test
     `client/test/qol/test_opaque_canvas.py`.
   - Fail with shader packs (Complementary): the re-punch after the pack's post passes cuts through blocks and players
     in front (its depth test doesn't hold against the pack's depth); only the hand (drawn later) covers. Fix: punch the
     hole from our own copy of the world depth taken before the pack's passes, or mark the screen pixels in the gbuffer
     (stencil) and clear only those after the post passes. Same fix covers leak 2.
   - Not verified: trailing when turning fast (the scripted turn swung the view to the sky twice; walking/bobbing showed
     no trailing); a corner behind the eye hides the frame but leaves the hole dark (needs near-plane clipping).
   - Cost (load 18-34 on a shared 16-core machine, so noisy): a bare WebGL page with the same setup (alpha canvas + a
     moving frame behind a hole, matrix3d each frame) vs today's opaque canvas: RTX 5090 within noise (< 0.15 ms a frame,
     < 1 % at 60 fps); SwiftShader (CPU compositing) +0.7 ms a frame (5.4 -> 6.1 ms; ~1-2 % of a real game frame in
     software, 30+ ms).
   - In-game (`test_cost`, uncapped, 8 s windows, medians; load 19-35): GPU alpha canvas TV off 327 fps / on 274; opaque
     off 605 / on 280. SwiftShader: 16-101 fps for the *same* condition. These game frames are 1.5-3 ms and CPU-bound,
     so the machine's load swamps them: **no verdict against the 5 % bar from the game runs.** What they hint at: the
     TV's per-frame work (corner projection + `jsPlace` reading `getBoundingClientRect` and writing the transform every
     frame) is about 0.5 ms; step 2 should cache the canvas rect and skip unchanged transforms. Re-measure on a quiet
     machine (load < 8) and on a real phone before step 2 is built on top.
   - Verdict: **not ready to build on yet.** Hole + covering + tracking work in vanilla, compositing cost is within the
     bar where it could be measured, but the shader-pack covering failure and the two leaks must be fixed first (step 2a).
   - The first in-game runs showed a big drop with the TV on: that was the stand-in page animating
     `background-position` in a same-origin `srcdoc` frame, which repaints on the game's main thread. A real
     YouTube/Twitch frame is cross-origin (own process, video composited as a layer). The test now uses a
     compositor-only stand-in; step 2 must measure a real embed (needs `frame-src` in a test build).
2a. Spike fixes: hole from a pre-pack depth copy or stencil (packs), alpha forced to 1 (sky band, SmpLens), near-plane
   clipping, cached rect; then a quiet-machine + phone measurement and one real youtube-nocookie embed (test CSP only).
   **Result (2026-12-21, TV 2a branch, not live): the fixes work in vanilla and under Complementary, MakeUp and
   Miniature.** `qol/test_tv_spike.py -k looks` passes for all four: with the magenta page behind the canvas there's no
   magenta anywhere (still shots, the fast turn, walking with bobbing, a corner behind the eye, the scope at the hip and
   aimed), and a stone block in front of the screen shows stone, not the picture.
   - Packs, how: `SmpTvHole.copyDepth` copies the main depth of the screen's box into our own DEPTH32F texture right
     before the pack's passes (`GameRenderer.webBeforePostPasses`). After them, alpha goes to 1 everywhere and the hole is
     punched again wherever the copy holds the screen's own depth: the screen was the nearest thing drawn there, the
     same test the world pass made. We picked equality over a depth test because a pack may write either depth
     convention (26.3's reversed one or the ordinary one): the spike's `GEQUAL` against the main depth after the passes
     failed for that reason and because the passes leave that depth changed. Slack is 2 x fwidth for a pack's
     sub-pixel jitter. We didn't use a stencil mark because every later draw (translucents, particles, entities) would
     have to clear it where it covers the screen, which means touching every pipeline; the copy is one draw per frame,
     scissored to the screen's box.
     Under a pack the screen quad draws depth only (colour mask off): MakeUp's float buffers went black for good when a
     corner neared the eye (the pack's program gave NaN, and NaN x 0 blending is still NaN).
     Translucent things in front (stained glass, smoke) cover the picture fully under a pack, but tint it in vanilla.
   - Alpha: when a TV is on screen, `SmpTvHole.fill` writes alpha 1 outside the screen's outline (vanilla; inside it,
     the hole and whatever covers it are already right; dilated 1 px). This fixed the sky/fog band. The eyepiece gets
     alpha 1 through the stencil's "view" step (`SmpTvHole.lensOpaque`, called from SmpStencil, SmpLens untouched). With
     no TV the canvas background is black, so alpha < 1 looks exactly like the opaque canvas (premultiplied).
     Seen in passing: in these runs the hip/aimed eyepiece shows black. The lens copy is empty here, which is the
     known jsCopy draw-buffer bug fixed on the lens-edge branch, not a TV issue.
   - Corner behind the eye: the frame's matrix3d now comes straight from the camera (clip x, y, w of three corners),
     so the browser clips at w = 0 instead of the corners flipping. The GL hole is clipped by GL, and the fill's outline
     is clipped at w = 0.001. Standing half a block from the screen's end, looking along it, the part in front shows.
   - Per frame: no layout reads (the canvas box is kept and refreshed on resize/scroll/ResizeObserver), the transform
     is only written when it changed, the screen spec is only re-parsed when its object changed, and no allocations
     besides the submit lambda.
   - Fast turn: the test sets the yaw only, every 4 ms (+-20 degrees at 1.5 Hz, up to ~190 degrees a second, pitch
     untouched). The frames stay level, and the picture stays on the screen with no magenta at its edges: no trailing.
   - Cost (`-k cost`, RTX 5090, uncapped, 8 s windows, through the shared queue; load 6.0 at start, 10.1 at end): world
     fps medians, alpha canvas: TV off 1349 (0.74 ms), TV on 844 (1.19 ms), so the TV adds about 0.44 ms a frame,
     2.7 % of a 60 fps frame. The opaque-canvas series was noisy (765/472 with 60/30 outliers), so it gives no
     comparison. Still not measured: a phone, and a real youtube-nocookie embed (needs a test CSP).
   - Verdict: ready to build step 2 on. Before launch, measure on a phone (the 0.44 ms is mostly the per-frame GL
     work + compositor; on a phone it may be several times that).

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
