// SMP: the pictures behind the menus (owner 2026-12-27). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.dialog.DialogScreen;
import net.minecraft.client.gui.screens.dialog.WaitingForResponseScreen;
import net.minecraft.client.renderer.texture.CubeMapTexture;
import org.teavm.jso.JSBody;

/**
 * Another of our panoramas each time the game loads and each time a player is back in a menu after a world (the game throws
 * the picture out of video memory in a world anyway). client/smp-menu.js chooses and fetches; here it goes into the game's
 * one cube texture in place of the bundle's plain dark faces, and fades in from exactly that colour. The old texture
 * is closed first: there is never a second set on the GPU. A resource pack with its own panorama keeps it.
 */
public final class SmpMenu {
	/** The bundle's faces (client/menu_background.py DARK), the page's splash colour. */
	private static final int DARK = 0x050607;
	private static final long FADE_MS = 900;
	/** A face's side on phones and other devices with little memory: 6 MB of video memory instead of 14. */
	private static final int SMALL = 512;
	private static boolean asking, broken;
	private static long shownAt;

	private SmpMenu() {
	}

	/** Every frame (SmpLock.frame), between two frames of the game. */
	static void frame(final Minecraft mc) {
		if (broken || !CubeMapTexture.smpWantsPicture(mc)) {
			if (asking) {
				asking = false;
				drop();
			}
			return;
		}
		asking = true;
		int size = poll(SmpHeavy.lowMemory() ? SMALL : 0);
		if (size <= 0) {
			return;
		}
		asking = false;
		take();
		if (CubeMapTexture.smpShowPicture(mc, size)) {
			shownAt = System.currentTimeMillis();
			shown();
		} else {
			broken = true;                               // this browser can't: the dark faces are back, no more tries
			System.out.println("[smp] menu background: upload failed");
		}
	}

	/** Gui.webScreenUnder: over the panorama or the world, under everything the screen draws. */
	static void under(final GuiGraphicsExtractor g, final Screen screen) {
		if (screen instanceof DialogScreen<?> || screen instanceof WaitingForResponseScreen) {
			// server dialogs (shops, bases, the how-it-works cards, the links page) write straight on the world and the
			// chat, without a panel: a ground dark enough to read on
			g.fill(0, 0, g.guiWidth(), g.guiHeight(), 0xD0000000 | DARK);
			return;
		}
		if (Minecraft.getInstance().level != null && !(screen instanceof LevelLoadingScreen)) {
			return;
		}
		int w = g.guiWidth(), h = g.guiHeight();
		float left = 1 - (System.currentTimeMillis() - shownAt) / (float) FADE_MS;
		if (left > 0) {
			g.fill(0, 0, w, h, Math.round(Math.min(1, left) * 255) << 24 | DARK);
		}
		if (screen instanceof SmpScreen) {
			shade(g, w / 2, h / 2 - 92, h / 2 + 26, 0.45f);
			g.fillGradient(0, h - 40, w, h - 12, DARK, 0x8C000000 | DARK);
			g.fill(0, h - 12, w, h, 0x8C000000 | DARK);
		} else if (screen instanceof ConnectScreen) {
			shade(g, w / 2, h / 2 - 82, h / 2 - 14, 0.4f);
		}
	}

	/** A soft dark cloud behind centred text, 320 wide at full strength, without an edge anywhere. */
	private static void shade(final GuiGraphicsExtractor g, final int cx, final int y0, final int y1, final float strength) {
		int half = 150, step = 8, steps = 12, soft = 28;
		column(g, cx - half, cx + half, y0, y1, soft, strength);
		for (int i = 0; i < steps; i++) {
			float t = 1 - (i + 0.5f) / steps;
			float a = strength * t * t * (3 - 2 * t);
			column(g, cx + half + i * step, cx + half + (i + 1) * step, y0, y1, soft, a);
			column(g, cx - half - (i + 1) * step, cx - half - i * step, y0, y1, soft, a);
		}
	}

	private static void column(final GuiGraphicsExtractor g, final int x0, final int x1, final int y0, final int y1, final int soft,
			final float strength) {
		int dark = Math.round(strength * 255) << 24 | DARK;
		g.fillGradient(x0, y0, x1, y0 + soft, DARK, dark);
		g.fill(x0, y0 + soft, x1, y1 - soft, dark);
		g.fillGradient(x0, y1 - soft, x1, y1, dark, DARK);
	}

	@JSBody(params = "px", script = "return window.__smpMenu ? window.__smpMenu.poll(px) | 0 : 0;")
	private static native int poll(int px);

	@JSBody(script = "window.__smpMenu.take();")
	private static native void take();

	@JSBody(script = "window.__smpMenu.shown();")
	private static native void shown();

	@JSBody(script = "if (window.__smpMenu) { window.__smpMenu.drop(); }")
	private static native void drop();
}
