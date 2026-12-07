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
