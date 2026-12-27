// SMP: "click to play" while the game waits for the mouse. Part of the smp overlay, not upstream.
package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.lwjgl.sdl.SDLBrowser;
import org.teavm.jso.JSBody;

/**
 * A browser only gives a page the mouse on a click or a key press, and refuses it for a moment after Esc. The click that
 * takes it does nothing else (SDLBrowser.smpWantsCursor, client/apply_smp.py; owner 2026-12-27: it used to break blocks on
 * the creative test plot). So that a click without effect explains itself, a small line under the crosshair says so.
 */
final class SmpClick {
	private SmpClick() {}

	private static final String TEXT = "click to play";
	private static final long AFTER_MS = 600;                 // closing a menu usually gets the mouse back by itself
	private static final long PAD_MS = 10_000;                // a controller plays without the mouse

	private static long since;
	private static boolean shown;

	/** Every frame (SmpHud.frame). */
	static void frame(final Minecraft mc) {
		long now = System.currentTimeMillis();
		boolean waits = mc.gui.screen() == null && now - SmpGamepad.lastActive > PAD_MS && SDLBrowser.smpWantsCursor();
		if (!waits) {
			since = 0;
		} else if (since == 0) {
			since = now;
		}
		boolean show = waits && now - since >= AFTER_MS;
		if (show != shown) {
			shown = show;
			probe(show);
		}
	}

	/** Part of the cached HUD's fingerprint: it is rebuilt when the line comes or goes. */
	static long hash() {
		return shown ? 0x51C1C4B1E5L : 0L;
	}

	static void draw(final GuiGraphicsExtractor g) {
		if (shown) {
			Minecraft mc = Minecraft.getInstance();
			SmpHudKit.text(g, TEXT, (g.guiWidth() - mc.font.width(TEXT)) / 2, g.guiHeight() / 2 + 14, 0xFFFFFFFF);
		}
	}

	@JSBody(params = "on", script = "window.__smpClickHint = on;")
	private static native void probe(boolean on);
}
