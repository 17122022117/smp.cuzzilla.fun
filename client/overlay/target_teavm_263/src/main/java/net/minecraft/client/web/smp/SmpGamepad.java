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
 * World:  left stick move · right stick look · RT attack/break · LT use · A jump · B sneak · X drop · Y inventory
 *         LB/RB hotbar · left-stick click sprint · Start pause · Back chat
 *         d-pad up perspective · down player list (hold) · left screenshot (F2, gallery) · right swap offhand
 * Screens: left stick cursor · A click (hold to drag) · Y right-click · X shift-click · B / Start back
 *          right stick scroll
 */
public final class SmpGamepad {
	private SmpGamepad() {
	}

	// Gamepad API standard mapping
	static final int A = 0, B = 1, X = 2, Y = 3, LB = 4, RB = 5, LT = 6, RT = 7, BACK = 8, START = 9, LS = 10, RS = 11,
		UP = 12, DOWN = 13, LEFT = 14, RIGHT = 15, BUTTONS = 17;
	static final double DEADZONE = 0.18;
	static final double MOVE_THRESHOLD = 0.35;
	static final double LOOK_DEG_PER_S = 260;      // full right-stick deflection, sensitivity 1.0
	static final double CURSOR_PX_PER_S = 900;     // full left-stick deflection in screens (CSS px)
	static final double SCROLL_PER_S = 12;         // wheel clicks per second at full deflection

	private static final boolean[] prev = new boolean[BUTTONS];
	private static final boolean[] now = new boolean[BUTTONS];
	private static long lastNanos;
	private static boolean held;        // we hold some key bindings right now (released when the pad goes away)
	private static boolean sprintToggled;
	private static Screen lastScreen;
	private static boolean screenMode;
	private static double cursorX = -1, cursorY = -1, scrollAcc;
	private static boolean dragging, escPending;
	private static int shiftClick;     // 0 idle, 1 Shift is down (click next frame), 2 clicked (release Shift)
	private static boolean greeted;

	public static void frame() {
		Float32Array pad = read();
		long t = System.nanoTime();
		double dt = lastNanos == 0 ? 0 : Math.min(0.1, (t - lastNanos) / 1e9);
		lastNanos = t;
		Minecraft mc = Minecraft.getInstance();
		if (pad == null || mc == null || mc.options == null) {
			releaseWorld(mc);
			endScreen();
			return;
		}
		for (int i = 0; i < BUTTONS; i++) {
			now[i] = pad.get(4 + i) > 0.5f;
		}
		boolean active = anyInput(pad);
		if (active && !greeted) {
			greet(mc);
		}
		Screen screen = mc.gui.screen();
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

		boolean fwd = ly < -MOVE_THRESHOLD, back = ly > MOVE_THRESHOLD;
		boolean left = lx < -MOVE_THRESHOLD, right = lx > MOVE_THRESHOLD;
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
		hold(o.keyPlayerList, now[DOWN]);
		held = true;

		if (pressed(X)) SmpKeys.click(o.keyDrop);
		if (pressed(Y)) SmpKeys.click(o.keyInventory);
		if (pressed(BACK)) SmpKeys.click(o.keyChat);
		if (pressed(UP)) SmpKeys.click(o.keyTogglePerspective);
		if (pressed(LEFT)) SmpKeys.click(o.keyScreenshot);
		if (pressed(RIGHT)) SmpKeys.click(o.keySwapOffhand);
		if (pressed(LB) || pressed(RB)) {
			int slot = mc.player.getInventory().getSelectedSlot();
			SmpKeys.click(o.keyHotbarSlots[(slot + (pressed(RB) ? 1 : 8)) % 9]);
		}
		if (pressed(START)) {
			releaseWorld(mc);
			mc.pauseGame(false);
			return;
		}

		if (rx != 0 || ry != 0) {
			double sens = 0.4 + o.sensitivity().get() * 1.2;          // vanilla 0..1, default 0.5 → 1.0
			double yaw = curve(rx) * LOOK_DEG_PER_S * sens * dt;
			double pitch = curve(ry) * LOOK_DEG_PER_S * 0.75 * sens * dt;
			if (o.invertMouseY().get()) {
				pitch = -pitch;
			}
			mc.player.turn(yaw / 0.15, pitch / 0.15);                  // Entity.turn scales by 0.15
		}
	}

	private static final java.util.Set<KeyMapping> ours = new java.util.HashSet<>();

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
		if (!held) {
			return;
		}
		held = false;
		sprintToggled = false;
		for (KeyMapping m : ours) {
			m.setDown(false);
		}
		ours.clear();
	}

	// -------------------------------------------------------------------------------------------------- screens
	private static void screen(Minecraft mc, Screen screen, Float32Array pad, double dt, boolean active) {
		double w = canvasWidth(), h = canvasHeight();
		if (screen != lastScreen || cursorX < 0) {
			cursorX = w / 2;
			cursorY = h / 2;
			screenMode = false;           // the drawn cursor shows up once the pad is actually used here
		}
		if (!screenMode && !active) {
			return;
		}
		if (!screenMode) {
			screenMode = true;
			org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
		}
		double lx = dz(pad.get(0)), ly = dz(pad.get(1)), ry = dz(pad.get(3));
		if (lx != 0 || ly != 0) {
			cursorX = clamp(cursorX + curve(lx) * CURSOR_PX_PER_S * dt, 0, w - 1);
			cursorY = clamp(cursorY + curve(ly) * CURSOR_PX_PER_S * dt, 0, h - 1);
			org.lwjgl.sdl.SDLBrowser.smpInput(2, cursorX, cursorY);
		}
		drawCursor(cursorX, cursorY, true);

		if (pressed(A)) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1);
			dragging = true;
		} else if (dragging && !now[A]) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			dragging = false;
		}
		if (pressed(Y)) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 1);
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 0);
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

	private static void endScreen() {
		if (shiftClick != 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 340, 0);
			shiftClick = 0;
		}
		if (dragging) {
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			dragging = false;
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

	private static boolean anyInput(Float32Array pad) {
		for (int i = 0; i < 4; i++) {
			if (dz(pad.get(i)) != 0) {
				return true;
			}
		}
		for (int i = 0; i < BUTTONS; i++) {
			if (now[i]) {
				return true;
			}
		}
		return false;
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

	private static void greet(Minecraft mc) {
		greeted = true;
		if (mc.player == null || "1".equals(flag())) {
			return;
		}
		setFlag();
		mc.gui.hud.getChat().addClientSystemMessage(Component.literal("▚ ").withColor(0x8fd19e)
			.append(Component.literal("Controller connected. ").withColor(0xffffff))
			.append(Component.literal("Sticks move and look, RT/LT break and use, A jump, B sneak, Y inventory, "
				+ "LB/RB hotbar, Start pause. In menus the left stick moves a cursor, A clicks, B goes back.")
				.withColor(0xaaaaaa)));
	}

	/** [lx, ly, rx, ry, b0..b16] of the first connected standard pad, or null. */
	@JSBody(script = ""
		+ "var pads = navigator.getGamepads ? navigator.getGamepads() : [];"
		+ "for (var i = 0; i < pads.length; i++) {"
		+ "  var p = pads[i]; if (!p || !p.connected || p.mapping !== 'standard') continue;"
		+ "  var out = new Float32Array(21);"
		+ "  for (var a = 0; a < 4 && a < p.axes.length; a++) out[a] = p.axes[a];"
		+ "  for (var b = 0; b < 17 && b < p.buttons.length; b++) out[4 + b] = p.buttons[b].value || (p.buttons[b].pressed ? 1 : 0);"
		+ "  return out;"
		+ "}"
		+ "return null;")
	private static native Float32Array read();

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
		+ "  el.style.cssText = 'position:fixed;left:0;top:0;width:0;height:0;pointer-events:none;z-index:2000;'"
		+ "    + 'border-left:7px solid #fff;border-right:7px solid transparent;border-bottom:11px solid transparent;'"
		+ "    + 'border-top:11px solid #fff;filter:drop-shadow(0 0 1px #000) drop-shadow(0 0 1px #000);transform-origin:0 0;'"
		+ "    + 'display:none';"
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
