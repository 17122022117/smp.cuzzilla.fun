// SMP season finale on screen ("signal loss", owner 2026-12-10), drawn by the game (owner 2026-12-23). Smp overlay.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.teavm.jso.JSBody;

/**
 * As the season's signal fades, the picture gets pixel static, scanlines, a dark veil in the last minutes and short
 * glitches (a colour flash and torn bands). It used to be page elements over the game (client/smp-signal.js); now the
 * HUD draws it (Hud.webHudLate, before the voice badge), as a vanilla screen overlay would: F1 hides it with the HUD.
 * The strength still comes from the voice socket (gateway {"t":"signal"}, window.__smpVoice.signal()). A clear signal
 * draws nothing. prefers-reduced-motion: one still veil, never a glitch. The static is a 160x90 texture refreshed 8
 * times a second and stretched over the screen in one quad (no per-pixel HUD fills).
 */
public final class SmpSignal {
	private static final Identifier ID = Identifier.fromNamespaceAndPath("smp", "signal_static");
	private static final int TW = 160, TH = 90;
	private static final int[] GLITCH = {0xFF8FD19E, 0xFF5FD3E0, 0xFFD05FC8, 0xFFC8A24A};
	private static NativeImage img;
	private static DynamicTexture tex;
	private static float strength = 1;
	private static int still = -1;                       // prefers-reduced-motion, read once (-1 = not yet)
	private static boolean drawnOnce;
	private static long nextNoise, nextStep, flickerUntil, nextPublish;
	private static int noiseFrame, flickers, glitchColor, tear;
	private static final java.util.Random RNG = new java.util.Random();

	private SmpSignal() {
	}

	/** Every frame (SmpHud.frame). */
	static void frame(final Minecraft mc) {
		float v = (float) Math.max(0, Math.min(1, signal()));
		boolean was = strength < 0.999F;
		strength = v;
		long now = System.currentTimeMillis();
		if (v >= 0.999F) {
			if (was) {
				publish(now, true);
			}
			return;
		}
		if (still < 0) {
			still = reducedMotion() ? 1 : 0;
		}
		if (tex == null) {
			img = new NativeImage(TW, TH, true);
			tex = new DynamicTexture(() -> "smp signal static", img);
			mc.getTextureManager().register(ID, tex);
		}
		if (now >= nextNoise && !(still == 1 && drawnOnce)) {     // reduced motion: one still veil
			nextNoise = now + 125;
			drawnOnce = true;
			noiseFrame++;
			for (int y = 0; y < TH; y++) {
				for (int x = 0; x < TW; x++) {
					int n = RNG.nextInt(256);
					img.setPixel(x, y, 0xFF000000 | ((int) (n * 0.56F) << 16) | ((int) (n * 0.82F) << 8) | (int) (n * 0.62F));
				}
			}
			tex.upload();
		}
		if (still == 0 && now >= nextStep) {                       // a glitch: ~1/16 chance per step at full loss
			nextStep = now + 125;
			float loss = 1 - v;
			if (now > flickerUntil && RNG.nextFloat() < loss * loss * 0.06F) {
				flickers++;
				flickerUntil = now + 80 + RNG.nextInt(120);
				glitchColor = GLITCH[RNG.nextInt(GLITCH.length)];
				tear = Math.round((RNG.nextFloat() - 0.5F) * 18 * loss);
			}
		}
		publish(now, false);
	}

	static boolean glitching() {
		return still == 0 && System.currentTimeMillis() < flickerUntil;
	}

	/** In the HUD fingerprint: a new static frame or a glitch rebuilds the cached HUD. */
	static long hash() {
		return strength >= 0.999F ? 0L : (noiseFrame * 31L + (glitching() ? 7 : 0)) * 0x2545F4914F6CDD1DL ^ Float.floatToIntBits(strength);
	}

	static float shade() {
		return strength < 0.2F ? Math.min(0.45F, 0.45F - strength) : 0F;
	}

	/** Hud.webHudLate, first: true (animating) while the signal isn't clear. */
	static boolean draw(final GuiGraphicsExtractor g) {
		if (strength >= 0.999F || tex == null) {
			return false;
		}
		int w = g.guiWidth(), h = g.guiHeight();
		float loss = 1 - strength;
		float sh = shade();
		if (sh > 0) {
			g.fill(0, 0, w, h, ((int) (sh * 255) << 24));
		}
		float a = still == 1 ? Math.min(0.12F, loss * 0.15F) : Math.min(0.35F, loss * loss * 0.35F + 0.02F);
		int color = ((int) (a * 255) << 24) | 0xFFFFFF;
		g.blit(RenderPipelines.GUI_TEXTURED, ID, 0, 0, 0F, 0F, w, h, TW, TH, TW, TH, color);
		for (int y = 0; y < h; y += 3) {                           // faint green scanlines
			g.fill(0, y, w, y + 1, 0x0F8FD19E);
		}
		if (glitching()) {
			g.fill(0, 0, w, h, (0x38 << 24) | (glitchColor & 0xFFFFFF));
			for (int i = 0; i < 3; i++) {                           // torn bands: strips of static, shifted sideways
				int y0 = (int) ((noiseFrame * 37L + i * 53L) % Math.max(1, h - 12));
				int bh = 3 + (i * 5 + noiseFrame) % 9;
				g.blit(RenderPipelines.GUI_TEXTURED, ID, tear * (i % 2 == 0 ? 1 : -1), y0, 0F, (float) (y0 * TH / Math.max(1, h)), w, bh,
					TW, Math.max(1, bh * TH / Math.max(1, h)), TW, TH, 0x90FFFFFF);
			}
		}
		return true;
	}

	private static String lastPublished = "";

	private static void publish(final long now, final boolean force) {
		if (!force && now < nextPublish) {
			return;
		}
		nextPublish = now + 250;
		boolean shown = strength < 0.999F;
		String s = "{\"strength\":" + strength + ",\"shown\":" + shown + ",\"flickers\":" + flickers + ",\"still\":" + (still == 1)
			+ ",\"touch\":false,\"shade\":" + (shown ? shade() : 0) + ",\"blend\":\"\",\"drawnBy\":\"game\",\"frames\":" + noiseFrame + "}";
		if (!s.equals(lastPublished)) {
			lastPublished = s;
			publishState(s);
		}
	}

	@JSBody(script = "try { return window.__smpVoice && window.__smpVoice.signal ? +window.__smpVoice.signal() : 1; } catch (e) { return 1; }")
	private static native double signal();

	@JSBody(script = "try { return matchMedia('(prefers-reduced-motion: reduce)').matches; } catch (e) { return false; }")
	private static native boolean reducedMotion();

	@JSBody(params = "s", script = "if (window.__smpSignal && window.__smpSignal.game) { window.__smpSignal.game(s); }")
	private static native void publishState(String s);
}
