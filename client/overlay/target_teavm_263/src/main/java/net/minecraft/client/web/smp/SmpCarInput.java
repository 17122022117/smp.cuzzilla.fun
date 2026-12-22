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

	static void reset() {
		lights = false;
		throttle = brake = steer = 0;
		handbrake = horn = false;
	}

	static boolean lights() {
		return lights;
	}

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
			hand |= padHandbrake;
			hornNow |= padHorn;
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
