// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.InputConstants;
import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarInput;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;

/**
 * The driver's controls, sampled once a frame into the packed input the simulation steps with (docs/CARS-PLAN.md
 * § Survival "Driving controls"): W / S throttle and brake (the core reverses on a held brake), A / D steer, Space
 * handbrake, H horn, K headlights. Changing gear by hand (docs/GEARBOX-PLAN.md): the left mouse button or X up, the
 * right one or Z down, RB / LB on a pad, two buttons on a phone. With a screen open (chat, a menu) nothing is pressed; the lights stay as they are.
 *
 * The keys are the game's own bindings (forward, back, left, right, jump), so a player's rebinds drive too.
 */
final class SmpCarInput {
	static KeyMapping keyHorn, keyLights, keyShiftUp;
	private static boolean lights;
	private static double hornUntil;
	/** What other input devices hold (SmpGamepad, SmpTouch): NaN = not in use. */
	static double padThrottle = Double.NaN, padBrake = Double.NaN, padSteer = Double.NaN;
	static boolean padHandbrake, padHorn;
	private static double touchThrottle, touchBrake, touchSteer;
	private static boolean touchHandbrake, touchHorn;
	/** The last sample, for the HUD and the tests. */
	static double throttle, brake, steer;
	static boolean handbrake, horn;

	private SmpCarInput() {
	}

	/** Our bindings, added to the Controls screen with the others (SmpHud.bootOptions). */
	static KeyMapping[] keys(final KeyMapping[] others, final KeyMapping.Category cat) {
		keyHorn = new KeyMapping("key.smp.car.horn", InputConstants.KEY_H, cat);
		keyLights = new KeyMapping("key.smp.car.lights", InputConstants.KEY_K, cat);
		keyShiftUp = new KeyMapping("key.smp.car.shiftup", InputConstants.KEY_X, cat);   // (down: the gun's zoom key, SmpGuns.keyZoom: a driver has no gun)
		KeyMapping[] all = java.util.Arrays.copyOf(others, others.length + 3);
		all[others.length] = keyHorn;
		all[others.length + 1] = keyLights;
		all[others.length + 2] = keyShiftUp;
		return all;
	}

	/**
	 * SmpGamepad, every frame in the world: the pad's pedals and stick. True while this player drives (the pad's
	 * buttons then mean the car's). Triggers are analog; the stick's curve gives fine steering near the middle.
	 */
	static boolean pad(final double rt, final double lt, final double stick, final boolean hornHeld, final boolean lightsPressed) {
		CarClient c = SmpCarNet.client();
		if (c == null || c.driving() == 0) {
			padGone();
			return false;
		}
		padThrottle = rt < 0.04 ? 0 : rt;
		padBrake = lt < 0.04 ? 0 : lt;
		padSteer = Math.signum(stick) * Math.pow(Math.abs(stick), 1.6);       // (the dead zone is already taken off)
		padHorn = hornHeld;
		if (lightsPressed) {
			lights = !lights;
		}
		return true;
	}

	/** This client's player has the wheel of a car. */
	static boolean driving() {
		CarClient c = SmpCarNet.client();
		return c != null && c.driving() != 0;
	}

	static void toggleLights() {
		lights = !lights;
	}

	/** SmpTouch, every frame in the world while driving: the page's pedals and steering buttons. */
	static void touch(final double gas, final double brake, final double steerRight, final boolean hand, final boolean hornHeld) {
		touchThrottle = gas;
		touchBrake = brake;
		touchSteer = steerRight;
		touchHandbrake = hand;
		touchHorn = hornHeld;
	}

	static void touchGone() {
		touchThrottle = touchBrake = touchSteer = 0;
		touchHandbrake = touchHorn = touchUp = touchDown = false;
	}

	/** No pad, or a screen is open: it holds nothing. */
	static void padGone() {
		padThrottle = padBrake = padSteer = Double.NaN;
		padHandbrake = padHorn = padUp = padDown = false;
	}

	// ---------------------------------------------------------------------------------------------- the gearbox
	/** Remembered on this device: a phone starts automatic whatever the PC does. */
	private static final String MANUAL_KEY = "smp.car.manual";
	private static int manual = -1;
	static boolean padUp, padDown, touchUp, touchDown;
	/** The downshift key was tapped since the last look. */
	static boolean tapDown;
	/** A press is held at least this long, so a frame shorter than a physics step never loses it (s). */
	private static final double PRESS = 0.03;
	private static double upUntil, downUntil;
	private static boolean wasUp, wasDown, grabbed, mouseUp, mouseDown;
	/** What is sent now (the HUD, the tests), and how often each was pressed. */
	static boolean shiftUp, shiftDown;
	static int ups, downs;
	/** What the driver last steered or accelerated with: the words of the shift notes follow it. */
	private static int hands;
	private static final int KEYS = 0, PAD = 1, TOUCH = 2;

	/** How to change up (or down) with what is in the driver's hands. */
	static String how(final boolean up) {
		KeyMapping k = up ? keyShiftUp : SmpGuns.keyZoom;
		return hands == TOUCH ? up ? "the up button" : "the down button" : hands == PAD ? up ? "RB" : "LB"
			: (up ? "left click or " : "right click or ") + (k == null ? "?" : SmpHud.keyName(k));
	}

	/** The driver changes gear: the choice in the car menu, or this car lets nobody else do it (the drag strip). */
	static boolean manual() {
		return chosen() || forced();
	}

	static boolean chosen() {
		if (manual < 0) {
			manual = "1".equals(SmpHud.lsGet(MANUAL_KEY)) ? 1 : 0;
		}
		return manual == 1;
	}

	/** The drag strip: by hand only. */
	static boolean forced() {
		CarClient c = SmpCarNet.client();
		return c != null && c.driving() != 0 && c.ownState() != null && c.ownState().manualOnly;
	}

	/** The car menu's button (Net.S_BOX). */
	static void choose(final boolean on) {
		manual = on ? 1 : 0;
		SmpHud.lsSet(MANUAL_KEY, on ? "1" : "0");
	}

	/**
	 * The mouse shifts while the car is in manual: a driver's clicks do nothing else (apply_smp.py swallows them), except
	 * with food or a drink in a hand, and the racing menu's item while the car stands. The click that takes the cursor
	 * back into the game is not one.
	 */
	private static void mouse(final Minecraft mc, final boolean free, final CarClient client) {
		boolean had = grabbed;
		grabbed = free && mc.mouseHandler.isMouseGrabbed();
		boolean counts = grabbed && had && manual() && !SmpCarNet.eatsOrDrinks();
		boolean left = mc.options.keyAttack.isDown(), right = mc.options.keyUse.isDown();
		if (!grabbed || !had) {                             // held since before the game had the cursor: not a press
			skipUp = left;
			skipDown = right;
		}
		skipUp &= left;
		skipDown &= right;
		mouseUp = counts && left && !skipUp;
		mouseDown = counts && right && !skipDown && !(SmpCarNet.holdsWheelItem() && standing(client));
	}

	private static boolean skipUp, skipDown;

	static boolean standing(final CarClient client) {
		return client == null || client.ownState() == null || client.ownState().speed() < 1;
	}

	private static int shifts(final Minecraft mc, final double now, final boolean free, final CarClient client) {
		mouse(mc, free, client);
		// a tap shorter than a frame is over before anyone reads the key as held: its click still counts, now or never
		boolean tapUp = tapped(keyShiftUp), on = manual(), up = false, down = false;
		boolean downNow = tapped(SmpGuns.keyZoom) | tapDown;           // (SmpGuns may have taken it first)
		tapDown = false;
		if (on && free) {
			up = mouseUp || padUp || touchUp || tapUp || keyShiftUp != null && keyShiftUp.isDown();
			down = mouseDown || padDown || touchDown || downNow || SmpGuns.keyZoom != null && SmpGuns.keyZoom.isDown();
		}
		if (up && !wasUp) {
			upUntil = now + PRESS;
			ups++;
		}
		if (down && !wasDown) {
			downUntil = now + PRESS;
			downs++;
		}
		wasUp = up;
		wasDown = down;
		shiftUp = on && (up || now < upUntil);
		shiftDown = on && (down || now < downUntil);
		return (on ? CarInput.MANUAL : 0) | (shiftUp ? CarInput.SHIFT_UP : 0) | (shiftDown ? CarInput.SHIFT_DOWN : 0);
	}

	/** Pressed since the last look (all its clicks are taken). */
	private static boolean tapped(final KeyMapping k) {
		boolean any = false;
		while (k != null && k.consumeClick()) {
			any = true;
		}
		return any;
	}

	static void reset() {
		tapDown = padUp = padDown = touchUp = touchDown = shiftUp = shiftDown = wasUp = wasDown = false;
		upUntil = downUntil = 0;
		lights = false;
		throttle = brake = steer = 0;
		handbrake = horn = false;
	}

	static boolean lights() {
		return lights;
	}

	/** A crash felt in the hands: every connected pad that can shake does, harder and longer for a harder hit (m/s). */
	static void rumble(final double impact) {
		double strength = Math.max(0.15, Math.min(1, impact / 14));
		rumbles++;
		shake(strength, Math.min(1, strength * 1.3), 80 + 260 * strength);
	}

	static int rumbles;

	/**
	 * The roll cap held the wheel back (CarState.rollCapped: the car would tip over at this lock and speed): a short,
	 * light buzz in the hands where a pad can shake, once as it starts and at most every 0.6 s, so a pad driver feels why
	 * the car will not turn tighter (no pad connected: nothing happens; capRumbles counts the cue for the tests).
	 */
	static void capped(final boolean capped, final double now) {
		if (capped && !wasCapped && now - cappedAt >= 0.6) {
			cappedAt = now;
			capRumbles++;
			shake(0, 0.3, 70);
		}
		wasCapped = capped;
	}

	private static boolean wasCapped;
	private static double cappedAt = Double.NEGATIVE_INFINITY;
	static int capRumbles;

	@org.teavm.jso.JSBody(params = {"strong", "weak", "ms"}, script = "try { var pads = navigator.getGamepads ? navigator.getGamepads() : [];"
		+ " for (var i = 0; i < pads.length; i++) { var a = pads[i] && pads[i].vibrationActuator;"
		+ " if (a && a.playEffect) { a.playEffect('dual-rumble', { duration: ms, strongMagnitude: strong, weakMagnitude: weak }).catch(function () {}); } } }"
		+ " catch (e) {}")
	private static native void shake(double strong, double weak, double ms);

	/** The controls as they are now, packed for {@link CarClient#frame}. */
	static int sample(final double now, final CarClient client) {
		Minecraft mc = Minecraft.getInstance();
		Options o = mc.options;
		boolean free = mc.gui.screen() == null;             // chat or a menu open: hands off
		double t = 0, b = 0, s = 0;
		boolean hand = false, hornNow = false;
		if (free) {
			t = o.keyUp.isDown() ? 1 : 0;
			b = o.keyDown.isDown() ? 1 : 0;
			s = (o.keyRight.isDown() ? 1 : 0) - (o.keyLeft.isDown() ? 1 : 0);
			hand = o.keyJump.isDown();
			hornNow = keyHorn != null && keyHorn.isDown();
			while (keyLights != null && keyLights.consumeClick()) {
				lights = !lights;
			}
			if (!Double.isNaN(padThrottle)) {
				t = Math.max(t, padThrottle);
			}
			if (!Double.isNaN(padBrake)) {
				b = Math.max(b, padBrake);
			}
			if (!Double.isNaN(padSteer) && s == 0) {
				s = padSteer;
			}
			hand |= padHandbrake | touchHandbrake;
			hornNow |= padHorn | touchHorn;
			t = Math.max(t, touchThrottle);
			b = Math.max(b, touchBrake);
			if (s == 0) {
				s = touchSteer;
			}
		} else if (keyLights != null) {
			while (keyLights.consumeClick()) {         // typed into a text box: not a switch
			}
		}
		if (touchThrottle > 0 || touchBrake > 0 || touchSteer != 0 || touchUp || touchDown) {
			hands = TOUCH;
		} else if (padThrottle > 0.1 || padBrake > 0.1 || padUp || padDown) {
			hands = PAD;
		} else if (t > 0 || b > 0) {
			hands = KEYS;
		}
		throttle = t;
		brake = b;
		steer = s;
		handbrake = hand;
		horn = hornNow;
		int flags = (hand ? CarInput.HANDBRAKE : 0) | (hornNow ? CarInput.HORN : 0) | (lights ? CarInput.LIGHTS : 0)
			| shifts(mc, now, free, client);
		return CarInput.pack(t, b, s, flags);
	}
}
