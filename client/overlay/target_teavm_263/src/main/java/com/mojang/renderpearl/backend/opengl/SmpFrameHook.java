// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** GlCommandEncoder isn't public: this same-package door sets its screenshot hook (SmpGallery, apply_smp.py). */
public final class SmpFrameHook {
	private SmpFrameHook() {
	}

	public static void install(final BooleanSupplier wanted, final BiConsumer<Integer, Integer> grab) {
		GlCommandEncoder.webFrameWanted = wanted;
		GlCommandEncoder.webFrameGrab = grab;
	}
}
