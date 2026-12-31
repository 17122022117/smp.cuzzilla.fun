// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import com.mojang.blaze3d.webgl.WebGL2RenderingContext;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSObject;

/**
 * A TV screen's hole in the canvas (SmpTv, docs/TV-PLAN.md): the GL side. Everything it touches is put back, from what the
 * engine knows it set (GlStateManager.SmpState, GlApi.smpRebind). NEVER ask the card in a frame (gl.getParameter, isEnabled,
 * getError ...): the answer waits for all that is queued. Until 2026-12-30 it asked about 20 things a frame, and with a busy
 * card the game stood still for up to 2 s at a time. test_tv_client counts them. Three jobs:
 * <ul>
 * <li>{@link #fill}: the canvas alpha to 1 (the sky, fog, the HUD and some packs leave it below 1, which shows the page
 * behind the canvas), outside the screen's outline (every frame with a hole, last thing before the canvas: inside it the
 * hole and whatever covers it are already right), or everywhere (a shader pack: its passes wrote the whole frame again;
 * the hole comes back with {@link #punch}).</li>
 * <li>{@link #copyDepth} + {@link #punch}: with a shader pack. Its post passes overwrite the hole, and they leave the
 * main depth not as the world wrote it, so the depth is copied BEFORE them (only the screen's box) and the hole is
 * punched again where the copy holds the screen's own depth: a pixel gets the hole only where the screen was the
 * nearest thing drawn, the same test the world pass made (equality, so it holds whichever depth convention the pack's
 * programs write: 26.3's reversed one or the ordinary one). A stencil mark would need every later draw (translucents, particles, entities) to
 * clear it where it covers the screen, which means touching every pipeline; the depth copy needs one copy.</li>
 * <li>{@link #lensOpaque}: a scope's eyepiece (SmpLens paints a copy of the world into it) covers the screen
 * completely: alpha 1 where the current stencil step lets the paint through. Kept apart from SmpLens' own code.</li>
 * </ul>
 * {@link #active} is true in a frame that has a hole (the TV is on screen); nothing here runs otherwise.
 */
public final class SmpTvHole {
	public static boolean active;

	private SmpTvHole() {
	}

	private static final float[] outline = new float[12];
	private static int outlineN;

	/** SmpTv: this frame has a hole, inside this outline (pixels, as {@link #fill}; copied: the caller goes on to the next TV with it). */
	public static void open(final float[] poly, final int n) {
		System.arraycopy(poly, 0, outline, 0, n * 2);
		outlineN = n;
		active = true;
	}

	/** presentTexture, once per frame, with the finished picture: does it have a hole? Then the alpha goes to 1 outside the
	 *  screen's outline first (here at the end: the HUD's translucent parts lower it too). A frame without the world (a menu after
	 *  leaving with a TV in view) never sets {@link #active} again, so it is used up here. */
	public static boolean take(final com.mojang.renderpearl.api.textures.GpuTexture color) {
		boolean hole = active;
		active = false;
		if (hole) {
			fill(color, outline, outlineN);
		}
		return hole;
	}

	private static final GlStateManager.SmpState kept = new GlStateManager.SmpState();
	private static final int[] rects = new int[8];
	private static final int UNIT = 7, STENCIL_TEST = 2960, ALWAYS = 519;
	private static boolean stencil;

	/** The state our passes want, set through the engine's books, so they stay right. Blending goes off for good: whoever went past the
	 *  books before, it is off now, and the next pass binds its pipeline and with it the blending it wants. Until 2026-12-28 it was switched off
	 *  behind the engine's back: a menu's dark see-through background, drawn next, was painted solid over the world. */
	private static void begin(final int w, final int h) {
		kept.keep();
		GlApi.smpRects(rects);
		GlStateManager._enableBlend(0);
		GlStateManager._disableBlend(0);
		GlStateManager._disableDepthTest();
		GlStateManager._disableCull();
		GlStateManager._disableScissorTest();
		GlStateManager._disablePolygonOffset();
		stencil = SmpStencil.on();
		if (stencil) {
			GlApi.glDisable(STENCIL_TEST);
		}
		GlApi.glViewport(0, 0, w, h);
	}

	/** unit: the texture unit the pass used, -1 = none. */
	private static void end(final int unit) {
		kept.putBack();
		if (stencil) {
			GlApi.glEnable(STENCIL_TEST);
		}
		if (rects[2] >= 0) {
			GlApi.glViewport(rects[0], rects[1], rects[2], rects[3]);
		}
		if (rects[6] >= 0) {
			GlApi.glScissor(rects[4], rects[5], rects[6], rects[7]);
		}
		GlApi.smpRebind(unit);
	}

	/** After a plain blit to the canvas (which copies the game's alpha, see GlApi.smpHole): alpha 1 everywhere, no hole. */
	public static void opaqueCanvas(final boolean hole) {
		if (!hole) {
			kept.keep();
			GlStateManager._disableScissorTest();
			GlStateManager._colorMaskAll(false, false, false, true);
			jsOpaqueCanvas(GlApi.smpGl());
			kept.putBack();
			GlApi.smpRebind(-1);
		}
	}

	@JSBody(params = "gl", script = "gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null); gl.clearBufferfv(gl.COLOR, 0, [0, 0, 0, 1]);")
	private static native void jsOpaqueCanvas(WebGL2RenderingContext gl);

	/** poly: the screen's outline in pixels (x, y pairs, convex, up to 6 points; n 0 = fill everything). */
	public static void fill(final com.mojang.renderpearl.api.textures.GpuTexture color, final float[] poly, final int n) {
		if (color instanceof GlTexture c) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			int w = color.getWidth(0), h = color.getHeight(0);
			jsInit(gl);
			begin(w, h);
			GlStateManager._colorMaskAll(false, false, false, true);
			jsFill(gl, GlApi.smpTexture(c.glId()), w, h, toJs(poly, n * 2), n);
			end(-1);
		}
	}

	/** box: the screen's box in pixels (x0, y0, x1, y1). */
	public static void copyDepth(final com.mojang.renderpearl.api.textures.GpuTexture depth, final int[] box) {
		if (depth instanceof GlTexture d) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			int w = depth.getWidth(0), h = depth.getHeight(0);
			jsInit(gl);
			begin(w, h);
			GlStateManager._enableScissorTest();
			GlApi.glScissor(box[0], box[1], Math.max(0, box[2] - box[0]), Math.max(0, box[3] - box[1]));
			GlStateManager._enableDepthTest();
			GlStateManager._depthFunc(ALWAYS);
			GlStateManager._depthMask(true);
			GlStateManager._colorMaskAll(false, false, false, false);
			jsCopyDepth(gl, GlApi.smpTexture(d.glId()), w, h, UNIT);
			end(UNIT);
		}
	}

	/** clip: the four corners' clip coordinates (x, y, z, w each) as the world was drawn. */
	public static void punch(final com.mojang.renderpearl.api.textures.GpuTexture color, final float[] clip) {
		if (color instanceof GlTexture c) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			int w = color.getWidth(0), h = color.getHeight(0);
			jsInit(gl);
			begin(w, h);
			GlStateManager._colorMaskAll(true, true, true, true);
			jsPunch(gl, GlApi.smpTexture(c.glId()), w, h, toJs(clip, 16), UNIT);
			end(UNIT);
		}
	}

	/** Alpha 1 through the current stencil step (depth ALWAYS, no blend: the "view" step), on the first draw buffer only. */
	public static void lensOpaque() {
		if (active && GlApi.getFramebufferBinding(36009) > 0) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			jsInit(gl);
			int[] bufs = GlApi.smpDrawBuffers();
			boolean many = bufs != null && bufs.length > 1;
			kept.keep();
			GlStateManager._colorMaskAll(false, false, false, true);
			jsLens(gl, many ? bufs[0] : 0);
			if (many) {
				GlApi.smpDrawBuffersAgain();
			}
			kept.putBack();
			GlApi.smpRebind(-1);
		}
	}

	private static JSObject toJs(final float[] a, final int n) {
		JSObject arr = jsArray(n);
		for (int i = 0; i < n; i++) {
			jsSet(arr, i, a[i]);
		}
		return arr;
	}

	@JSBody(params = "n", script = "return new Float32Array(n);")
	private static native JSObject jsArray(int n);

	@JSBody(params = {"a", "i", "v"}, script = "a[i] = v;")
	private static native void jsSet(JSObject a, int i, float v);

	@JSBody(params = "gl", script = ""
		+ "if (gl.__smpTv) { return; } var S = gl.__smpTv = {vao: gl.createVertexArray(), cfb: gl.createFramebuffer(), smp: gl.createSampler(), fbs: []};"
		+ "gl.samplerParameteri(S.smp, gl.TEXTURE_MIN_FILTER, gl.NEAREST); gl.samplerParameteri(S.smp, gl.TEXTURE_MAG_FILTER, gl.NEAREST);"
		+ "gl.samplerParameteri(S.smp, gl.TEXTURE_COMPARE_MODE, gl.NONE);"
		+ "var sh = function (t, src) { var s = gl.createShader(t); gl.shaderSource(s, src); gl.compileShader(s); return s; };"
		+ "var prog = function (name, vs, fs, unis) { var p = gl.createProgram(); gl.attachShader(p, sh(gl.VERTEX_SHADER, '#version 300 es\\n' + vs));"
		+ "  gl.attachShader(p, sh(gl.FRAGMENT_SHADER, '#version 300 es\\nprecision highp float;\\n' + fs)); gl.linkProgram(p);"
		+ "  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) { console.error('[smp] tv ' + name + ': ' + gl.getProgramInfoLog(p)); return null; }"
		+ "  var o = {p: p}; unis.forEach(function (u) { o[u] = gl.getUniformLocation(p, u); }); return o; };"
		+ "var full = 'void main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }';"
		// alpha 1 outside a convex outline, dilated by a pixel (the hole's own edge pixels stay the hole's)
		+ "S.fill = prog('fill', full, 'uniform vec2 q[6];\\nuniform int n;\\nuniform float side;\\nout vec4 o;\\n"
		+ "void main() { if (n > 2) { bool inside = true; for (int i = 0; i < 6; i++) { if (i >= n) { break; } vec2 a = q[i], b = q[i + 1 < n ? i + 1 : 0];"
		+ " vec2 e = b - a; float d = side * (e.x * (gl_FragCoord.y - a.y) - e.y * (gl_FragCoord.x - a.x)) / max(length(e), 1e-3); if (d < -1.0) { inside = false; } }"
		+ " if (inside) { discard; } } o = vec4(0.0, 0.0, 0.0, 1.0); }', ['q', 'n', 'side']);"
		+ "S.punch = prog('punch', 'uniform vec4 q[4];\\nvoid main() { int v = gl_VertexID; int i = v == 0 ? 0 : v == 1 ? 1 : v == 2 ? 2 : v == 3 ? 0 : v == 4 ? 2 : 3; gl_Position = q[i]; }',"
		// the hole where the nearest depth kept before the pack's passes IS the screen's own depth: 26.3's reversed depth,
		// or the ordinary one (1 - d) if the pack wrote that; a little slack for a pack's sub-pixel jitter (TAA)
		+ "  'uniform highp sampler2D d;\\nout vec4 o;\\nvoid main() { float z = gl_FragCoord.z, c = texelFetch(d, ivec2(gl_FragCoord.xy), 0).r;"
		+ " float tol = 2.0 * fwidth(z) + 2e-6; if (abs(c - z) > tol && abs(c - (1.0 - z)) > tol) { discard; } o = vec4(0.0); }', ['q', 'd']);"
		+ "S.copy = prog('depth copy', full, 'uniform highp sampler2D d;\\nvoid main() { gl_FragDepth = texelFetch(d, ivec2(gl_FragCoord.xy), 0).r; }', ['d']);"
		+ "S.lens = prog('lens', full, 'out vec4 o;\\nvoid main() { o = vec4(0.0, 0.0, 0.0, 1.0); }', []);"
		// a framebuffer for each colour texture we draw into (the main picture, what a pack presents), checked once: the check waits for the card
		+ "S.colour = function (ct, w, h) { var l = S.fbs, e, i; if (S.w !== w || S.h !== h) { l.forEach(function (x) { gl.deleteFramebuffer(x.fb); }); l.length = 0; S.w = w; S.h = h; }"
		+ "  for (i = 0; i < l.length; i++) { if (l[i].ct === ct) { gl.bindFramebuffer(gl.FRAMEBUFFER, l[i].fb); return l[i].ok; } }"
		+ "  if (l.length > 2) { gl.deleteFramebuffer(l.shift().fb); }"
		+ "  e = {ct: ct, fb: gl.createFramebuffer()}; l.push(e); gl.bindFramebuffer(gl.FRAMEBUFFER, e.fb);"
		+ "  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, ct, 0); return e.ok = S.whole(); };"
		+ "S.whole = function () { var ok = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE; if (!ok) { console.error('[smp] tv: incomplete framebuffer'); } return ok; };")
	private static native void jsInit(WebGL2RenderingContext gl);

	@JSBody(params = {"gl", "ct", "w", "h", "q", "n"}, script = ""
		+ "var S = gl.__smpTv; if (!ct || !S.fill || !S.colour(ct, w, h)) { return; }"
		+ "gl.bindVertexArray(S.vao); gl.useProgram(S.fill.p);"
		+ "var a = 0; for (var i = 0; i < n; i++) { var j = (i + 1) % n; a += q[i * 2] * q[j * 2 + 1] - q[j * 2] * q[i * 2 + 1]; }"
		+ "var v = new Float32Array(12); v.set(q.subarray(0, Math.min(12, n * 2))); gl.uniform2fv(S.fill.q, v); gl.uniform1i(S.fill.n, n); gl.uniform1f(S.fill.side, a < 0 ? -1 : 1);"
		+ "gl.drawArrays(gl.TRIANGLES, 0, 3);")
	private static native void jsFill(WebGL2RenderingContext gl, JSObject ct, int w, int h, JSObject q, int n);

	@JSBody(params = {"gl", "dt", "w", "h", "unit"}, script = ""
		+ "var S = gl.__smpTv; if (!dt || !S.copy) { return; }"
		+ "gl.activeTexture(gl.TEXTURE0 + unit); gl.bindFramebuffer(gl.FRAMEBUFFER, S.cfb);"
		+ "if (!S.depth || S.dw !== w || S.dh !== h) { if (S.depth) { gl.deleteTexture(S.depth); }"
		+ "  S.depth = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, S.depth); gl.texStorage2D(gl.TEXTURE_2D, 1, gl.DEPTH_COMPONENT32F, w, h);"
		+ "  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);"
		+ "  S.dw = w; S.dh = h; S.copied = false;"
		+ "  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.TEXTURE_2D, S.depth, 0); gl.drawBuffers([gl.NONE]); gl.readBuffer(gl.NONE); S.cok = S.whole(); }"
		+ "if (!S.cok) { return; }"
		+ "gl.bindVertexArray(S.vao); gl.bindTexture(gl.TEXTURE_2D, dt); gl.bindSampler(unit, S.smp); gl.useProgram(S.copy.p); gl.uniform1i(S.copy.d, unit);"
		+ "gl.drawArrays(gl.TRIANGLES, 0, 3); S.copied = true;")
	private static native void jsCopyDepth(WebGL2RenderingContext gl, JSObject dt, int w, int h, int unit);

	@JSBody(params = {"gl", "ct", "w", "h", "q", "unit"}, script = ""
		+ "var S = gl.__smpTv; if (!ct || !S.punch || !S.copied || S.dw !== w || S.dh !== h) { return; } S.copied = false; if (!S.colour(ct, w, h)) { return; }"
		+ "gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, S.depth); gl.bindSampler(unit, S.smp);"
		+ "gl.bindVertexArray(S.vao); gl.useProgram(S.punch.p); gl.uniform4fv(S.punch.q, q); gl.uniform1i(S.punch.d, unit); gl.drawArrays(gl.TRIANGLES, 0, 6);")
	private static native void jsPunch(WebGL2RenderingContext gl, JSObject ct, int w, int h, JSObject q, int unit);

	/** first: the draw buffer to keep of several, 0 = there is only one. */
	@JSBody(params = {"gl", "first"}, script = ""
		+ "var S = gl.__smpTv; if (!S.lens) { return; } if (first) { gl.drawBuffers([first]); }"
		+ "gl.useProgram(S.lens.p); gl.bindVertexArray(S.vao); gl.drawArrays(gl.TRIANGLES, 0, 3);")
	private static native void jsLens(WebGL2RenderingContext gl, int first);
}
