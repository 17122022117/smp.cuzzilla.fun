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

	@JSBody(script = "return (window.__smpInputUsed && window.__smpInputUsed()) || 'kbm';")
	private static native String used();
}
