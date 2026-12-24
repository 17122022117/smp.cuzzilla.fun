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
 * handbrake, H horn, K headlights. With a screen open (chat, a menu) nothing is pressed; the lights stay as they are.
 *
 * The keys are the game's own bindings (forward, back, left, right, jump), so a player's rebinds drive too.
 */
final class SmpCarInput {
	static KeyMapping keyHorn, keyLights;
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
		KeyMapping[] all = java.util.Arrays.copyOf(others, others.length + 2);
		all[others.length] = keyHorn;
		all[others.length + 1] = keyLights;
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
		touchHandbrake = touchHorn = false;
	}

	/** No pad, or a screen is open: it holds nothing. */
	static void padGone() {
		padThrottle = padBrake = padSteer = Double.NaN;
		padHandbrake = padHorn = false;
	}

	static void reset() {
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
		throttle = t;
		brake = b;
		steer = s;
		handbrake = hand;
		horn = hornNow;
		int flags = (hand ? CarInput.HANDBRAKE : 0) | (hornNow ? CarInput.HORN : 0) | (lights ? CarInput.LIGHTS : 0);
		return CarInput.pack(t, b, s, flags);
	}
}
