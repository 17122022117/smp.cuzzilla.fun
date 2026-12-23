// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import com.mojang.blaze3d.webgl.WebGL2RenderingContext;
import org.teavm.jso.JSBody;

/**
 * What a scope's glass shows, and TaCZ's lens on it (ScopeLensRenderer, ScopeLensContour, shaders/core/scope_lens*).
 *
 * Ours, not TaCZ's: while the gun isn't (fully) aimed the glass shows where the gun points, i.e. the world around the
 * crosshair, a little magnified, centred in the eyepiece (TaCZ's glass is dark until you aim). TaCZ's: the lens effect,
 * per optic from its display's scope_lens (SmpGunParts.lens): near the outline of the eyepiece the picture bends inward
 * (distortion) and splits into colour fringes (aberration), the outline darkens (vignette), and the whole glass takes
 * the optic's tint. The outline is the eyepiece as it shows on screen, found as TaCZ does: its stencil into a mask, then
 * a jump flood gives every cell (at most 512 a side) the nearest point outside. TaCZ draws it over the open part; ours
 * over the whole eyepiece, since all of our glass shows the world. The reticle comes after, unbent, as in TaCZ.
 *
 * The hand pass starts with the finished world in its colour target. Before anything of the gun is drawn, the piece the
 * glass needs is copied (it is as small as the eyepiece), and the stencil step "view" paints it into the eyepiece. Under
 * a shader pack the world is several targets (colour, normals, material ...): all of them are copied and bent alike, so
 * the pack's later passes light the picture like the place it shows; tint and vignette go on the colour only.
 *
 * Thermal sights (SmpThermal): with the heat mask drawn this frame, the glass shows the sensor picture as TaCZ's shader
 * does: no colour fringes (a digital display), the palette instead of the tint, the mask read at the same bent point as
 * the world, then the vignette. Without a mask yet it is the ordinary lens, as in TaCZ (ThermalReady 0).
 *
 * SmpOptic says where the eyepiece is (aim()); raw GL, because all this happens in the middle of a pass. Everything it
 * binds is put back, so the state caches above stay right.
 */
public final class SmpLens {
	private static boolean on, copied;
	private static float x, y, halfW, halfH, fromX, fromY, zoom;
	private static float[] lens;
	private static int vision, heat;               // SmpThermal: the optic's vision mode, this frame's heat mask (GL texture, 0 = none)
	/** Size of the outline map against TaCZ's 512 cells: TaCZ's on a usual GPU, half (256, a quarter of the work) on one the
	 *  page calls weak (its own test: Chromebooks, 4 GB or less, a weak GPU's name). The flood is most of the lens' cost: on
	 *  a software renderer, sighted in through the 8x, ~70 ms at 512 (qol/test_lens_bench.py). */
	private static float quality = -1;

	private SmpLens() {
	}

	/**
	 * This frame's eyepiece, all in half screens from the centre (x by the screen's height too): its centre and half
	 * size, the point of the world shown in its middle, how much that is magnified, and the optic's scope_lens.
	 */
	public static void aim(final float lensX, final float lensY, final float halfWidth, final float halfHeight, final float worldX,
			final float worldY, final float magnify, final float[] scopeLens) {
		on = halfWidth > 0 && halfHeight > 0 && scopeLens != null;
		x = lensX;
		y = lensY;
		halfW = halfWidth;
		halfH = halfHeight;
		fromX = worldX;
		fromY = worldY;
		zoom = magnify;
		lens = scopeLens;
	}

	public static void off() {
		on = false;
		vision = 0;
	}

	/** SmpGunParts, before the optic is submitted: its scope_lens vision mode (TaCZ ScopeVisionMode) and SmpThermal's mask. */
	public static void vision(final int mode, final int heatMask) {
		vision = mode;
		heat = heatMask;
	}

	/** A sensor (night vision, or thermal with its mask) is fitted: its picture replaces the glass. */
	public static boolean sensor() {
		return vision != 0 && (vision < 3 || heat != 0);
	}

	/** Fully sighted in through plain glass: the eyepiece shows exactly what is behind it, nothing moved or magnified
	 *  (SmpOptic.lookThrough), so a TV's hole seen through it lines up with its player (SmpStencil "view"). */
	static boolean straightThrough() {
		return on && !sensor() && zoom <= 1.02f && Math.abs(fromX - x) + Math.abs(fromY - y) < 0.004f;   // within a pixel or two
	}

	/** The hand pass' first draw is bound, nothing drawn yet. */
	static void copy() {
		copied = on && jsCopy(GlApi.smpGl(), (float) Math.hypot(halfW, halfH) / zoom, fromX, fromY);
	}

	/** The eyepiece with stencil ref (closed) or ~ref (opened by the aim circle): paint it. */
	static void paint(final int ref) {
		if (copied) {
			if (quality < 0) {
				quality = weakGpu() ? 0.5f : 1;
			}
			float[] l = lens;
			boolean thermal = l[8] >= 3 && heat != 0;          // TaCZ ThermalReady
			jsView(GlApi.smpGl(), ref, x, y, halfW, halfH, fromX, fromY, zoom, l[0], l[1], l[2], l[3], l[4], l[5], l[6], l[7], l[8], l[9], l[10],
				quality, thermal ? GlApi.smpTexture(heat) : null);
		}
	}

	@JSBody(script = "try { return !!(typeof window.__minecraftWebWeakGpu === 'function' && window.__minecraftWebWeakGpu()); } catch (e) { return false; }")
	private static native boolean weakGpu();

	@JSBody(params = {"gl", "r", "fx", "fy"}, script = ""
		+ "var S = gl.__smpLens; if (!S) { S = gl.__smpLens = {fb: gl.createFramebuffer(), vao: gl.createVertexArray(), tex: [], w: 0, h: 0, n: 0, kinds: new WeakMap(), prog: {}}; }"
		+ "var D = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING), R = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING); if (!D) { return false; }"
		// which of the target's colour attachments can be painted (integer ones can't share our shader)
		// as many draw buffers as this GPU has (WebGL 2 promises 4; phones and software renderers often have no more)
		+ "if (!S.md) { S.md = Math.max(1, Math.min(8, gl.getParameter(gl.MAX_DRAW_BUFFERS) || 4)); }"
		// the cache is checked against the draw buffers AND what is attached to them (the game re-attaches textures to the same framebuffer)
		+ "var K = S.kinds.get(D), bs = [], obs = [];"
		+ "for (var i = 0; i < S.md; i++) { var b = gl.getParameter(gl.DRAW_BUFFER0 + i) || gl.NONE, o = null;"
		+ "  if (b !== gl.NONE && gl.getFramebufferAttachmentParameter(gl.DRAW_FRAMEBUFFER, b, gl.FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) !== gl.NONE) {"
		+ "    o = gl.getFramebufferAttachmentParameter(gl.DRAW_FRAMEBUFFER, b, gl.FRAMEBUFFER_ATTACHMENT_OBJECT_NAME); }"
		+ "  bs.push(b); obs.push(o); }"
		+ "var same = !!K && bs.every(function (b, i) { return b === K.bs[i] && obs[i] === K.obs[i]; });"
		+ "if (!same) { K = {bs: bs, obs: obs, all: [], use: [], n: 0};"
		// a buffer with nothing attached stays in the target's list (restored as it was) but is never read or painted
		+ "  for (var i = 0; i < S.md; i++) { var b = bs[i]; if (b === gl.NONE) { K.use.push(gl.NONE); K.all.push(gl.NONE); continue; }"
		+ "    if (!obs[i]) { K.all.push(b); K.use.push(gl.NONE); continue; }"
		+ "    var t = gl.getFramebufferAttachmentParameter(gl.DRAW_FRAMEBUFFER, b, gl.FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE);"
		+ "    K.all.push(b); K.use.push(t === gl.INT || t === gl.UNSIGNED_INT ? gl.NONE : b); }"
		+ "  while (K.all.length && K.all[K.all.length - 1] === gl.NONE) { K.all.pop(); K.use.pop(); } S.kinds.set(D, K); }"
		+ "if (!K.use.length || K.use[0] === gl.NONE) { return false; }"
		+ "S.K = K; var V = gl.getParameter(gl.VIEWPORT); S.V = V; var H = V[3] / 2;"
		+ "var cx = V[0] + V[2] / 2 + fx * H, cy = V[1] + H + fy * H, e = r * H + 3;"
		+ "var x0 = Math.max(V[0], Math.floor(cx - e)), y0 = Math.max(V[1], Math.floor(cy - e)), x1 = Math.min(V[0] + V[2], Math.ceil(cx + e)), y1 = Math.min(V[1] + V[3], Math.ceil(cy + e));"
		+ "var w = x1 - x0, h = y1 - y0; if (w < 2 || h < 2) { return false; }"
		+ "var half = !!gl.getExtension('EXT_color_buffer_float') || !!gl.getExtension('EXT_color_buffer_half_float');"
		+ "if (S.w < w || S.h < h || S.n < K.use.length) { S.w = Math.max(S.w, Math.ceil(w / 64) * 64); S.h = Math.max(S.h, Math.ceil(h / 64) * 64); S.n = Math.max(S.n, K.use.length);"
		+ "  var old = gl.getParameter(gl.TEXTURE_BINDING_2D); S.tex.forEach(function (t) { gl.deleteTexture(t); }); S.tex = [];"
		+ "  for (var i = 0; i < S.n; i++) { var t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.texStorage2D(gl.TEXTURE_2D, 1, half && S.n > 1 ? gl.RGBA16F : gl.RGBA8, S.w, S.h); S.tex.push(t); }"
		+ "  if (!S.smooth) { S.smooth = gl.createSampler(); S.exact = gl.createSampler(); [[S.smooth, gl.LINEAR], [S.exact, gl.NEAREST]].forEach(function (p) {"
		+ "    gl.samplerParameteri(p[0], gl.TEXTURE_MIN_FILTER, p[1]); gl.samplerParameteri(p[0], gl.TEXTURE_MAG_FILTER, p[1]);"
		+ "    gl.samplerParameteri(p[0], gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.samplerParameteri(p[0], gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE); }); }"
		+ "  gl.bindTexture(gl.TEXTURE_2D, old); }"
		+ "var sc = gl.isEnabled(gl.SCISSOR_TEST); if (sc) { gl.disable(gl.SCISSOR_TEST); }"
		+ "gl.bindFramebuffer(gl.READ_FRAMEBUFFER, D); var rb = gl.getParameter(gl.READ_BUFFER); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, S.fb);"
		+ "for (var i = 0; i < K.use.length; i++) { if (K.use[i] === gl.NONE) { continue; } gl.readBuffer(K.use[i]);"
		+ "  gl.framebufferTexture2D(gl.DRAW_FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, S.tex[i], 0);"
		+ "  gl.blitFramebuffer(x0, y0, x1, y1, 0, 0, w, h, gl.COLOR_BUFFER_BIT, gl.NEAREST); }"
		+ "gl.readBuffer(rb); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, D); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, R);"
		+ "if (sc) { gl.enable(gl.SCISSOR_TEST); } S.box = [x0, y0, w, h]; return true;")
	private static native boolean jsCopy(WebGL2RenderingContext gl, float r, float fx, float fy);

	@JSBody(params = {"gl", "ref", "lx", "ly", "hw", "hh", "fx", "fy", "zoom", "dist", "aber", "edgeW", "vigS", "vigW", "tr", "tg", "tb", "mode", "gain", "noise", "quality", "heat"}, script = ""
		// a test may time it (gl.__smpLensBench, set on the context by the page's test harness; never in play)
		+ "var bench = gl.__smpLensBench, t0 = 0; if (bench) { gl.finish(); t0 = performance.now(); }\n"
		+ "if (gl.__smpLensQuality !== undefined) { quality = gl.__smpLensQuality; }\n"
		+ "var S = gl.__smpLens, K = S.K, n = K.use.length, mask = K.use.map(function (b) { return b === gl.NONE ? 0 : 1; }).join('');\n"
		+ "var V = S.V, H = V[3] / 2, B = S.box, W0 = V[0] + V[2], H0 = V[1] + V[3];\n"
		+ "var cx = V[0] + V[2] / 2 + lx * H, cy = V[1] + H + ly * H, hwp = hw * H, hhp = hh * H;\n"
		+ "var VS = '#version 300 es\\nvoid main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }';\n"
		+ "var link = function (f, names) {\n"
		+ "  var p = gl.createProgram(), parts = [[gl.VERTEX_SHADER, VS], [gl.FRAGMENT_SHADER, '#version 300 es\\nprecision highp float;\\nprecision highp int;\\n' + f]];\n"
		+ "  parts.forEach(function (x) { var s = gl.createShader(x[0]); gl.shaderSource(s, x[1]); gl.compileShader(s); gl.attachShader(p, s); });\n"
		+ "  gl.linkProgram(p);\n"
		+ "  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) { console.error('[smp] gun lens: ' + gl.getProgramInfoLog(p)); return {p: null}; }\n"
		+ "  var o = {p: p}; names.forEach(function (u) { o[u] = gl.getUniformLocation(p, u); }); return o;\n"
		+ "};\n"
		+ "var prog = gl.getParameter(gl.CURRENT_PROGRAM), vao = gl.getParameter(gl.VERTEX_ARRAY_BINDING), unit = gl.getParameter(gl.ACTIVE_TEXTURE);\n"
		+ "var D = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING), R = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING);\n"
		+ "var sc = gl.isEnabled(gl.SCISSOR_TEST), sbox = gl.getParameter(gl.SCISSOR_BOX), cull = gl.isEnabled(gl.CULL_FACE);\n"
		+ "var cc = gl.getParameter(gl.COLOR_CLEAR_VALUE), keep = [], seen = {};\n"
		+ "var bind = function (i, tex, smp) {\n"
		+ "  gl.activeTexture(gl.TEXTURE0 + i);\n"
		+ "  if (!seen[i]) { seen[i] = 1; keep.push([i, gl.getParameter(gl.TEXTURE_BINDING_2D), gl.getParameter(gl.SAMPLER_BINDING)]); }\n"
		+ "  gl.bindTexture(gl.TEXTURE_2D, tex); gl.bindSampler(i, smp);\n"
		+ "};\n"
		+ "var tex = function (fmt, w, h) { var t = gl.createTexture(); gl.activeTexture(gl.TEXTURE0); var old = gl.getParameter(gl.TEXTURE_BINDING_2D); gl.bindTexture(gl.TEXTURE_2D, t); gl.texStorage2D(gl.TEXTURE_2D, 1, fmt, w, h); gl.bindTexture(gl.TEXTURE_2D, old); return t; };\n"
		+ "gl.bindVertexArray(S.vao); if (cull) { gl.disable(gl.CULL_FACE); }\n"
		// ---- ScopeLensContour: how far each pixel of the eyepiece is from its outline (a jump flood, at most 512 cells a side)
		+ "var ready = 0, C = [0, 0, 1, 1, 1, 1], ctex = S.tex[0];\n"
		+ "if ((edgeW > 0 && (dist > 0 || aber > 0)) || (vigS > 0 && vigW > 0)) {\n"
		+ "  var X0 = Math.max(V[0], Math.min(W0, Math.floor(cx - hwp) - 2)), Y0 = Math.max(V[1], Math.min(H0, Math.floor(cy - hhp) - 2));\n"
		+ "  var X1 = Math.max(V[0], Math.min(W0, Math.ceil(cx + hwp) + 2)), Y1 = Math.max(V[1], Math.min(H0, Math.ceil(cy + hhp) + 2));\n"
		+ "  var w = X1 - X0, h = Y1 - Y0, ot = gl.getFramebufferAttachmentParameter(gl.DRAW_FRAMEBUFFER, gl.STENCIL_ATTACHMENT, gl.FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);\n"
		+ "  if (!S.c) {\n"
		+ "    S.c = {fb: gl.createFramebuffer(), jf: [], near: gl.createSampler(),\n"
		+ "      mask: link('out vec4 o;\\nvoid main() { o = vec4(1.0); }', []),\n"
		+ "      seed: link('uniform sampler2D Sampler0;\\nuniform vec2 SourceSize;\\nuniform vec2 MapSize;\\nuniform vec4 MaskRect;\\nout vec4 o;\\n'\n"
		+ "        + 'void main() {\\n  vec2 pixel = floor(gl_FragCoord.xy);\\n  vec2 source = MaskRect.xy + (pixel + 0.5) / MapSize * MaskRect.zw;\\n'\n"
		+ "        + '  float m = texelFetch(Sampler0, ivec2(clamp(source, vec2(0.0), SourceSize - 1.0)), 0).r;\\n'\n"
		+ "        + '  vec2 coordinate = pixel + 1.0;\\n  vec2 high = floor(coordinate / 256.0);\\n  vec2 low = mod(coordinate, 256.0);\\n'\n"
		+ "        + '  o = m < 0.5 ? vec4(high.x, low.x, high.y, low.y) / 255.0 : vec4(0.0);\\n}', ['Sampler0', 'SourceSize', 'MapSize', 'MaskRect']),\n"
		+ "      flood: link('uniform sampler2D Sampler0;\\nuniform vec2 MapSize;\\nuniform vec2 PixelScale;\\nuniform int JumpStep;\\nout vec4 o;\\n'\n"
		+ "        + 'void main() {\\n  ivec2 pixel = ivec2(gl_FragCoord.xy);\\n  vec4 best = vec4(0.0);\\n  float bestDistance = 1e30;\\n'\n"
		+ "        + '  for (int y = -1; y <= 1; y++) {\\n    for (int x = -1; x <= 1; x++) {\\n      ivec2 nb = pixel + ivec2(x, y) * JumpStep;\\n'\n"
		+ "        + '      if (any(lessThan(nb, ivec2(0))) || any(greaterThanEqual(nb, ivec2(MapSize)))) continue;\\n'\n"
		+ "        + '      vec4 encoded = texelFetch(Sampler0, nb, 0);\\n      vec4 bytes = floor(encoded * 255.0 + 0.5);\\n'\n"
		+ "        + '      vec2 seed = vec2(bytes.r * 256.0 + bytes.g, bytes.b * 256.0 + bytes.a) - 1.0;\\n      if (seed.x < 0.0) continue;\\n'\n"
		+ "        + '      vec2 delta = (seed - vec2(pixel)) * PixelScale;\\n      float d = dot(delta, delta);\\n'\n"
		+ "        + '      if (d < bestDistance) { bestDistance = d; best = encoded; }\\n    }\\n  }\\n  o = best;\\n}', ['Sampler0', 'MapSize', 'PixelScale', 'JumpStep'])};\n"
		+ "    [gl.TEXTURE_MIN_FILTER, gl.TEXTURE_MAG_FILTER].forEach(function (k) { gl.samplerParameteri(S.c.near, k, gl.NEAREST); });\n"
		+ "    for (var i = 0; i < 2; i++) { var t = tex(gl.RGBA8, 512, 512), f = gl.createFramebuffer(); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, f);\n"
		+ "      gl.framebufferTexture2D(gl.DRAW_FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); S.c.jf.push({t: t, f: f}); }\n"
		+ "    gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, D);\n"
		+ "  }\n"
		+ "  var c = S.c;\n"
		+ "  if (w > 0 && h > 0 && (ot === gl.TEXTURE || ot === gl.RENDERBUFFER) && c.mask.p && c.seed.p && c.flood.p) {\n"
		+ "    var obj = gl.getFramebufferAttachmentParameter(gl.DRAW_FRAMEBUFFER, gl.STENCIL_ATTACHMENT, gl.FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);\n"
		+ "    gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, c.fb);\n"
		+ "    if (c.obj !== obj || c.w !== W0 || c.h !== H0) {\n"
		+ "      if (c.mt) { gl.deleteTexture(c.mt); }\n"
		+ "      c.mt = tex(gl.R8, W0, H0); c.w = W0; c.h = H0; c.obj = obj;\n"
		+ "      gl.framebufferTexture2D(gl.DRAW_FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, c.mt, 0);\n"
		+ "      if (ot === gl.TEXTURE) { gl.framebufferTexture2D(gl.DRAW_FRAMEBUFFER, gl.DEPTH_STENCIL_ATTACHMENT, gl.TEXTURE_2D, obj, 0); }\n"
		+ "      else { gl.framebufferRenderbuffer(gl.DRAW_FRAMEBUFFER, gl.DEPTH_STENCIL_ATTACHMENT, gl.RENDERBUFFER, obj); }\n"
		+ "      c.ok = gl.checkFramebufferStatus(gl.DRAW_FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE;\n"
		+ "      if (!c.ok && !c.warned) { c.warned = 1; console.warn('[smp] gun lens: no outline (stencil copy incomplete), round edges'); }\n"
		+ "    }\n"
		+ "    if (c.ok) {\n"
		+ "      var scale = Math.min(1, 512 / Math.max(w, h) * quality), mw = Math.min(512, Math.max(1, Math.ceil(w * scale))), mh = Math.min(512, Math.max(1, Math.ceil(h * scale)));\n"
		+ "      gl.enable(gl.SCISSOR_TEST); gl.scissor(X0, Y0, w, h); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT);\n"
		+ "      gl.useProgram(c.mask.p);\n"
		+ "      gl.stencilFunc(gl.EQUAL, ref, 255); gl.drawArrays(gl.TRIANGLES, 0, 3);\n"
		+ "      gl.stencilFunc(gl.EQUAL, ~ref & 255, 255); gl.drawArrays(gl.TRIANGLES, 0, 3);\n"
		+ "      gl.disable(gl.SCISSOR_TEST);\n"
		+ "      gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, c.jf[0].f); gl.viewport(0, 0, mw, mh);\n"
		+ "      gl.useProgram(c.seed.p); bind(0, c.mt, c.near); gl.uniform1i(c.seed.Sampler0, 0);\n"
		+ "      gl.uniform2f(c.seed.SourceSize, W0, H0); gl.uniform2f(c.seed.MapSize, mw, mh); gl.uniform4f(c.seed.MaskRect, X0, Y0, w, h);\n"
		+ "      gl.drawArrays(gl.TRIANGLES, 0, 3);\n"
		+ "      gl.useProgram(c.flood.p); gl.uniform1i(c.flood.Sampler0, 0); gl.uniform2f(c.flood.MapSize, mw, mh); gl.uniform2f(c.flood.PixelScale, w / mw, h / mh);\n"
		+ "      var src = 0, top = 1, m = Math.max(mw, mh) - 1; if (m < 1) { top = 0; } else { while (top * 2 <= m) { top *= 2; } }\n"
		+ "      var flood = function (step) { gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, c.jf[1 - src].f); bind(0, c.jf[src].t, c.near);\n"
		+ "        gl.uniform1i(c.flood.JumpStep, step); gl.drawArrays(gl.TRIANGLES, 0, 3); src = 1 - src; };\n"
		+ "      for (var step = top; step > 0; step >>= 1) { flood(step); }\n"
		+ "      flood(1);\n"
		+ "      ready = 1; C = [X0, Y0, w, h, mw, mh]; ctex = c.jf[src].t;\n"
		+ "      gl.viewport(V[0], V[1], V[2], V[3]);\n"
		+ "    }\n"
		+ "    gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, D);\n"
		+ "  }\n"
		+ "}\n"
		// ---- ScopeLensRenderer.drawLens: the world in the eyepiece, its edge bent and fringed, darkened, tinted
		+ "var P = S.prog[mask];\n"
		+ "if (!P) {\n"
		+ "  var f = 'uniform vec4 move;\\nuniform vec4 box;\\nuniform float zoom;\\nuniform vec2 lensR;\\nuniform vec4 crect;\\nuniform vec2 csize;\\nuniform int cready;\\n'\n"
		+ "    + 'uniform vec4 fx;\\nuniform float vigW;\\nuniform vec3 tint;\\nuniform vec4 vis;\\nuniform int thermal;\\nuniform sampler2D cmap;\\n'\n"
		+ "    + 'uniform sampler2D heat;\\nuniform vec4 heatMap;\\n';\n"
		+ "  for (var i = 0; i < n; i++) { if (mask[i] === '1') { f += 'uniform sampler2D t' + i + ';\\nlayout(location=' + i + ') out vec4 o' + i + ';\\n'; } }\n"
		// move: the eyepiece's centre, then the point it shows; box: size of the copied piece, then of its texture
		+ "  f += 'vec2 at(vec2 q) { return clamp(move.zw + (q - move.xy) / zoom, vec2(0.5), box.xy - 0.5) / box.zw; }\\n'\n"
		// the heat mask covers the viewport: where a point of the copied piece lies in it (TaCZ Sampler1 at sampleUv)
		+ "    + 'vec2 heatAt(vec2 q) { return clamp((at(q) * box.zw + heatMap.xy) / heatMap.zw, vec2(0.0), vec2(1.0)); }\\n'\n"
		+ "    + 'vec3 ironbow(float h) { vec3 cold = vec3(0.015, 0.01, 0.06), purple = vec3(0.30, 0.025, 0.48), red = vec3(0.90, 0.10, 0.035), yellow = vec3(1.0, 0.82, 0.12);\\n'\n"
		+ "    + '  if (h < 0.35) { return mix(cold, purple, h / 0.35); } if (h < 0.65) { return mix(purple, red, (h - 0.35) / 0.30); }\\n'\n"
		+ "    + '  if (h < 0.85) { return mix(red, yellow, (h - 0.65) / 0.20); } return mix(yellow, vec3(1.0), (h - 0.85) / 0.15); }\\n'\n"
		+ "    + 'float luminance(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }\\n'\n"
		+ "    + 'float grain() { vec2 pixel = floor(gl_FragCoord.xy); float frame = floor(vis.w * 30.0);\\n'\n"
		+ "    + '  return fract(sin(dot(pixel, vec2(12.9898, 78.233)) + frame * 37.719) * 43758.5453) - 0.5; }\\n'\n"
		+ "    + 'float distanceToEdge() {\\n'\n"
		+ "    + '  if (cready == 0) { return 1.0 - clamp(length((gl_FragCoord.xy - move.xy) / max(lensR, vec2(0.00001))), 0.0, 1.0); }\\n'\n"
		+ "    + '  vec2 cellSize = crect.zw / csize;\\n'\n"
		+ "    + '  ivec2 cell = ivec2(clamp(floor((gl_FragCoord.xy - crect.xy) / cellSize), vec2(0.0), csize - 1.0));\\n'\n"
		+ "    + '  vec4 bytes = floor(texelFetch(cmap, cell, 0) * 255.0 + 0.5);\\n'\n"
		+ "    + '  vec2 seed = vec2(bytes.r * 256.0 + bytes.g, bytes.b * 256.0 + bytes.a) - 1.0;\\n'\n"
		+ "    + '  if (seed.x < 0.0) { return 1e6; }\\n'\n"
		+ "    + '  vec2 exterior = crect.xy + (seed + 0.5) * cellSize;\\n'\n"
		+ "    + '  float pixels = max(length(gl_FragCoord.xy - exterior) - 0.5 * min(cellSize.x, cellSize.y), 0.0);\\n'\n"
		+ "    + '  return pixels / max(min(lensR.x, lensR.y), 1.0);\\n}\\n'\n"
		+ "    + 'void main() {\\n  vec2 rel = gl_FragCoord.xy - move.xy;\\n  float ramp = 0.0, edge = 0.0;\\n'\n"
		+ "    + '  if (fx.z > 0.0 || (fx.w > 0.0 && vigW > 0.0)) {\\n    float d = distanceToEdge();\\n'\n"
		+ "    + '    if (fx.z > 0.0) { float width = 0.155 * fx.z; ramp = 1.0 - smoothstep(0.0, min(width * 3.0, 1.0), d); }\\n'\n"
		+ "    + '    if (fx.w > 0.0 && vigW > 0.0) { float falloff = d / (0.155 * vigW); edge = exp(-falloff * falloff) * fx.w; }\\n  }\\n'\n"
		+ "    + '  vec2 q = gl_FragCoord.xy - rel * fx.x * ramp;\\n  int mode = int(vis.x + 0.5);\\n'\n"
		+ "    + '  bool digital = mode == 1 || mode == 2 || (mode >= 3 && thermal != 0);\\n'\n"
		+ "    + '  vec2 split = digital ? vec2(0.0) : rel * fx.y * ramp;\\n  vec4 mid = texture(t0, at(q));\\n'\n"
		+ "    + '  vec3 scene = vec3(texture(t0, at(q - split)).r, mid.g, texture(t0, at(q + split)).b);\\n  vec3 color = scene * tint;\\n'\n"
		+ "    + '  if (mode == 1 || mode == 2) {\\n    float signal = 1.0 - exp(-pow(max(luminance(scene), 0.0), 0.65) * vis.y);\\n'\n"
		+ "    + '    signal = clamp(signal + grain() * vis.z, 0.0, 1.0);\\n'\n"
		+ "    + '    color = (mode == 1 ? vec3(0.18, 1.0, 0.28) : vec3(0.82, 0.94, 1.0)) * signal;\\n'\n"
		+ "    + '  } else if (mode >= 3 && thermal != 0) {\\n    float detail = clamp(luminance(scene), 0.0, 1.0);\\n'\n"
		+ "    + '    float target = texture(heat, heatAt(q)).r;\\n    float h = mix(0.06 + detail * 0.24, 0.78 + detail * 0.20, target);\\n'\n"
		+ "    + '    h = clamp(h + grain() * vis.z, 0.0, 1.0);\\n'\n"
		+ "    + '    color = mode == 3 ? vec3(h) : mode == 4 ? vec3(1.0 - h) : ironbow(h);\\n  }\\n'\n"
		+ "    + '  o0 = vec4(color * (1.0 - edge), mid.a);\\n';\n"
		+ "  for (var i = 1; i < n; i++) { if (mask[i] === '1') { f += '  o' + i + ' = texture(t' + i + ', at(q));\\n'; } }\n"
		+ "  f += '}';\n"
		+ "  var u = ['move', 'box', 'zoom', 'lensR', 'crect', 'csize', 'cready', 'fx', 'vigW', 'tint', 'vis', 'thermal', 'cmap', 'heat', 'heatMap'];\n"
		+ "  for (var i = 0; i < n; i++) { u.push('t' + i); }\n"
		+ "  P = S.prog[mask] = link(f, u);\n"
		+ "}\n"
		+ "if (P.p) {\n"
		+ "  gl.useProgram(P.p);\n"
		+ "  for (var i = 0; i < n; i++) { if (mask[i] === '1') { bind(i, S.tex[i], i === 0 ? S.smooth : S.exact); gl.uniform1i(P['t' + i], i); } }\n"
		+ "  bind(8, ctex, S.exact); gl.uniform1i(P.cmap, 8);\n"
		+ "  gl.uniform4f(P.move, cx, cy, V[0] + V[2] / 2 + fx * H - B[0], V[1] + H + fy * H - B[1]);\n"
		+ "  gl.uniform4f(P.box, B[2], B[3], S.w, S.h); gl.uniform1f(P.zoom, zoom); gl.uniform2f(P.lensR, hwp, hhp);\n"
		+ "  gl.uniform4f(P.crect, C[0], C[1], C[2], C[3]); gl.uniform2f(P.csize, C[4], C[5]); gl.uniform1i(P.cready, ready);\n"
		+ "  gl.uniform4f(P.fx, dist, aber, edgeW, vigS); gl.uniform1f(P.vigW, vigW); gl.uniform3f(P.tint, tr, tg, tb);\n"
		+ "  gl.uniform4f(P.vis, mode, gain, noise, (Date.now() % 60000) / 1000); gl.uniform1i(P.thermal, heat ? 1 : 0);\n"
		+ "  if (heat) { bind(7, heat, S.exact); gl.uniform1i(P.heat, 7); gl.uniform4f(P.heatMap, B[0] - V[0], B[1] - V[1], V[2], V[3]); }\n"
		+ "  var part = mask.indexOf('0') >= 0; if (part) { gl.drawBuffers(K.use); }\n"
		+ "  gl.stencilFunc(gl.EQUAL, ref, 255); gl.drawArrays(gl.TRIANGLES, 0, 3);\n"
		+ "  gl.stencilFunc(gl.EQUAL, ~ref & 255, 255); gl.drawArrays(gl.TRIANGLES, 0, 3);\n"
		+ "  if (part) { gl.drawBuffers(K.all); }\n"
		+ "}\n"
		+ "for (var i = keep.length - 1; i >= 0; i--) { var k = keep[i]; gl.activeTexture(gl.TEXTURE0 + k[0]); gl.bindTexture(gl.TEXTURE_2D, k[1]); gl.bindSampler(k[0], k[2]); }\n"
		+ "gl.activeTexture(unit); gl.bindVertexArray(vao); gl.useProgram(prog);\n"
		+ "gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, D); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, R);\n"
		+ "gl.clearColor(cc[0], cc[1], cc[2], cc[3]);\n"
		+ "gl.scissor(sbox[0], sbox[1], sbox[2], sbox[3]); if (sc) { gl.enable(gl.SCISSOR_TEST); } else { gl.disable(gl.SCISSOR_TEST); }\n"
		+ "if (cull) { gl.enable(gl.CULL_FACE); } gl.viewport(V[0], V[1], V[2], V[3]);\n"
		+ "if (bench) { gl.finish(); bench.push([performance.now() - t0, ready ? C[4] * C[5] : 0, Math.round(hwp * 2), Math.round(hhp * 2)]); }\n")
	private static native void jsView(WebGL2RenderingContext gl, int ref, float lx, float ly, float hw, float hh, float fx, float fy, float zoom,
		float dist, float aber, float edgeW, float vigS, float vigW, float tr, float tg, float tb, float mode, float gain, float noise,
		float quality, org.teavm.jso.JSObject heat);
}
