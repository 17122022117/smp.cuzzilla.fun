// SMP: what this player plays with right now, for the texts that name a key or a button. Smp overlay.

package net.minecraft.client.web.smp;

import org.teavm.jso.JSBody;

/** The same answer as the input badge beside a name (client/smp-guard.js section 11): the last input used. */
final class SmpInput {
	private SmpInput() {
	}

	/** The one of these texts that fits: keyboard and mouse (also while nothing was used yet), phone, controller. */
	static String text(final String keys, final String touch, final String pad) {
		String mode = used();
		return "touch".equals(mode) ? touch : "pad".equals(mode) ? pad : keys;
	}

	/** What a right-click in the world is here. On a phone a tap on the picture only looks around unless "Screen taps" is on
	 *  (client/smp-touch.js); the Use button always works. */
	static String use() {
		String touch = taps() ? "tap" : "press Use";
		return text(SmpFullscreen.touchOnly() ? touch : "right-click", touch, "LT");
	}

	/** The same before a thing: "right-click the TV", "press Use on the TV". */
	static String useOn() {
		String use = use();
		return "right-click".equals(use) || "tap".equals(use) ? use : use + " on";
	}

	@JSBody(script = "try { return localStorage.getItem('smp.touch.taps') === '1'; } catch (e) { return false; }")
	private static native boolean taps();

	@JSBody(script = "return (window.__smpInputUsed && window.__smpInputUsed()) || 'kbm';")
	private static native String used();
}
