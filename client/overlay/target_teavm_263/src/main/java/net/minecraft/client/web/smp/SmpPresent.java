package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;

/**
 * Who plays is there. The game draws 30 frames a second after a minute without input and 10 after ten minutes
 * (FramerateLimitTracker; SmpOptions keeps that on: a forgotten tab costs little), but it only hears key and button
 * events and the mouse: a controller, a finger on the glass, a key or button that is simply held, and somebody who watches a TV were nobody.
 */
final class SmpPresent {
	private SmpPresent() {
	}

	/** Every frame, after SmpGamepad and SmpTouch. */
	static void frame() {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && (org.lwjgl.sdl.SDLBrowser.smpHeld() || SmpGamepad.present || SmpTouch.finger() || SmpTvNet.watched())) {
			mc.getFramerateLimitTracker().onInputReceived();
		}
	}
}
