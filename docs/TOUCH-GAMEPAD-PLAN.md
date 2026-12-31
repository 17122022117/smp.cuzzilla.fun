# Touch + gamepad controls (plan, owner-approved 2026-12-07)

Order: Phase 0 (find out) → 1 (shared input core) → 2 (gamepad) → 3 (touch). Friends have iPhone, Android, iPad
and PC controllers.

## Phase 0 findings
- [x] 2026-12-07, desktop emulation (Playwright, Pixel 8 landscape 915×412, `isMobile` + `hasTouch`, SwiftShader):
      the client boots and renders the branded connect screen at phone size. **Both upstream touch layers switch on
      at the first tap**: `minecraft-web-touch.js` (13 nodes: ← back, keyboard, …) and `BrowserTouch.java` (root
      shown, Esc/Text/Delete/Enter in menus) put their buttons in the same corners. Phase 3 turns both off.
      Probe script: kept out of the repo (one-off); recreate from this note if needed.
- [ ] Real devices (owner + a friend, live site): iPhone Safari, Android Chrome, iPad. Check each: Discord login
      (in-app browser vs system browser), the game loads (WasmGC needs iOS 18.2+), memory (iOS kills tabs ~1.5 GB),
      fps at default render distance, what the overlays do in the world, chat keyboard, voice mic prompt, F2/gallery.
      If iPhone can't run it: a clear "use a tablet or PC" message on the login page instead of a broken load.

## Progress
- [x] 2026-12-08 Controller leftovers (LIVE): hold Back = quick menu (`SmpPadMenu`: hide HUD, coordinates,
      advancements, People nearby, mute, deafen; tap Back = chat, now on release), Y held in menus = right-drag (one
      item per slot), vanilla tutorial off once a pad is used. Found: a drag skipped its first slot (the game only takes
      slots the cursor moves over; the d-pad jumps): a 1 px nudge after the press. Tests: test_gamepad 23/23.
- [x] 2026-12-08 Rest of the touch plan (built + tested; test_touch_controls 16/16, mutation-checked): chat buttons
      (complete = Tab, older / newer = history; Backspace on the empty field edits recalled text), People nearby in "…",
      sneak held (not toggled) while flying, fly speed − / + in spectator, voice-activated by default on touch-only
      devices (the mic button then mutes; a chosen mode sticks). Found + fixed: the game took pointer lock after any
      menu closed, which sent the fingers' moves to the canvas (joystick dead); the layer now refuses pointer lock while
      it's on. Touchscreen laptops: the layer stays off until touched and hides when the mouse is used.
      Already true, nothing to do: render distance 4 + low settings for every new player, GUI scale auto.
- [x] 2026-12-08 Controller polish (LIVE): Controller page settings (look speed, invert, deadzone;
      localStorage `smp.pad.*`), d-pad moves the focus between buttons in plain menus (A = Enter, the stick brings
      the cursor back), LB/RB switch creative tabs, LB/RB in spectator = fly speed. Found on the way: upstream's
      GLFW → SDL key table had no arrow keys, so synthetic arrows were dropped (d-pad menus, chat keyboard LB/RB
      cursor never worked): fixed with an SDLKeymap edit, both covered by tests.
- [x] 2026-12-08 Phase 3 touch controls (LIVE, `client/test/qol/test_touch_controls.py` 9/9 with real CDP
      multi-touch; mutation-checked: no look, no sprint, hotbar tap ignored, talk button dead: all caught). Upstream's
      touch layers are off; `client/smp-touch.js` + overlay `SmpTouch.java`. Not done from the plan: SmpInput split
      (SmpTouch is its own small class instead), touch players don't start on voice-activated mode (the hold-to-talk
      button covers it), chat tab-complete / history buttons (checklist #20), mobile render-distance defaults.
- [x] 2026-12-07 Phases 1 + 2 (first cut, built + tested, NOT deployed yet): `SmpGamepad.java` (+ `SmpKeys`,
      `SDLBrowser.smpInput`), polled from `SmpLock.frame()`. One-time client chat line on first pad use, welcome +
      /help mention. Test `client/test/qol/test_gamepad.py` 9/9 (×3 runs; one earlier run had the keyboard test walk
      backwards once, flake), mutation-checked (no key release on unplug, broken LB: both caught).
      Simplifications vs. the plan below: SmpInput isn't split out yet (touch will extract it from SmpGamepad); no
      settings screen yet (sensitivity follows vanilla Mouse Sensitivity + Invert Mouse); rebind test not written.
      Next: owner tries a real controller on the live site, then phase 3.

## PC-only checklist (what assumes a keyboard, mouse or hover)
Status per input: ✅ works · ⚠️ possible but awkward · ❌ not possible yet · ❓ not tried. "Touch" = our layer
(phase 3, 2026-12-08); the Plan column is the history. Gamepad = SmpGamepad first cut. Gamepad players on PC still have a keyboard for typing.

| # | Feature (PC input) | Touch | Gamepad | Plan |
|---|---|---|---|---|
| **Vanilla: world** | | | | |
| 1 | Look around (mouse) | ✅ drag, look speed in settings | ✅ right stick | phase 3 touch sensitivity slider; gamepad sensitivity/invert in settings |
| 2 | Sprint (Ctrl / double-tap W) | ✅ joystick to the edge | ✅ L-stick click | joystick pushed to the edge = sprint |
| 3 | Sneak hold (Shift) | ✅ sneak button (tap: toggle; held while flying) | ✅ B hold | sneak button with hold + toggle |
| 4 | Break (hold left click) / attack | ✅ hold on the screen | ✅ RT | hold anywhere on the right side |
| 5 | Use / place (right click), eat, bow, shield (hold) | ✅ tap = use; use button held (bow, food, shield) | ✅ LT (hold works) | tap = use, hold-use needs a USE button |
| 6 | Pick block (middle click) | ✅ "…" Pick block | ✅ d-pad down tap | gamepad: R-stick click; touch: long-press menu? |
| 7 | Drop item / stack (Q, Ctrl+Q) | ✅ long-press a hotbar slot; "…" Drop stack | ✅ X tap = one, hold = stack | hold X = whole stack; touch: long-press hotbar slot |
| 8 | Swap offhand (F) | ✅ "…" Swap hands | ✅ d-pad right | touch button in the "…" menu |
| 9 | Hotbar 1-9 / scroll | ✅ tap hotbar | ✅ LB/RB | — |
| 10 | Swim up/down, creative fly (jump/sneak, double-tap jump) | ✅ jump / sneak (held while flying) | ❓ | test on the test plot (creative) |
| 11 | Riding: boat, horse jump charge, dismount, elytra | ❓ | ❓ | test; horse jump = hold A/jump |
| **Vanilla: screens** | | | | |
| 12 | Item tooltips (mouse hover) | ✅ the cursor stays where you tap | ✅ cursor hovers | touch: long-press shows the tooltip |
| 13 | Click / shift-click / right-click split | ✅ tap / long-press / "move stacks" toggle | ✅ A / X / Y | touch: double-tap = shift-click, long-press = right-click |
| 14 | Drag-distribute stacks (hold + drag, left/right) | ✅ drag | ✅ A-drag / Y-drag (one per slot) | gamepad: Y-drag = right-drag |
| 15 | Double-click collects a stack | ❓ | ⚠️ timing of two A taps | test |
| 16 | Number keys swap a slot to hotbar, Q/F in inventory | ❌ | ❌ | gamepad: d-pad in screens; touch: drag onto the hotbar works anyway |
| 17 | Scroll lists (options, packs, creative tabs, chat history) | ✅ two-finger drag | ✅ right stick | touch: two-finger drag |
| 18 | Sliders (options) | ✅ drag | ✅ hold A + move | test |
| 19 | Text fields: chat, signs, books, anvil rename, creative search | ✅ chat bar + keyboard button | ✅ PC keyboard | iOS keyboard fix in this push; then sign/book/anvil test |
| 20 | Chat: Tab-complete commands, ↑ history | ✅ complete / older / newer buttons | ✅ keyboard | touch: suggestion tap + history button (phase 3) |
| 21 | Click links / hover cards in chat (flair hover card) | ⚠️ tap leaves the cursor there (card should show; not tested) | ⚠️ cursor in chat screen | touch: tap a name shows the card |
| 22 | Player list (hold Tab) | ✅ "…" Player list | ✅ d-pad down | touch: button |
| 23 | F1 hide HUD, F3 coordinates, F5 perspective, L advancements | ✅ "…" camera, hide HUD, coordinates | ✅ d-pad up = camera; quick menu (hold Back): hide HUD, coordinates, advancements | touch "…" menu: perspective, hide HUD, coords |
| 24 | Pause, Esc/back | ✅ | ✅ Start / B | — |
| **SMP features** | | | | |
| 25 | Voice: hold V to talk, M mute, N deafen | ✅ voice-activated by default, mic button mutes (hold-to-talk in push-to-talk mode) | ✅ hold the right stick = talk; quick menu: mute, deafen | touch: talk + mute buttons, start in voice-activated; gamepad: hold R-stick click to talk? |
| 26 | Voice: People nearby screen (per-player volume) | ✅ "…" People nearby | ✅ quick menu: People nearby | shortcut button |
| 27 | F2 screenshot → gallery post + caption | ✅ screenshot button | ✅ d-pad left (caption needs keyboard) | touch button; caption via the keyboard fix |
| 28 | Veinminer: sneak + mine at once | ✅ sneak toggle + hold | ✅ B + RT | — |
| 29 | Twerk crops (rapid sneaks) | ✅ sneak taps | ✅ tap B | — |
| 30 | Sort: right-click an empty slot | ✅ long-press an empty slot | ✅ Y on empty slot | touch: long-press empty slot |
| 31 | /warp /vault /trade /image (typing; /image needs a pasted URL) | ✅ chat bar | ✅ keyboard | paste works once the iOS keyboard opens |
| 32 | Skin upload (file picker) | ❓ iOS Files/Photos | ✅ | test on iPhone |
| 33 | Pause menu links: map, stats, gallery, season 0, kitpvp | ❓ (home-screen app opens Safari) | ✅ | test from the home-screen app |
| 34 | KitPvP: kit menu, fast combat | ❓ | ❓ | test; touch combat will be weaker, accept |
| 35 | Season 0 museum: spectator fly up/down, scroll = fly speed | ✅ jump / sneak held; fly speed − / + | ✅ LB / RB = fly speed in spectator | gamepad: d-pad? touch: up/down buttons when flying |
| **Platform (phones)** | | | | |
| 36 | Fullscreen / browser bars | ✅ tip + web app manifest | ✅ | "Add to Home Screen" tip + web app manifest |
| 37 | Page zoom by double-tap / pinch | ✅ no zoom | — | touch-action + gesture block in this push |
| 38 | Tutorial toasts ("use your mouse to turn") | ✅ tutorial off on touch | ✅ tutorial off once a pad is used | hide vanilla tutorial on touch/pad |
| 39 | Leave-page prompt, keyboard lock in fullscreen | ❓ | — | test |

- [x] 2026-12-07 owner feedback round (all LIVE): phones: no page zoom (iOS ignores user-scalable=no; touch-action +
      gesture events), chat bar (the hidden field shown at the top while ChatScreen is open; keys stay in it),
      keyboard button refocuses, links (iOS blocks window.open from the game loop: same-tab game pages, else a
      "tap to open" button; upstream's 'noopener' always returned null), ghost clicks, 2.5x touch look, .FUN on iOS.
      Controller: owner's DualSense works; power-cycle showed a stale duplicate pad (most recently active wins now);
      console cursor (sticky slots, settle, d-pad slot jumps, pixel pointer); Controller page; talk/stack/pick block.
      Tests: test_touch_page.py, qol/test_touch_chat.py, qol/test_gamepad.py (21 with voice).

## Phase 1: shared input core (Java overlay)
New `client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpInput.java`, ticked once per client
tick. The hook goes through `EDITS` in `client/apply_smp.py`, following the pattern of `SmpClouds.install()` and
`SmpFrameHook`.
- It takes a device-independent state: move vector, look delta, and named actions (jump, sneak, sprint, attack, use,
  inventory, drop, hotbar ±/slot, chat, pause, perspective, gallery).
- **In the world:** it drives the vanilla `KeyMapping`s (`options.keyJump`, `keyAttack`, …), so rebinds and every
  vanilla behaviour keep working. The look delta goes through `player.turn()` with its own sensitivity.
- **In screens:** a virtual cursor sends SDL mouse move, click and scroll events. That makes every screen work
  unchanged: inventory, plugin chest GUIs (/vault, /trade), and our own `SmpScreen` / `SmpGalleryScreen`.
- The cursor is visible only while a controller or touch drives it.

## Phase 2: gamepad (`SmpGamepad.java`)
- It polls `GLFW.glfwGetGamepadState` for the first pad with a standard mapping, applies a deadzone, and feeds
  `SmpInput`.
- Default layout (Bedrock-like):

  | Input | Action |
  |---|---|
  | Left stick | Move |
  | Right stick | Look |
  | RT / LT | Attack (break) / Use |
  | A / B | Jump / Sneak |
  | LB / RB | Hotbar |
  | Y | Inventory |
  | X | Drop |
  | Left stick click | Sprint |
  | Start / Back | Pause / Chat |
  | D-pad | Perspective, gallery, people nearby (voice) |

- In menus: left stick moves the cursor, A clicks, X shift-clicks, Y right-clicks, B goes back, right stick scrolls.
- Settings live in the SMP options screen: look sensitivity, invert Y, deadzone. They're stored the same way the other
  client options are.
- To advertise it (project rule): a one-time hint "Controller connected: …" on the first pad input, plus a line in the
  welcome message and in /help (smp-polish hint config).

## Phase 3: touch (`client/smp-touch.js`, inlined like `smp-voice.js`)
- Turn off both upstream layers:
  - `INDEX_EDITS` removes the `minecraft-web-touch.js` loader.
  - An `EDITS` anchor makes `BrowserTouch.install` return null.
  - `post_stage.py` drops the file.
  - The new touch points go into `client/UPSTREAM.md`.
- Our overlay only draws the HUD and collects fingers. It passes state to `SmpInput` through one JS→Java bridge, with no
  synthetic KeyboardEvents. Upstream's chat-keyboard trick (a hidden input field) is reused.
- In the world:
  - Movement: floating left joystick; pushing it to the edge or double-tapping forward sprints.
  - Camera: right-half drag looks around.
  - Actions: tap = use, hold = break or attack.
  - Buttons: jump, sneak, and the real hotbar is tappable.
  - Top row: pause, chat, inventory, F2 gallery, people nearby.
- In screens: tap = click, drag = item drag, long-press = right-click, two-finger drag = scroll.
- Mobile defaults on the first touch session: lower render distance, auto GUI scale. A web app manifest so iPhone can
  "Add to Home Screen" and run without browser bars (there's no Fullscreen API on iPhone).
- Settings: button size and opacity, left-handed layout, look sensitivity.
- Voice on touch: push-to-talk is "hold V", which phones don't have. Add a hold-to-talk button (+ mute) to the HUD,
  and start touch players on voice-activated mode (smp-voice.js already has `vad` / `always`). Phase 0 device check:
  mic prompt, AudioContext unlock, and whether iOS Safari has WebCodecs AudioEncoder/AudioDecoder (without the
  decoder a phone can't hear Opus speakers: smp-voice.js drops codec-1 frames when AudioDecoder is missing).
- Advertise it the same way as the gamepad. The login/teaser page says "works on phone, tablet and controller" only
  once Phase 0 + 3 pass on real devices.

## Files
- `client/apply_smp.py`: tick hook, BrowserTouch off, index loader removed, smp-touch inlined
- `client/overlay/.../smp/`: `SmpInput.java`, `SmpGamepad.java`, plus the options in `SmpScreen.java`
- `client/smp-touch.js` (new), `client/post_stage.py`, `client/UPSTREAM.md`
- smp-polish hint, welcome and /help strings
- `docs/TOUCH-GAMEPAD-PLAN.md` (new, includes the Phase 0 findings), `docs/DECISIONS.md`, `docs/STATUS.md`

## Verification
- `client/test/qol/test_gamepad.py` (new): an init script stubs `navigator.getGamepads`. Scripted stick and button
  input must:
  - move the player (server-side position)
  - change the hotbar slot
  - open the inventory and move an item with the virtual cursor (checked with `inv()`)
  - break and place a block (checked with `block()`)
  - respect a rebound key
- `client/test/qol/test_touch.py` (new): a Playwright `hasTouch` context and CDP `Input.dispatchTouchEvent` to walk,
  look, tap-place, hold-break, open chat and send a line. It also asserts that no upstream overlay is in the DOM.
- The full lockdown and regression suites (`tools/test-all.sh`) stay green. Mutation-check the new tests (project
  rule).
- Real devices: the owner tests a controller in their Chromium, then iPhone, Android and iPad against the live site
  after the client push.

## Controlify: dropped (owner, 2026-12-08)
Was a future goal (replace SmpGamepad with the Fabric mod Controlify). Dropped: our own controller support already
covers what it offered (console cursor, on-screen keyboard, settings, menu navigation), and it needed a webcraft bump +
a mods path the lockdown doesn't have. DECISIONS.md has the reasons.

## Input badges (owner, 2026-12-07): icon beside every name in chat + tab
Owner picked custom pixel icons, for everyone (PC too). Discord bridge: real emoji (⌨️ 🎮 📱).
- [x] Icons: three 8x8 glyphs (keyboard, gamepad, phone) as a bitmap font provider on private-use chars
      U+E100 (keyboard) / U+E101 (gamepad) / U+E102 (phone) in assets/minecraft/font/default.json (packs extend the
      vanilla provider list; vanilla's unifont is "no_pua", so nothing else uses them). Pack format 97 (26.3).
- [x] Always on, no download: the tiny zip is embedded in the client (generated Java constant at build time),
      written to /resourcepacks/smp-icons.zip by SmpPacks before Minecraft scans packs, exempt from the curated
      clean-up, and put into options.txt resourcePacks before options load (back on every boot).
- [x] Client reports its input (last used, debounced ~5 s; kbm / pad / touch) to the gateway: POST /input with the
      session cookie (identity from the login, nobody can set someone else's), rate limited.
- [x] Gateway keeps name → input (in memory, expires) and returns it in the /internal/voice/positions response
      (smp-polish already posts there several times a second).
- [x] smp-polish: %smppolish_input% for TAB, the icon before the name in ChatFormat + a hover line ("playing on
      a controller"), the input in the Discord relay payload; bot renders the emoji.
- [x] /help line; tests (gateway unit, polish unit, e2e: a pad player's chat line carries U+E101).
Done 2026-12-07, LIVE: all of the above (tests: gateway test_inputs, polish InputBadgesTest, bot chat line,
client qol/test_input_badges.py e2e: keyboard icon, then controller icon in the chat line). Not yet: kitpvp/museum TAB
configs (their own TAB setup, if any) don't show the icon; chat there does (smp-polish).

## Also done 2026-12-07 (LIVE)
- Controller on-screen keyboard in chat (owner: typing with only a controller): Back opens chat, d-pad/stick move,
  A type, X space, B delete, Y shift, LB/RB move, Start send, Back close; only when the pad is used in chat.
  Test: qol/test_gamepad.py::test_typing_in_chat_with_only_a_controller.
- iOS two-finger touch = a real right mouse button (owner draws a bow that way): the ghost-click filter only drops
  left clicks now (test_touch_page.py ghost test checks both).
- Server links on phones: they go through SDL's openWindow, now hooked too (real-path test in qol/test_touch_chat.py).
- Controller page moved to Options > Controls > Controller (SmpControls subclass swapped in by SmpLock.filter).
- Sound starts at the first controller button (branch pad-sound, next client build; before, whoever touched only the controller
  heard nothing). Chromium and Firefox allow it; a browser that refuses gets one note: "press any key or click once for sound".
- Controller connected/disconnected toasts; a power-cycled pad (stale duplicate entry) works.

