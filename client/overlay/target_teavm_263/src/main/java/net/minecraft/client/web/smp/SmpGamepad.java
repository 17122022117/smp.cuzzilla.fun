// SMP: controller support (smp overlay, not upstream). Vanilla Java has none; webcraft wires the browser Gamepad API
// into GLFW but nothing reads it. Polled once per frame from SmpLock.frame().

package net.minecraft.client.web.smp;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.SmpKeys;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;
import org.teavm.jso.typedarrays.Float32Array;

/**
 * The first pad with the browser's "standard" mapping (Xbox, PlayStation, Switch Pro in Chromium/Safari).
 *
 * In the world it drives vanilla's own key bindings (so rebinds and every vanilla rule keep working) and turns the
 * camera. In any screen (inventory, chests, plugin GUIs, our own screens) it moves a drawn cursor and sends real SDL
 * mouse events through SDLBrowser.smpInput, so every screen works without knowing about controllers.
 *
 * World:  left stick move · right stick look · RT attack/break · LT use · A jump · B sneak · Y inventory
 *         X drop one (hold: the whole stack) · LB/RB hotbar · left-stick click sprint · right-stick click (hold) talk
 *         Start pause · Back chat (hold: quick menu, SmpPadMenu) · d-pad up perspective (hold: ping a spot) · down pick block (hold:
 *         player list)
 *         left screenshot (F2, gallery) · right swap offhand · down skips a lucky block's strip while one rolls
 * Screens: left stick cursor · A click (hold to drag) · Y right-click (hold to spread) · X shift-click · B / Start back
 *          right stick scroll
 */
public final class SmpGamepad {
	private static final SmpCombat.Repeat attackRepeat = new SmpCombat.Repeat();

	private SmpGamepad() {
	}

	// Gamepad API standard mapping
	static final int A = 0, B = 1, X = 2, Y = 3, LB = 4, RB = 5, LT = 6, RT = 7, BACK = 8, START = 9, LS = 10, RS = 11,
		UP = 12, DOWN = 13, LEFT = 14, RIGHT = 15, BUTTONS = 17;
	static double DEADZONE = 0.18;                    // the player's setting (Controller page), see settings()
	static double lookSpeed = 1.0;
	static long lastActive;             // the last time a controller did something (SmpClick)
	private static final long OPENED_MS = 500;   // a screen that opens this soon after was opened with the pad
	static boolean present;             // somebody holds this controller (SmpPresent)
	private static final double[] was = new double[4];   // where each stick axis last really moved to
	static boolean invertY;
	private static long settingsAt;
	static final double MOVE_THRESHOLD = 0.35;
	static final double LOOK_DEG_PER_S = 260;      // full right-stick deflection, sensitivity 1.0
	static final double CURSOR_PX_PER_S = 900;     // full left-stick deflection in screens (CSS px)
	static final double SCROLL_PER_S = 12;         // wheel clicks per second at full deflection

	private static final boolean[] prev = new boolean[BUTTONS];
	private static final boolean[] now = new boolean[BUTTONS];
	/** buttons that did their thing already and are still held (a screen just closed, CIN-16; the wheel's): ignored until let go */
	private static final boolean[] suppress = new boolean[BUTTONS];
	private static boolean atWheel;    // the last frame in the world was spent driving
	/** where each stick axis rests (a slow average): a worn stick resting off-centre is not "using the pad" (CIN-17) */
	private static final double[] rest = new double[4];
	private static boolean restSet;
	private static long lastNanos;
	private static boolean held;        // we hold some key bindings right now (released when the pad goes away)
	private static boolean sprintToggled;
	private static Screen lastScreen;
	private static boolean screenMode;
	private static double cursorX = -1, cursorY = -1, scrollAcc;
	private static long holdUntil;            // a screen just opened: the browser still reports where the real mouse was
	private static boolean dragging, rightDragging, escPending;
	private static long backAt = -1;              // Back went down here (world): tap = chat, hold = the quick menu
	private static long upAt = -1;                // D-pad up went down (world): tap = camera view, hold = ping (QoL 4 #14)
	private static boolean padChat;               // the pad opened chat: show the on-screen keyboard at once
	private static boolean wasMoving, navMode;
	private static int tabIdx = -1;
	// on-screen keyboard for chat (owner: typing with only a controller)
	static final String[] OSK = {"1234567890", "qwertyuiop", "asdfghjkl/", "^zxcvbnm.?"};   // ^ = shift key
	private static boolean oskMode, oskShift;
	private static int oskRow = 1, oskCol, keyUp = -1;
	private static double oskRepeat;
	static final double SLOT_STICKY = 9, SLOT_SNAP = 14;   // GUI px from a slot centre: slow down / settle on it
	private static int shiftClick;     // 0 idle, 1 Shift is down (click next frame), 2 clicked (release Shift)
	private static boolean greeted, greetDue;
	private static long standsSince;                  // ns: the car I'm in stands since then, 0 = it moves
	private static final long STANDS_NS = 3_000_000_000L;
	private static long xDownAt, downAt, ctrlUntil;   // ms: X held (drop stack), d-pad down held (player list)
	private static boolean xStack;                    // this X press already dropped the whole stack
	private static int ctrlStage;                     // drop stack: 1 Ctrl is down (press drop next), 2 wait, release
	private static boolean talking;
	private static boolean soundRuns;                 // no need to ask for sound at a button any more
	static final long HOLD_MS = 400, LIST_MS = 250;

	private static final net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId PAD_TOAST =
		new net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId();

	/** "Controller connected / disconnected" toasts, from the browser's own gamepad events (each time, owner). */
	private static void toasts(Minecraft mc) {
		String ev = events();
		if (ev.isEmpty() || mc == null || mc.gui == null) {
			return;
		}
		for (String e : ev.split("\n")) {
			if (e.length() < 2) {
				continue;
			}
			boolean on = e.charAt(0) == '+';
			String name = e.substring(1).replaceAll("\\s*\\(.*$", "").trim();   // "DualSense Wireless Controller"
			net.minecraft.client.gui.components.toasts.SystemToast.addOrUpdate(mc.gui.toastManager(), PAD_TOAST,
				Component.literal(on ? "Controller connected" : "Controller disconnected"),
				Component.literal(on ? (name.isEmpty() ? "" : name + " · ") + "buttons: Options › Controls › Controller"
					: name));
		}
	}

	/** Pending connect (+name) / disconnect (-name) events, one per line; listeners installed on first call. */
	@JSBody(script = ""
		+ "var q = window.__smpPadEv;"
		+ "if (!q) {"
		+ "  q = window.__smpPadEv = [];"
		+ "  window.addEventListener('gamepadconnected', function (e) {"
		+ "    if (e.gamepad && e.gamepad.mapping === 'standard') q.push('+' + e.gamepad.id); });"
		+ "  window.addEventListener('gamepaddisconnected', function (e) {"
		+ "    if (e.gamepad && e.gamepad.mapping === 'standard') q.push('-' + e.gamepad.id); });"
		+ "  return '';"
		+ "}"
		+ "if (!q.length) return '';"
		+ "var out = q.join('\\n'); q.length = 0; return out;")
	private static native String events();


	/** The pad was what the player used last few seconds (which button a hint names). */
	static boolean inUse() {
		return System.currentTimeMillis() - lastActive < 10_000;
	}

	public static void frame() {
		try {
			toasts(Minecraft.getInstance());
		} catch (Throwable t) {
			System.out.println("[smp] pad toast: " + t);
		}
		Float32Array pad = read();
		present = pad != null && somebody(pad);
		long t = System.nanoTime();
		double dt = lastNanos == 0 ? 0 : Math.min(0.1, (t - lastNanos) / 1e9);
		lastNanos = t;
		Minecraft mc = Minecraft.getInstance();
		if (pad == null || mc == null || mc.options == null) {
			releaseWorld(mc);
			endScreen();
			if (talking) {                          // the pad went away with the stick held: the mic closes
				talking = false;
				ptt(false);
			}
			return;
		}
		for (int i = 0; i < BUTTONS; i++) {
			now[i] = pad.get(4 + i) > 0.5f;
			if (now[i] && !soundRuns) {                      // a controller sends the page no event: client/smp-sound.js
				soundRuns = sound(mc.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) > 0);
			}
		}
		// push-to-talk (client/smp-voice.js): the right stick click, in the world AND with the inventory or any menu open
		// (as the V key; the page ignores it while a chat field has the keys). Read before the "held through a closing
		// screen" mask below: talking carries on across opening and closing a screen.
		if (now[RS] != talking) {
			talking = now[RS];
			ptt(talking);
		}
		Screen before = mc.gui.screen();
		if (before == null && lastScreen != null) {          // a screen just closed: what's held there doesn't act here
			System.arraycopy(now, 0, suppress, 0, BUTTONS);
		}
		for (int i = 0; i < BUTTONS; i++) {
			if (!now[i]) {
				suppress[i] = false;
			} else if (suppress[i]) {                    // (in a screen too: X still held from opening the car menu)
				now[i] = false;
			}
		}
		boolean active = freshInput(pad);
		if (active) {
			lastActive = System.currentTimeMillis();
			markPad();                                       // input badge (smp-guard.js section 11)
		}
		if (active && !greeted && mc.player != null) {     // not from a loading or connect screen: it'd never show
			greeted = true;
			greetDue = !"1".equals(flag());
		}
		if (greetDue && mc.player != null && roadIsClear(t)) {
			greetDue = false;
			greet(mc);
		}
		Screen screen = mc.gui.screen();
		if (keyUp >= 0 && !(screen instanceof net.minecraft.client.gui.screens.ChatScreen)) {   // tapKey's key-up
			org.lwjgl.sdl.SDLBrowser.smpInput(0, keyUp, 0);
			keyUp = -1;
		}
		settings();
		if (escPending) {               // the Escape tap's key-up, one frame after its key-down
			escPending = false;
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 256, 0);
		}
		if (screen != null) {
			releaseWorld(mc);
			screen(mc, screen, pad, dt, active);
		} else {
			endScreen();
			world(mc, pad, dt);
		}
		lastScreen = screen;
		System.arraycopy(now, 0, prev, 0, BUTTONS);
	}

	// ---------------------------------------------------------------------------------------------------- world
	private static void world(Minecraft mc, Float32Array pad, double dt) {
		if (mc.player == null) {
			return;
		}
		Options o = mc.options;
		double lx = dz(pad.get(0)), ly = dz(pad.get(1)), rx = dz(pad.get(2)), ry = dz(pad.get(3));

		// driving a car (SmpCarInput; docs/CARS-PLAN.md "Driving controls"): the triggers are the pedals, the left stick
		// steers, A is the handbrake (the jump binding, as on the keyboard), the left stick's click the horn, d-pad up
		// the headlights. B gets out and the right stick looks around, as always. The camera view moves to d-pad right
		// (a driver has no hands to swap; the right stick's click stays push-to-talk)
		boolean car = SmpCarInput.pad(pad.get(4 + RT), pad.get(4 + LT), lx, now[LS], pressed(UP));
		if (car) {
			if (pressed(RIGHT)) {
				SmpKeys.click(o.keyTogglePerspective);
			}
			taken(UP, true);
			upAt = -1;                                   // (d-pad up went down before getting in: no view change on letting go)
			taken(RIGHT, true);
			taken(LS, false);
			taken(LT, false);
			taken(RT, false);
			if (pressed(X)) {                            // the car menu (nothing to drop or reload at the wheel)
				SmpCarNet.menu();
			}
			taken(X, true);
			// by hand: RB changes up, LB down; the hotbar then moves on with d-pad down (nothing to pick at the wheel)
			boolean byHand = SmpCarInput.manual();
			SmpCarInput.padUp = byHand && now[RB];
			SmpCarInput.padDown = byHand && now[LB];
			if (byHand) {
				if (pressed(DOWN)) {
					SmpKeys.click(o.keyHotbarSlots[(mc.player.getInventory().getSelectedSlot() + 1) % 9]);
				}
				taken(RB, false);
				taken(LB, false);
				taken(DOWN, true);
			}
		} else if (atWheel) {                            // just got out: what is still held there (the gas) doesn't act here
			for (int b : new int[] {LS, UP, RIGHT, LT, RT, X, RB, LB, DOWN}) {
				if (now[b]) {
					taken(b, true);
				}
			}
		}
		atWheel = car;
		boolean fwd = !car && ly < -MOVE_THRESHOLD, back = !car && ly > MOVE_THRESHOLD;
		boolean left = !car && lx < -MOVE_THRESHOLD, right = !car && lx > MOVE_THRESHOLD;
		if (pressed(LS)) {
			sprintToggled = !sprintToggled;
		}
		if (!fwd) {
			sprintToggled = false;
		}
		hold(o.keyUp, fwd);
		hold(o.keyDown, back);
		hold(o.keyLeft, left);
		hold(o.keyRight, right);
		hold(o.keySprint, sprintToggled);
		hold(o.keyJump, now[A]);
		hold(o.keyShift, now[B]);
		holdClick(o.keyUse, now[LT]);
		holdClick(o.keyAttack, now[RT]);
		attackRepeat.update(mc, o.keyAttack, now[RT]);   // 1.8 combat: hold = re-hit every 10 ticks (SmpCombat)
		long ms = System.nanoTime() / 1_000_000L;
		if (SmpReel.showing() && pressed(DOWN)) {        // a lucky block's strip is up: d-pad down skips it, and does nothing else until let go
			SmpReel.skip();
			suppress[DOWN] = true;
			now[DOWN] = false;
		}
		if (pressed(DOWN)) downAt = ms;
		hold(o.keyPlayerList, now[DOWN] && ms - downAt >= LIST_MS);
		if (released(DOWN) && ms - downAt < LIST_MS) SmpKeys.click(o.keyPickItem);
		held = true;

		// drop: tap = one item; hold = the whole stack (vanilla: Ctrl + drop, read when the game ticks, so Ctrl stays
		// down a little while across a tick)
		if (ctrlStage == 1) {
			SmpKeys.click(o.keyDrop);
			ctrlUntil = ms + 150;
			ctrlStage = 2;
		} else if (ctrlStage == 2 && ms >= ctrlUntil) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 341, 0);
			ctrlStage = 0;
		}
		if (pressed(X)) {
			xDownAt = ms;
			xStack = false;
		}
		if (now[X] && !xStack && ms - xDownAt >= HOLD_MS && ctrlStage == 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 341, 1);
			ctrlStage = 1;
			xStack = true;
		}
		if (released(X) && !xStack) {
			if (SmpGuns.current() != null) SmpGuns.reloadNow();   // a gun in hand: X reloads (as in CoD); hold X still drops
			else SmpKeys.click(o.keyDrop);
		}

		if (pressed(Y)) SmpKeys.click(o.keyInventory);
		// Back: tap = chat, hold = the quick menu (hide HUD, coordinates, advancements, people nearby, mute, deafen)
		if (pressed(BACK)) backAt = ms;
		if (backAt >= 0 && now[BACK] && ms - backAt >= HOLD_MS) {
			backAt = -1;
			releaseWorld(mc);
			mc.gui.setScreen(new SmpPadMenu());
			return;
		}
		if (backAt >= 0 && !now[BACK]) {
			backAt = -1;
			padChat = true;
			SmpKeys.click(o.keyChat);
		}
		if (pressed(UP)) upAt = ms;
		if (upAt >= 0 && now[UP] && ms - upAt >= HOLD_MS) {
			upAt = -1;
			SmpPings.request();
		}
		if (upAt >= 0 && !now[UP]) {
			upAt = -1;
			SmpKeys.click(o.keyTogglePerspective);
		}
		if (pressed(LEFT)) SmpGallery.request();               // the capture itself: a binding click never takes one
		if (pressed(RIGHT)) SmpKeys.click(o.keySwapOffhand);
		if ((pressed(LB) || pressed(RB)) && mc.player.isSpectator()) {
			// spectators (the Season 0 museum): LB/RB = the scroll wheel = slower / faster flight
			org.lwjgl.sdl.SDLBrowser.smpInput(5, 0, pressed(RB) ? 1 : -1);
		} else if (pressed(LB) || pressed(RB)) {
			int slot = mc.player.getInventory().getSelectedSlot();
			SmpKeys.click(o.keyHotbarSlots[(slot + (pressed(RB) ? 1 : 8)) % 9]);
		}
		if (pressed(START)) {
			releaseWorld(mc);
			mc.pauseGame(false);
			return;
		}

		if (rx != 0 || ry != 0) {
			double yaw = curve(rx) * LOOK_DEG_PER_S * lookSpeed * dt;   // the player's look speed (Controller page)
			double pitch = curve(ry) * LOOK_DEG_PER_S * 0.75 * lookSpeed * dt;
			if (invertY) {
				pitch = -pitch;
			}
			mc.player.turn(yaw / 0.15, pitch / 0.15);                  // Entity.turn scales by 0.15
		}
	}

	private static final java.util.Set<KeyMapping> ours = new java.util.HashSet<>();

	/**
	 * The wheel used this button, the rest of the frame doesn't see it. once: neither does anything after, until it is
	 * let go. Only setting `now` to false made a held button a new press every frame, since `prev` is copied from it.
	 */
	private static void taken(int b, boolean once) {
		if (once && now[b]) {
			suppress[b] = true;
		}
		now[b] = prev[b] = false;
	}

	/** Hold a binding while the pad says so; only ever release what we pressed (a real key stays untouched). */
	private static void hold(KeyMapping m, boolean down) {
		if (down) {
			m.setDown(true);
			ours.add(m);
		} else if (ours.remove(m)) {
			m.setDown(false);
		}
	}

	/** Attack/use: a press (consumeClick) on the way down, then held for breaking/eating/drawing a bow. */
	private static void holdClick(KeyMapping m, boolean down) {
		if (down && !ours.contains(m)) {
			SmpKeys.click(m);
		}
		hold(m, down);
	}

	private static void releaseWorld(Minecraft mc) {
		SmpCarInput.padGone();
		if (!held) {
			return;
		}
		held = false;
		sprintToggled = false;
		if (ctrlStage != 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 341, 0);
			ctrlStage = 0;
		}
		for (KeyMapping m : ours) {
			m.setDown(false);
		}
		ours.clear();
	}

	// -------------------------------------------------------------------------------------------------- screens
	/** The d-pad is choosing on this screen and (x, y), GUI pixels, is only where its own cursor is parked: the mouse was not moved by hand. */
	static boolean parked(double x, double y) {
		double f = Minecraft.getInstance().getWindow().getGuiScaledWidth() / Math.max(1.0, canvasWidth());
		return navMode && Math.abs(x - cursorX * f) <= 2 && Math.abs(y - cursorY * f) <= 2;
	}

	private static void screen(Minecraft mc, Screen screen, Float32Array pad, double dt, boolean active) {
		if (screen instanceof net.minecraft.client.gui.screens.ChatScreen) {
			if (screen != lastScreen) {
				oskMode = false;
				oskRow = 1;
				oskCol = 0;
			}
			if (oskMode || active || padChat) {
				padChat = false;
				chatKeyboard(pad, dt);
				return;
			}
		} else if (oskMode) {
			oskMode = false;
			osk(false, 0, 0, false);
		}
		double w = canvasWidth(), h = canvasHeight();
		if (screen != lastScreen || cursorX < 0) {
			navMode = false;
			if (!(screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen)
				|| !(lastScreen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen)) {
				tabIdx = -1;
			}
			cursorX = w / 2;
			cursorY = h / 2;
			screenMode = false;           // the drawn cursor shows up once the pad is actually used here
		}
		// (a quick tap on Y or X is over before the screen it opens is there: it still came from the pad)
		if (!screenMode && !active && System.currentTimeMillis() - lastActive > OPENED_MS) {
			return;
		}
		if (!screenMode) {
			screenMode = true;
			int[] first = net.minecraft.client.gui.screens.inventory.SmpSlots.centers(screen);
			double f0 = mc.getWindow().getGuiScaledWidth() / Math.max(1.0, w);
			if (first != null) {                       // start on a slot, like the consoles
				snapTo(first, nearest(first, cursorX * f0, cursorY * f0, 1e9), f0);
			}
			org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
			holdUntil = System.currentTimeMillis() + 600;
		}
		double lx = dz(pad.get(0)), ly = dz(pad.get(1)), ry = dz(pad.get(3));
		// console-style in inventories and chests: the cursor slows down over a slot, settles on the nearest slot
		// centre when the stick is let go, and the d-pad jumps slot to slot
		int[] slots = net.minecraft.client.gui.screens.inventory.SmpSlots.centers(screen);
		double f = mc.getWindow().getGuiScaledWidth() / Math.max(1.0, w);       // GUI px per CSS px
		boolean moving = lx != 0 || ly != 0;
		if (moving) {
			double speed = CURSOR_PX_PER_S;
			if (slots != null && nearest(slots, cursorX * f, cursorY * f, SLOT_STICKY) >= 0) {
				speed *= 0.45;
			}
			cursorX = clamp(cursorX + curve(lx) * speed * dt, 0, w - 1);
			cursorY = clamp(cursorY + curve(ly) * speed * dt, 0, h - 1);
			org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
			if (screen instanceof SmpCards cards) {
				cards.follow(-1, -1);
			}
		} else if (screen instanceof SmpCards cards && cards.followed() != null) {
			int[] at = cards.followed();                    // the row slides under it: it stays on the card the d-pad went to
			if (Math.abs(at[0] / f - cursorX) > 0.5 || Math.abs(at[1] / f - cursorY) > 0.5) {
				cursorX = at[0] / f;
				cursorY = at[1] / f;
				org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
			}
		} else if (wasMoving && slots != null) {
			snapTo(slots, nearest(slots, cursorX * f, cursorY * f, SLOT_SNAP), f);
		} else if (System.currentTimeMillis() < holdUntil) {
			org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);          // or A pressed before the stick would click there
		}
		wasMoving = moving;
		if (moving) {
			navMode = false;
		}
		if (slots != null) {
			int dx = pressed(RIGHT) ? 1 : pressed(LEFT) ? -1 : 0, dy = pressed(DOWN) ? 1 : pressed(UP) ? -1 : 0;
			if (dx != 0 || dy != 0) {
				boolean row = dx != 0 && screen instanceof SmpCards;    // left and right stay in the row they are in, never on to the button below
				int to = step(slots, cursorX * f, cursorY * f, dx, dy, row ? ROW : Double.MAX_VALUE);
				if (to < 0 && row) {
					((SmpCards) screen).further(cursorY * f, dx);           // its last one on the screen: the row brings the next ones
				}
				snapTo(slots, to, f);
				if (to >= 0 && screen instanceof SmpCards cards) {
					cards.follow(slots[to], slots[to + 1]);
				}
			}
		} else if (keyUp < 0) {
			// plain menus (pause, options...): the d-pad moves the focus between buttons like the arrow keys, A presses
			// the focused one; the stick brings the free cursor back
			int key = pressed(RIGHT) ? 262 : pressed(LEFT) ? 263 : pressed(DOWN) ? 264 : pressed(UP) ? 265 : -1;
			if (key >= 0) {
				navMode = true;
				tapKey(key);
			}
		}
		int[] tabs = net.minecraft.client.gui.screens.inventory.SmpSlots.creativeTabs(screen);
		if (tabs != null && tabs.length > 0 && (pressed(LB) || pressed(RB))) {
			int n = tabs.length / 2;                        // creative tabs: click the next / previous one
			if (screen instanceof SmpCards cards) {
				tabIdx = cards.tabNow();
			} else if (screen instanceof SmpBrowseScreen browse) {
				tabIdx = browse.tabNow();
			}
			tabIdx = ((tabIdx < 0 ? 0 : tabIdx) + (pressed(RB) ? 1 : n - 1)) % n;
			org.lwjgl.sdl.SDLBrowser.smpInput(2, tabs[tabIdx * 2] / f, tabs[tabIdx * 2 + 1] / f);
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1);
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
		}
		drawCursor(cursorX, cursorY, !navMode);

		if (pressed(A) && navMode) {
			if (keyUp < 0) {
				tapKey(257);                                // Enter on the focused button
			}
		} else if (pressed(A)) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1);
			nudge();
			dragging = true;
		} else if (dragging && !now[A]) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			dragging = false;
		}
		// Y = the right button: a tap right-clicks (half a stack, one item, sort an empty slot); held while the cursor
		// moves, it spreads one item per slot like a right-drag
		if (pressed(Y)) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 1);
			nudge();
			rightDragging = true;
		} else if (rightDragging && !now[Y]) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 0);
			rightDragging = false;
		}
		// shift-click (move the stack across), one step per frame: input is queued and the game reads Shift when it
		// handles the click, so a same-frame Shift release would turn it into a plain click
		if (shiftClick == 1) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1);
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			shiftClick = 2;
		} else if (shiftClick == 2) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 340, 0);
			shiftClick = 0;
		}
		if (pressed(X) && shiftClick == 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 340, 1);
			shiftClick = 1;
		}
		if ((pressed(B) || pressed(START)) && !escPending) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 256, 1);
			escPending = true;
		}
		if (ry != 0) {
			scrollAcc += -curve(ry) * SCROLL_PER_S * dt;
			while (Math.abs(scrollAcc) >= 1) {
				double step = Math.signum(scrollAcc);
				org.lwjgl.sdl.SDLBrowser.smpInput(5, 0, step);
				scrollAcc -= step;
			}
		} else {
			scrollAcc = 0;
		}
	}

	/**
	 * A drag only takes in a slot the cursor moves over while the button is down, and the d-pad jumps straight to the
	 * next slot: a 1 px move (still inside the slot) right after the press makes the starting slot count too.
	 */
	private static double nudgeSign = 1;

	private static void nudge() {             // a move there and back in one frame folds into no move: stay 1 px over
		cursorX += nudgeSign;                 // (alternating, so repeated presses don't drift)
		nudgeSign = -nudgeSign;
		org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
	}

	private static void tapKey(int glfw) {               // key down now, up on the next frame (queued input)
		org.lwjgl.sdl.SDLBrowser.smpInput(0, glfw, 1);
		keyUp = glfw;
	}

	private static void chatKeyboard(Float32Array pad, double dt) {
		if (keyUp >= 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, keyUp, 0);
			keyUp = -1;
		}
		oskMode = true;
		int dx = pressed(RIGHT) ? 1 : pressed(LEFT) ? -1 : 0, dy = pressed(DOWN) ? 1 : pressed(UP) ? -1 : 0;
		double lx = dz(pad.get(0)), ly = dz(pad.get(1));          // the stick too, with key repeat
		if (Math.abs(lx) > 0.6 || Math.abs(ly) > 0.6) {
			oskRepeat -= dt;
			if (oskRepeat <= 0) {
				if (Math.abs(lx) > Math.abs(ly)) dx = lx > 0 ? 1 : -1;
				else dy = ly > 0 ? 1 : -1;
				oskRepeat = 0.18;
			}
		} else {
			oskRepeat = 0;
		}
		oskRow = (oskRow + dy + OSK.length) % OSK.length;
		oskCol = (oskCol + dx + 10) % 10;
		if (pressed(A)) {
			char c = OSK[oskRow].charAt(oskCol);
			if (c == '^') {
				oskShift = !oskShift;
			} else {
				char t = oskShift ? Character.toUpperCase(c) : c;
				if (oskShift && c == '/') t = '!';
				org.lwjgl.sdl.SDLBrowser.smpInput(4, t, 0);
				oskShift = false;
			}
		}
		if (pressed(Y)) oskShift = !oskShift;
		if (pressed(X)) org.lwjgl.sdl.SDLBrowser.smpInput(4, ' ', 0);
		if (pressed(B)) tapKey(259);                        // backspace
		if (pressed(LB)) tapKey(263);                       // text cursor left
		if (pressed(RB)) tapKey(262);                       // right
		if (pressed(START)) tapKey(257);                    // send
		if (pressed(BACK)) tapKey(256);                     // close chat (Back opened it)
		osk(true, oskRow, oskCol, oskShift);
	}

	private static void endScreen() {
		if (oskMode) {
			oskMode = false;
			osk(false, 0, 0, false);
		}
		if (keyUp >= 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, keyUp, 0);
			keyUp = -1;
		}
		if (shiftClick != 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 340, 0);
			shiftClick = 0;
		}
		if (dragging) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			dragging = false;
		}
		if (rightDragging) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 0);
			rightDragging = false;
		}
		if (screenMode || cursorX >= 0) {
			drawCursor(0, 0, false);
		}
		screenMode = false;
		cursorX = cursorY = -1;
	}

	// ---------------------------------------------------------------------------------------------------- helpers
	private static boolean pressed(int b) {
		return now[b] && !prev[b];
	}

	/** Index (pair index) of the slot centre nearest to (x, y) within `max` GUI px, or -1. */
	static int nearest(int[] c, double x, double y, double max) {
		int best = -1;
		double bd = max * max;
		for (int i = 0; i < c.length; i += 2) {
			double d = (c[i] - x) * (c[i] - x) + (c[i + 1] - y) * (c[i + 1] - y);
			if (d <= bd) {
				bd = d;
				best = i;
			}
		}
		return best;
	}

	/** The slot one step in direction (dx, dy): ahead of the cursor, nearest along the way, sideways counts double. */
	static int step(int[] c, double x, double y, int dx, int dy, double most) {
		int best = -1;
		double bs = Double.MAX_VALUE;
		for (int i = 0; i < c.length; i += 2) {
			double ax = c[i] - x, ay = c[i + 1] - y;
			double along = ax * dx + ay * dy, side = Math.abs(ax * dy - ay * dx);
			if (along < 4 || side > most) {
				continue;
			}
			double score = along + 2 * side;
			if (score < bs) {
				bs = score;
				best = i;
			}
		}
		return best;
	}

	/** GUI pixels up and down within which two things stand in one row. */
	private static final double ROW = 14;

	private static void snapTo(int[] c, int i, double f) {
		if (i < 0) {
			return;
		}
		cursorX = c[i] / f;
		cursorY = c[i + 1] / f;
		org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
	}

	/** The player's controller settings (Controller page, localStorage), re-read once a second. */
	private static void settings() {
		long ms = System.nanoTime() / 1_000_000L;
		if (ms - settingsAt < 1000) {
			return;
		}
		settingsAt = ms;
		lookSpeed = clamp(num(setting("look"), 1.0), 0.25, 3.0);
		DEADZONE = clamp(num(setting("dead"), 0.18), 0.05, 0.4);
		invertY = "1".equals(setting("invert"));
	}

	private static double num(String v, double d) {
		try {
			return v == null || v.isEmpty() ? d : Double.parseDouble(v);
		} catch (NumberFormatException e) {
			return d;
		}
	}

	@JSBody(params = {"k"}, script = "try { return localStorage.getItem('smp.pad.' + k) || ''; } catch (e) { return ''; }")
	static native String setting(String k);

	@JSBody(params = {"k", "v"}, script = "try { localStorage.setItem('smp.pad.' + k, v); } catch (e) {}")
	static native void setSetting(String k, String v);

	private static boolean released(int b) {
		return !now[b] && prev[b];
	}

	/** The on-screen keyboard (a page overlay above the chat line): rows of OSK, the selected key lit. */
	@JSBody(params = {"show", "row", "col", "shift"}, script = ""
		+ "var el = document.getElementById('smp-osk');"
		+ "if (!show) { if (el) el.style.display = 'none'; return; }"
		+ "var rows = ['1234567890', 'qwertyuiop', 'asdfghjkl/', '^zxcvbnm.?'];"
		+ "if (!el) {"
		+ "  el = document.createElement('div'); el.id = 'smp-osk';"
		+ "  el.style.cssText = 'position:fixed;left:50%;bottom:64px;transform:translateX(-50%);z-index:2500;pointer-events:none;'"
		+ "    + 'background:rgba(5,7,8,.9);border:1px solid #4f7a52;border-left:3px solid #8fd19e;padding:10px 12px;'"
		+ "    + 'font:14px \"JetBrains Mono\",ui-monospace,Menlo,monospace;color:#e9ecef;';"
		+ "  document.body.appendChild(el);"
		+ "}"
		+ "var key = el.__key || '';"
		+ "var now = row + ':' + col + ':' + shift;"
		+ "el.style.display = 'block';"
		+ "if (key === now) return;"
		+ "el.__key = now;"
		+ "var h = '';"
		+ "for (var r = 0; r < rows.length; r++) {"
		+ "  h += '<div style=\"display:flex;gap:4px;margin:3px 0\">';"
		+ "  for (var c = 0; c < 10; c++) {"
		+ "    var ch = rows[r][c], label = ch === '^' ? '\u21e7' : (shift ? (ch === '/' ? '!' : ch.toUpperCase()) : ch);"
		+ "    var on = r === row && c === col, lit = ch === '^' && shift;"
		+ "    h += '<div style=\"width:30px;height:30px;display:flex;align-items:center;justify-content:center;'"
		+ "      + (on ? 'background:#8fd19e;color:#050607;' : lit ? 'background:#4f7a52;' : 'background:rgba(255,255,255,.07);')"
		+ "      + '\">' + label + '</div>';"
		+ "  }"
		+ "  h += '</div>';"
		+ "}"
		+ "h += '<div style=\"margin-top:6px;font-size:11px;color:#9aa3a8;letter-spacing:.04em\">'"
		+ "  + 'A type \u00b7 X space \u00b7 B delete \u00b7 Y shift \u00b7 LB/RB move \u00b7 Start send \u00b7 Back close</div>';"
		+ "el.innerHTML = h;")
	private static native void osk(boolean show, int row, int col, boolean shift);

	@JSBody(script = "if (window.__smpInputUsed) { window.__smpInputUsed('pad'); }")
	private static native void markPad();

	@JSBody(params = {"down"}, script = "if (window.__smpVoice && window.__smpVoice.ptt) { window.__smpVoice.ptt(down); }")
	private static native void ptt(boolean down);

	/** The pad is being used: a button is down, or a stick moves away from where it rests (drift doesn't count). */
	private static boolean freshInput(Float32Array pad) {
		boolean fresh = false;
		for (int i = 0; i < 4; i++) {
			double v = pad.get(i);
			if (!restSet) {
				rest[i] = v;
			}
			if (Math.abs(v - rest[i]) > 0.3 && dz(v) != 0) {
				fresh = true;
			}
			rest[i] += (v - rest[i]) * 0.02;            // follows a slow drift, not a real push
		}
		restSet = true;
		for (int i = 0; i < BUTTONS; i++) {
			if (now[i]) {                                 // a held button is real use (buttons don't drift)
				fresh = true;
			}
		}
		return fresh;
	}

	/**
	 * Somebody is at the pad: a button is down, or a stick is out of its dead zone, held still too (a car held at full
	 * lock). A worn stick can rest a little outside the dead zone: near it only a stick that moves counts.
	 */
	private static boolean somebody(Float32Array pad) {
		boolean here = false;
		for (int i = 0; i < 4; i++) {
			double v = pad.get(i);
			boolean moved = Math.abs(v - was[i]) > 0.1;
			if (moved) {
				was[i] = v;
			}
			here |= dz(v) != 0 && (moved || Math.abs(v) > 0.35);
		}
		for (int i = 0; i < BUTTONS; i++) {
			here |= pad.get(4 + i) > (i == LT || i == RT ? 0.3f : 0.5f);   // (a trigger: a little gas is gas)
		}
		return here;
	}

	static double dz(double v) {
		double a = Math.abs(v);
		return a < DEADZONE ? 0 : Math.signum(v) * Math.min(1, (a - DEADZONE) / (1 - DEADZONE));
	}

	static double curve(double v) {
		return v * Math.abs(v);       // fine aim near the centre, fast turns at the edge
	}

	private static double clamp(double v, double lo, double hi) {
		return v < lo ? lo : v > hi ? hi : v;
	}

	/** The greeting is long and would lie over the road and the race's own hints: in a race car (one that burns no fuel,
	 *  SmpCarHud's sign too) it waits until I'm out, in any other until it has stood for a moment (an
	 *  automatic with no pedal pressed never quite stands: it creeps at walking pace, and that counts as standing). */
	private static boolean roadIsClear(long now) {
		if (SmpCarNet.myCar == 0) {
			standsSince = 0;
			return true;
		}
		var client = SmpCarNet.client();
		var seen = SmpCarNet.seen(SmpCarNet.myCar);
		var view = seen != null && client != null ? client.view(seen.id) : null;
		if (view == null || seen.spec == null || seen.spec.fuelIdle <= 0 && seen.spec.fuelPerBlock <= 0
				|| Math.abs(view.speed()) > seen.spec.creepSpeed + 0.5) {
			standsSince = 0;
			return false;
		}
		if (standsSince == 0) {
			standsSince = now;
		}
		return now - standsSince > STANDS_NS;
	}

	private static void greet(Minecraft mc) {
		setFlag();
		mc.gui.hud.getChat().addClientSystemMessage(Component.literal("▚ ").withColor(0x8fd19e)
			.append(Component.literal("Controller connected. ").withColor(0xffffff))
			.append(Component.literal("Sticks move and look, RT/LT break and use, A jump, B sneak, Y inventory, "
				+ "LB/RB hotbar, hold the right stick to talk, Start pause, Back chat (hold: quick menu). In menus the "
				+ "left stick moves a cursor, A clicks, B goes back. All buttons: Options → Controls → Controller.")
				.withColor(0xaaaaaa)));
	}

	/**
	 * [lx, ly, rx, ry, b0..b16] of the standard pad that sent input most recently, or null. Not simply the first one:
	 * a pad switched off and on comes back as a second entry while the stale one still says connected (owner's
	 * DualSense on Linux), and the stale one never moves.
	 */
	@JSBody(script = ""
		+ "var pads = navigator.getGamepads ? navigator.getGamepads() : [], p = null;"
		+ "for (var i = 0; i < pads.length; i++) {"
		+ "  var q = pads[i]; if (!q || !q.connected || q.mapping !== 'standard') continue;"
		+ "  if (!p || (q.timestamp || 0) > (p.timestamp || 0)) p = q;"
		+ "}"
		+ "if (p) {"
		+ "  var out = new Float32Array(21);"
		+ "  for (var a = 0; a < 4 && a < p.axes.length; a++) out[a] = p.axes[a];"
		+ "  for (var b = 0; b < 17 && b < p.buttons.length; b++) out[4 + b] = p.buttons[b].value || (p.buttons[b].pressed ? 1 : 0);"
		+ "  return out;"
		+ "}"
		+ "return null;")
	private static native Float32Array read();

	/** A button is down: sound may start (true once it runs). client/smp-sound.js */
	@JSBody(params = {"wanted"}, script = "return !window.__smpSound || window.__smpSound.button(wanted);")
	private static native boolean sound(boolean wanted);

	@JSBody(script = "var c = document.getElementById('game_frame'); return c ? c.getBoundingClientRect().width : 1;")
	private static native double canvasWidth();

	@JSBody(script = "var c = document.getElementById('game_frame'); return c ? c.getBoundingClientRect().height : 1;")
	private static native double canvasHeight();

	/** A drawn arrow at the virtual cursor (the OS cursor doesn't move); hidden as soon as the real mouse moves. */
	@JSBody(params = {"x", "y", "show"}, script = ""
		+ "var el = document.getElementById('smp-pad-cursor');"
		+ "if (!el) {"
		+ "  if (!show) return;"
		+ "  el = document.createElement('div'); el.id = 'smp-pad-cursor';"
		+ "  el.style.cssText = 'position:fixed;left:0;top:0;width:20px;height:30px;pointer-events:none;z-index:2000;display:none';"
		// a blocky Minecraft-style arrow: white with a black outline, drawn on a pixel grid
		+ "  el.innerHTML = '<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 15\" width=\"20\" height=\"30\""
		+ " shape-rendering=\"crispEdges\"><path fill=\"#000\" d=\"M0 0h1v1h1v1h1v1h1v1h1v1h1v1h1v1h1v1h1v2H6v1h1v2h1v2H6v-1H5v-2H4v1H3v1H2v1H1v1H0z\"/>"
		+ "<path fill=\"#fff\" d=\"M1 2h1v1h1v1h1v1h1v1h1v1h1v1h1v1H5v1h1v2h1v1H6v-1H5v-2H4v1H3v1H2v1H1z\"/></svg>';"
		+ "  document.body.appendChild(el);"
		+ "  document.addEventListener('mousemove', function (e) { if (e.isTrusted && e.movementX | e.movementY) el.style.display = 'none'; }, true);"
		+ "}"
		+ "var c = document.getElementById('game_frame'), r = c ? c.getBoundingClientRect() : {left: 0, top: 0};"
		+ "if (show) { el.style.transform = 'translate(' + (r.left + x) + 'px,' + (r.top + y) + 'px)'; }"
		+ "el.style.display = show ? 'block' : 'none';")
	private static native void drawCursor(double x, double y, boolean show);

	@JSBody(script = "try { return localStorage.getItem('smp.gamepad.greeted') || ''; } catch (e) { return ''; }")
	private static native String flag();

	@JSBody(script = "try { localStorage.setItem('smp.gamepad.greeted', '1'); } catch (e) {}")
	private static native void setFlag();
}
