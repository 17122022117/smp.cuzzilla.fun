// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import com.mojang.blaze3d.webgl.WebGL2RenderingContext;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSObject;

/**
 * A TV screen's hole in the canvas (SmpTv, docs/TV-PLAN.md): the GL side. Raw GL, everything it touches put back (the
 * engine's state caches stay right). Three jobs:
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

	private static float[] outline;
	private static int outlineN;

	/** SmpTv: this frame has a hole, inside this outline (pixels, as {@link #fill}). */
	public static void open(final float[] poly, final int n) {
		outline = poly;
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

	/** After a plain blit to the canvas (which copies the game's alpha, see GlApi.smpHole): alpha 1 everywhere, no hole. */
	public static void opaqueCanvas(final boolean hole) {
		if (!hole) {
			jsOpaqueCanvas(GlApi.smpGl());
		}
	}

	@JSBody(params = "gl", script = ""
		+ "var fd = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING), cm = gl.getParameter(gl.COLOR_WRITEMASK), cc = gl.getParameter(gl.COLOR_CLEAR_VALUE), sc = gl.isEnabled(gl.SCISSOR_TEST);"
		+ "gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null); gl.disable(gl.SCISSOR_TEST); gl.colorMask(false, false, false, true); gl.clearColor(0, 0, 0, 1); gl.clear(gl.COLOR_BUFFER_BIT);"
		+ "gl.colorMask(cm[0], cm[1], cm[2], cm[3]); gl.clearColor(cc[0], cc[1], cc[2], cc[3]); if (sc) { gl.enable(gl.SCISSOR_TEST); } gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, fd);")
	private static native void jsOpaqueCanvas(WebGL2RenderingContext gl);

	/** poly: the screen's outline in pixels (x, y pairs, convex, up to 6 points; n 0 = fill everything). */
	public static void fill(final com.mojang.renderpearl.api.textures.GpuTexture color, final float[] poly, final int n) {
		if (color instanceof GlTexture c) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			jsInit(gl);
			jsFill(gl, GlApi.smpTexture(c.glId()), color.getWidth(0), color.getHeight(0), toJs(poly, n * 2), n);
		}
	}

	/** box: the screen's box in pixels (x0, y0, x1, y1). */
	public static void copyDepth(final com.mojang.renderpearl.api.textures.GpuTexture depth, final int[] box) {
		if (depth instanceof GlTexture d) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			jsInit(gl);
			jsCopyDepth(gl, GlApi.smpTexture(d.glId()), depth.getWidth(0), depth.getHeight(0), box[0], box[1], box[2], box[3]);
		}
	}

	/** clip: the four corners' clip coordinates (x, y, z, w each) as the world was drawn. */
	public static void punch(final com.mojang.renderpearl.api.textures.GpuTexture color, final float[] clip) {
		if (color instanceof GlTexture c) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			jsInit(gl);
			jsPunch(gl, GlApi.smpTexture(c.glId()), color.getWidth(0), color.getHeight(0), toJs(clip, 16));
		}
	}

	public static void lensOpaque() {
		if (active) {
			WebGL2RenderingContext gl = GlApi.smpGl();
			jsInit(gl);
			jsLens(gl);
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
		+ "if (gl.__smpTv) { return; } var S = gl.__smpTv = {vao: gl.createVertexArray(), fb: gl.createFramebuffer(), pfb: gl.createFramebuffer(),"
		+ "  cfb: gl.createFramebuffer(), smp: gl.createSampler(), unit: 7};"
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
		// blending and the colour mask are kept PER DRAW BUFFER by the engine (OES_draw_buffers_indexed; a shader pack's
		// targets differ: a player's translucent layers leave blending on for some and off for others). gl.disable(BLEND)
		// and gl.colorMask set every buffer at once, so putting back "the" state from buffer 0 left the others wrong and
		// the engine's cache stale: MakeUp's passes then drew the whole world black whenever a player was in view.
		+ "S.ix = gl.getExtension('OES_draw_buffers_indexed'); S.nbuf = S.ix ? gl.getParameter(gl.MAX_DRAW_BUFFERS) : 0;"
		+ "S.save = function () { var bli = [], cmi = []; for (var i = 0; i < S.nbuf; i++) { bli.push(gl.getIndexedParameter(gl.BLEND, i));"
		+ "  cmi.push(gl.getIndexedParameter(gl.COLOR_WRITEMASK, i)); }"
		+ "  return {bli: bli, cmi: cmi, prog: gl.getParameter(gl.CURRENT_PROGRAM), vao: gl.getParameter(gl.VERTEX_ARRAY_BINDING), vp: gl.getParameter(gl.VIEWPORT),"
		+ "  sb: gl.getParameter(gl.SCISSOR_BOX), dt: gl.isEnabled(gl.DEPTH_TEST), bl: gl.isEnabled(gl.BLEND), cu: gl.isEnabled(gl.CULL_FACE), sc: gl.isEnabled(gl.SCISSOR_TEST),"
		+ "  po: gl.isEnabled(gl.POLYGON_OFFSET_FILL), stc: gl.isEnabled(gl.STENCIL_TEST), df: gl.getParameter(gl.DEPTH_FUNC), dm: gl.getParameter(gl.DEPTH_WRITEMASK),"
		+ "  cm: gl.getParameter(gl.COLOR_WRITEMASK), pf: gl.getParameter(gl.POLYGON_OFFSET_FACTOR), pu: gl.getParameter(gl.POLYGON_OFFSET_UNITS),"
		+ "  fd: gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING), fr: gl.getParameter(gl.READ_FRAMEBUFFER_BINDING)}; };"
		+ "S.plain = function (w, h) { gl.viewport(0, 0, w, h); gl.disable(gl.DEPTH_TEST); gl.disable(gl.BLEND); gl.disable(gl.CULL_FACE); gl.disable(gl.SCISSOR_TEST);"
		+ "  gl.disable(gl.POLYGON_OFFSET_FILL); gl.disable(gl.STENCIL_TEST); gl.bindVertexArray(S.vao); };"
		+ "S.restore = function (st) { var en = function (c, on) { (on ? gl.enable : gl.disable).call(gl, c); };"
		+ "  gl.useProgram(st.prog); gl.bindVertexArray(st.vao); gl.viewport(st.vp[0], st.vp[1], st.vp[2], st.vp[3]); gl.scissor(st.sb[0], st.sb[1], st.sb[2], st.sb[3]);"
		+ "  en(gl.DEPTH_TEST, st.dt); en(gl.CULL_FACE, st.cu);"
		+ "  if (S.nbuf) { for (var i = 0; i < S.nbuf; i++) { if (st.bli[i]) { S.ix.enableiOES(gl.BLEND, i); } else { S.ix.disableiOES(gl.BLEND, i); }"
		+ "    var m = st.cmi[i]; S.ix.colorMaskiOES(i, m[0], m[1], m[2], m[3]); } }"
		+ "  else { en(gl.BLEND, st.bl); gl.colorMask(st.cm[0], st.cm[1], st.cm[2], st.cm[3]); }"
		+ "  en(gl.SCISSOR_TEST, st.sc); en(gl.POLYGON_OFFSET_FILL, st.po); en(gl.STENCIL_TEST, st.stc);"
		+ "  gl.depthFunc(st.df); gl.depthMask(st.dm); gl.polygonOffset(st.pf, st.pu);"
		+ "  gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, st.fd); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, st.fr); };"
		// own framebuffers: the main colour alone (fill), main colour + our depth copy (punch), our depth copy alone (copy)
		+ "S.colour = function (fb, ct, dt) { gl.bindFramebuffer(gl.FRAMEBUFFER, fb); if (fb.__c !== ct || fb.__d !== dt) { fb.__c = ct; fb.__d = dt;"
		+ "  if (ct !== undefined) { gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, ct, 0); gl.drawBuffers([ct ? gl.COLOR_ATTACHMENT0 : gl.NONE]); }"
		+ "  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.TEXTURE_2D, dt || null, 0);"
		+ "  fb.__ok = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE; if (!fb.__ok) { console.error('[smp] tv: incomplete framebuffer'); } }"
		+ "  return fb.__ok; };")
	private static native void jsInit(WebGL2RenderingContext gl);

	@JSBody(params = {"gl", "ct", "w", "h", "q", "n"}, script = ""
		+ "var S = gl.__smpTv; if (!ct || !S.fill) { return; } var st = S.save();"
		+ "if (S.colour(S.fb, ct, null)) { S.plain(w, h); gl.colorMask(false, false, false, true); gl.useProgram(S.fill.p);"
		+ "  var a = 0; for (var i = 0; i < n; i++) { var j = (i + 1) % n; a += q[i * 2] * q[j * 2 + 1] - q[j * 2] * q[i * 2 + 1]; }"
		+ "  var v = new Float32Array(12); v.set(q.subarray(0, Math.min(12, n * 2))); gl.uniform2fv(S.fill.q, v); gl.uniform1i(S.fill.n, n); gl.uniform1f(S.fill.side, a < 0 ? -1 : 1);"
		+ "  gl.drawArrays(gl.TRIANGLES, 0, 3); }"
		+ "S.restore(st);")
	private static native void jsFill(WebGL2RenderingContext gl, JSObject ct, int w, int h, JSObject q, int n);

	@JSBody(params = {"gl", "dt", "w", "h", "x0", "y0", "x1", "y1"}, script = ""
		+ "var S = gl.__smpTv; if (!dt || !S.copy) { return; }"
		+ "if (!S.depth || S.dw !== w || S.dh !== h) { if (S.depth) { gl.deleteTexture(S.depth); } var keep = gl.getParameter(gl.TEXTURE_BINDING_2D);"
		+ "  S.depth = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, S.depth); gl.texStorage2D(gl.TEXTURE_2D, 1, gl.DEPTH_COMPONENT32F, w, h);"
		+ "  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);"
		+ "  gl.bindTexture(gl.TEXTURE_2D, keep); S.dw = w; S.dh = h; }"
		+ "var st = S.save(); st.au = gl.getParameter(gl.ACTIVE_TEXTURE); gl.activeTexture(gl.TEXTURE0 + S.unit);"
		+ "st.tex = gl.getParameter(gl.TEXTURE_BINDING_2D); st.smp = gl.getParameter(gl.SAMPLER_BINDING);"
		+ "if (S.colour(S.cfb, undefined, S.depth)) { gl.drawBuffers([gl.NONE]); gl.readBuffer(gl.NONE); S.plain(w, h);"
		+ "  gl.enable(gl.SCISSOR_TEST); gl.scissor(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0));"
		+ "  gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.ALWAYS); gl.depthMask(true); gl.colorMask(false, false, false, false);"
		+ "  gl.bindTexture(gl.TEXTURE_2D, dt); gl.bindSampler(S.unit, S.smp); gl.useProgram(S.copy.p); gl.uniform1i(S.copy.d, S.unit);"
		+ "  gl.drawArrays(gl.TRIANGLES, 0, 3); S.copied = true; }"
		+ "gl.bindTexture(gl.TEXTURE_2D, st.tex); gl.bindSampler(S.unit, st.smp); gl.activeTexture(st.au); S.restore(st);")
	private static native void jsCopyDepth(WebGL2RenderingContext gl, JSObject dt, int w, int h, int x0, int y0, int x1, int y1);

	@JSBody(params = {"gl", "ct", "w", "h", "q"}, script = ""
		+ "var S = gl.__smpTv; if (!ct || !S.punch || !S.copied || S.dw !== w || S.dh !== h) { return; } S.copied = false; var st = S.save();"
		+ "st.au = gl.getParameter(gl.ACTIVE_TEXTURE); gl.activeTexture(gl.TEXTURE0 + S.unit); st.tex = gl.getParameter(gl.TEXTURE_BINDING_2D); st.smp = gl.getParameter(gl.SAMPLER_BINDING);"
		+ "if (S.colour(S.fb, ct, null)) { S.plain(w, h); gl.colorMask(true, true, true, true);"
		+ "  gl.bindTexture(gl.TEXTURE_2D, S.depth); gl.bindSampler(S.unit, S.smp);"
		+ "  gl.useProgram(S.punch.p); gl.uniform4fv(S.punch.q, q); gl.uniform1i(S.punch.d, S.unit); gl.drawArrays(gl.TRIANGLES, 0, 6); }"
		+ "gl.bindTexture(gl.TEXTURE_2D, st.tex); gl.bindSampler(S.unit, st.smp); gl.activeTexture(st.au); S.restore(st);")
	private static native void jsPunch(WebGL2RenderingContext gl, JSObject ct, int w, int h, JSObject q);

	/** Alpha 1 through the current stencil step (depth ALWAYS, no blend: the "view" step), on the first draw buffer only. */
	@JSBody(params = "gl", script = ""
		+ "var S = gl.__smpTv; if (!S.lens) { return; } var fb = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING); if (!fb) { return; }"
		+ "var n = gl.getParameter(gl.MAX_DRAW_BUFFERS), bufs = [], one = [gl.getParameter(gl.DRAW_BUFFER0)];"
		+ "for (var i = 0; i < n; i++) { bufs.push(gl.getParameter(gl.DRAW_BUFFER0 + i)); }"
		+ "while (bufs.length > 1 && bufs[bufs.length - 1] === gl.NONE) { bufs.pop(); }"
		+ "var prog = gl.getParameter(gl.CURRENT_PROGRAM), vao = gl.getParameter(gl.VERTEX_ARRAY_BINDING), cm = gl.getParameter(gl.COLOR_WRITEMASK);"
		+ "gl.drawBuffers(one); gl.colorMask(false, false, false, true); gl.useProgram(S.lens.p); gl.bindVertexArray(S.vao); gl.drawArrays(gl.TRIANGLES, 0, 3);"
		+ "gl.drawBuffers(bufs); gl.colorMask(cm[0], cm[1], cm[2], cm[3]); gl.useProgram(prog); gl.bindVertexArray(vao);")
	private static native void jsLens(WebGL2RenderingContext gl);
}
