// SMP cars: the big lettering of the drift points (docs/DRIFT-PLAN.md § On screen). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSObject;
import org.teavm.jso.JSProperty;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Bold Arial, stretched wide, with a thin black outline, as on the classic drift servers. The browser draws it (it joins Arabic letters
 * and sets them right to left, which the game's pixel font can't) in the screen's own pixels, white, into a texture; the colour is
 * the tint. A line is drawn again only when its text or the size changes, the digits once per size: outlines and fills apart, so a
 * digit's outline never covers its neighbour. Without Arial on the device: Arimo and Noto Sans Arabic (brand/fonts), the Arabic
 * narrowed to Arial's width. A browser that won't hand out drawn pixels (fingerprint protection) gets the game's font.
 */
final class SmpHype {
	private static final Identifier LINE = Identifier.fromNamespaceAndPath("smp", "hype_line"), DIGITS = Identifier.fromNamespaceAndPath("smp", "hype_digits");
	private static final String GLYPHS = "0123456789,";
	/** The line's text and size as drawn into the texture. */
	private static String lineText = "";
	private static int linePx, lineW, lineH, digitPx, cellW, cellH;
	private static double[] advance = new double[GLYPHS.length()];
	private static boolean plain;
	/** For the tests: how often something was drawn by the browser. */
	static int drawn;

	private SmpHype() {
	}

	interface Drawing extends JSObject {
		@JSProperty
		int getW();

		@JSProperty
		int getH();

		@JSProperty
		Int8Array getRgba();
	}

	/** Fonts, once: Arial if the device has it with its Arabic (known by a word's width), else ours. State: 0 not asked, 1 loading, 2 ready. */
	@JSBody(script = "var h = window.__smpHype; if (h) { return h.state; }"
		+ "h = window.__smpHype = { state: 1, latin: 'sans-serif', arabic: 'sans-serif', narrow: 1 };"
		+ "var x = document.createElement('canvas').getContext('2d');"
		+ "var add = function (name, src) { return new FontFace(name, src, { weight: '700' }).load().then(function (f) { document.fonts.add(f); return true; }, function () { return false; }); };"
		+ "var wide = function (font, text) { x.font = 'bold 1000px ' + font; return x.measureText(text).width; };"
		+ "add('SmpArial', 'local(\"Arial Bold\"), local(\"Arial-BoldMT\")').then(function (arial) {"
		+ "  var jobs = [];"
		+ "  if (arial) { h.latin = 'SmpArial'; } else { jobs.push(add('SmpArimo', 'url(brand/arimo-bold.woff2)').then(function (ok) { if (ok) { h.latin = 'SmpArimo'; } })); }"
		+ "  if (arial && Math.abs(wide('SmpArial', '\\u0643\\u0645\\u0644') - 1226) < 12) { h.arabic = 'SmpArial'; }"
		+ "  else { jobs.push(add('SmpNoto', 'url(brand/noto-arabic-bold.woff2)').then(function (ok) { if (ok) { h.arabic = 'SmpNoto'; h.narrow = 0.76; } })); }"
		+ "  return Promise.all(jobs); }).then(function () { h.state = 2; }, function () { h.state = 2; });"
		+ "return 1;")
	private static native int fonts();

	/** One text, white on black outline ({@code part} 0), or only its outline (1) or fill (2), each glyph of {@code cells} in its own cell when it isn't 0. */
	@JSBody(params = {"text", "px", "cells"}, script = "var h = window.__smpHype, ar = /[\\u0600-\\u06ff]/.test(text), sx = 1.263 * (ar ? h.narrow : 1);"
		+ "var c = document.createElement('canvas'), x = c.getContext('2d', { willReadFrequently: true });"
		+ "var font = 'bold ' + px + 'px ' + (ar ? h.arabic : h.latin) + ', sans-serif', pad = Math.ceil(px * 0.12) + 1, up = Math.round(px * 0.98);"
		+ "x.font = font; x.direction = ar ? 'rtl' : 'ltr';"
		+ "var H = Math.ceil(px * 1.36) + 2 * pad;"
		+ "if (cells) { c.width = cells * text.length; c.height = 2 * H; }"
		+ "else { var m = x.measureText(text); c.width = Math.max(1, Math.ceil(m.width * sx) + 2 * pad); c.height = H; }"
		+ "x.font = font; x.direction = ar ? 'rtl' : 'ltr'; x.textBaseline = 'alphabetic'; x.lineJoin = 'round'; x.lineWidth = px * 0.1; x.strokeStyle = '#000'; x.fillStyle = '#fff';"
		+ "var put = function (s, left, top, what) { x.textAlign = 'left'; x.setTransform(sx, 0, 0, 1, left, top + pad + up);"
		+ "  if (what !== 2) { x.strokeText(s, 0, 0); } if (what !== 1) { x.fillText(s, 0, 0); } };"
		+ "if (cells) { for (var i = 0; i < text.length; i++) { put(text[i], i * cells + pad, 0, 1); put(text[i], i * cells + pad, H, 2); } }"
		+ "else { put(text, pad, 0, 0); }"
		+ "var d = x.getImageData(0, 0, c.width, c.height).data;"
		+ "return { w: c.width, h: c.height, rgba: new Int8Array(d.buffer, d.byteOffset, d.length) };")
	private static native Drawing draw(String text, int px, int cells);

	@JSBody(params = {"text", "px"}, script = "var h = window.__smpHype, x = document.createElement('canvas').getContext('2d');"
		+ "x.font = 'bold ' + px + 'px ' + h.latin + ', sans-serif'; return x.measureText(text).width * 1.263;")
	private static native double width(String text, int px);

	/** Asked for as soon as a drift map's points show, so the first slide has its letters. */
	static boolean ready() {
		return fonts() == 2;
	}

	static boolean plain() {
		return plain;
	}

	private static void upload(final Identifier id, final Drawing d) {
		byte[] p = d.getRgba().copyToJavaArray();
		int w = d.getW(), h = d.getH();
		drawn++;
		// the corner is always clear; a browser that answers with noise or nothing at all can't be used
		boolean any = false;
		for (int i = 3; i < p.length && !any; i += 4) {
			any = p[i] != 0;
		}
		if (p[3] != 0 || !any) {
			plain = true;
			return;
		}
		NativeImage img = new NativeImage(w, h, false);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int i = (y * w + x) * 4;
				img.setPixelABGR(x, y, (p[i + 3] & 0xFF) << 24 | (p[i + 2] & 0xFF) << 16 | (p[i + 1] & 0xFF) << 8 | p[i] & 0xFF);
			}
		}
		Supplier<String> label = id::toString;
		Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(label, img));       // (closes the one before)
	}

	/** Height of one line's box and from its top to the digits' feet, in screen pixels. */
	private static int pad(final int px) {
		return (int) Math.ceil(px * 0.12) + 1;
	}

	/** The line's width in screen pixels (drawn into its texture if it changed). */
	static int line(final String text, final int px) {
		if (!text.equals(lineText) || px != linePx) {
			Drawing d = draw(text, px, 0);
			lineW = d.getW();
			lineH = d.getH();
			upload(LINE, d);
			lineText = text;
			linePx = px;
		}
		return lineW;
	}

	/** Draws the last {@link #line} with its middle at cx; everything in screen pixels (the pose is scaled to them). */
	static void drawLine(final GuiGraphicsExtractor g, final int cx, final int top, final int rgb) {
		g.blit(RenderPipelines.GUI_TEXTURED, LINE, cx - lineW / 2, top - pad(linePx), 0f, 0f, lineW, lineH, lineW, lineH, 0xFF000000 | rgb);
	}

	private static void digits(final int px) {
		if (px == digitPx) {
			return;
		}
		double most = 0;
		for (int i = 0; i < GLYPHS.length(); i++) {
			advance[i] = width(GLYPHS.substring(i, i + 1), px);
			most = Math.max(most, advance[i]);
		}
		cellW = (int) Math.ceil(most) + 2 * pad(px) + 2;
		Drawing d = draw(GLYPHS, px, cellW);
		cellH = d.getH() / 2;
		upload(DIGITS, d);
		digitPx = px;
	}

	static int numberWidth(final String n, final int px) {
		digits(px);
		double w = 0;
		for (int i = 0; i < n.length(); i++) {
			w += advance[GLYPHS.indexOf(n.charAt(i))];
		}
		return (int) Math.ceil(w);
	}

	/** A number of digits and commas, its middle at cx. */
	static void drawNumber(final GuiGraphicsExtractor g, final String n, final int cx, final int top, final int px, final int rgb) {
		int left = cx - numberWidth(n, px) / 2, pad = pad(px);
		for (int part = 0; part < 2; part++) {
			double x = left;
			for (int i = 0; i < n.length(); i++) {
				int k = GLYPHS.indexOf(n.charAt(i));
				g.blit(RenderPipelines.GUI_TEXTURED, DIGITS, (int) Math.round(x) - pad, top - pad, (float) (k * cellW), (float) (part * cellH), cellW, cellH,
					cellW * GLYPHS.length(), 2 * cellH, 0xFF000000 | rgb);
				x += advance[k];
			}
		}
	}
}
