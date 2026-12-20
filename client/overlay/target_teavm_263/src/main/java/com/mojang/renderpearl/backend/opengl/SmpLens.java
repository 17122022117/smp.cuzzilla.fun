// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import com.mojang.blaze3d.webgl.WebGL2RenderingContext;
import org.teavm.jso.JSBody;

/**
 * What a scope's glass shows while the gun isn't (fully) aimed: where the gun points, i.e. the world around the
 * crosshair, a little magnified, centred in the eyepiece. Ours, not TaCZ's (its glass is dark until you aim).
 *
 * The hand pass starts with the finished world in its colour target. Before anything of the gun is drawn, the piece the
 * glass needs is copied (it is as small as the eyepiece), and the stencil step "view" paints it into the eyepiece. Under
 * a shader pack the world is several targets (colour, normals, material ...): all of them are copied and painted, so the
 * pack's later passes light the picture like the place it shows.
 *
 * SmpOptic says where the eyepiece is (aim()); raw GL, because the copy happens in the middle of a pass. Everything it
 * binds is put back, so the state caches above stay right.
 */
public final class SmpLens {
	private static boolean on, copied;
	private static float x, y, radius, fromX, fromY, zoom;

	private SmpLens() {
	}

	/**
	 * This frame's eyepiece, all in half screens from the centre (x by the screen's height too): its centre and radius,
	 * the point of the world shown in its middle, and how much that is magnified.
	 */
	public static void aim(final float lensX, final float lensY, final float lensRadius, final float worldX, final float worldY, final float magnify) {
		on = lensRadius > 0 && (Math.abs(lensX - worldX) > 0.0005f || Math.abs(lensY - worldY) > 0.0005f || magnify > 1.001f);
		x = lensX;
		y = lensY;
		radius = lensRadius;
		fromX = worldX;
		fromY = worldY;
		zoom = magnify;
	}

	public static void off() {
		on = false;
	}

	/** The hand pass' first draw is bound, nothing drawn yet. */
	static void copy() {
		copied = on && jsCopy(GlApi.smpGl(), radius / zoom, fromX, fromY);
	}

	/** Paint the eyepiece (the stencil test says where). */
	static void paint() {
		if (copied) {
			jsPaint(GlApi.smpGl(), x, y, fromX, fromY, zoom);
		}
	}

	@JSBody(params = {"gl", "r", "fx", "fy"}, script = ""
		+ "var S = gl.__smpLens; if (!S) { S = gl.__smpLens = {fb: gl.createFramebuffer(), vao: gl.createVertexArray(), tex: [], w: 0, h: 0, n: 0, kinds: new WeakMap(), prog: {}}; }"
		+ "var D = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING), R = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING); if (!D) { return false; }"
		// which of the target's colour attachments can be painted (integer ones can't share our shader)
		+ "var K = S.kinds.get(D), key = ''; for (var i = 0; i < 8; i++) { key += gl.getParameter(gl.DRAW_BUFFER0 + i) + ','; }"
		+ "if (!K || K.key !== key) { K = {key: key, all: [], use: [], n: 0};"
		+ "  for (var i = 0; i < 8; i++) { var b = gl.getParameter(gl.DRAW_BUFFER0 + i); if (b === gl.NONE) { K.use.push(gl.NONE); K.all.push(gl.NONE); continue; }"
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

	@JSBody(params = {"gl", "lx", "ly", "fx", "fy", "zoom"}, script = ""
		+ "var S = gl.__smpLens, K = S.K, n = K.use.length, mask = K.use.map(function (b) { return b === gl.NONE ? 0 : 1; }).join(''), P = S.prog[mask];"
		+ "if (!P) { var sh = function (t, src) { var s = gl.createShader(t); gl.shaderSource(s, src); gl.compileShader(s); return s; };"
		+ "  var f = '#version 300 es\\nprecision highp float;\\nuniform vec4 move;\\nuniform vec4 box;\\nuniform float zoom;\\n';"
		+ "  for (var i = 0; i < n; i++) { if (mask[i] === '1') { f += 'uniform sampler2D t' + i + ';\\nlayout(location=' + i + ') out vec4 o' + i + ';\\n'; } }"
		// move: the eyepiece's centre, then the point it shows; box: size of the copied piece, then of its texture
		+ "  f += 'void main() { vec2 p = clamp(move.zw + (gl_FragCoord.xy - move.xy) / zoom, vec2(0.5), box.xy - 0.5) / box.zw;\\n';"
		+ "  for (var i = 0; i < n; i++) { if (mask[i] === '1') { f += 'o' + i + ' = texture(t' + i + ', p);\\n'; } } f += '}';"
		+ "  var p = gl.createProgram(); gl.attachShader(p, sh(gl.VERTEX_SHADER, '#version 300 es\\nvoid main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }'));"
		+ "  gl.attachShader(p, sh(gl.FRAGMENT_SHADER, f)); gl.linkProgram(p); P = S.prog[mask] = {p: p};"
		+ "  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) { console.error('[smp] gun lens: ' + gl.getProgramInfoLog(p)); P.p = null; }"
		+ "  else { P.move = gl.getUniformLocation(p, 'move'); P.box = gl.getUniformLocation(p, 'box'); P.zoom = gl.getUniformLocation(p, 'zoom'); P.t = []; for (var i = 0; i < n; i++) { P.t.push(gl.getUniformLocation(p, 't' + i)); } } }"
		+ "if (!P.p) { return; }"
		+ "var prog = gl.getParameter(gl.CURRENT_PROGRAM), vao = gl.getParameter(gl.VERTEX_ARRAY_BINDING), unit = gl.getParameter(gl.ACTIVE_TEXTURE), keep = [];"
		+ "gl.useProgram(P.p); gl.bindVertexArray(S.vao);"
		+ "for (var i = 0; i < n; i++) { if (mask[i] !== '1') { continue; } gl.activeTexture(gl.TEXTURE0 + i); keep.push([i, gl.getParameter(gl.TEXTURE_BINDING_2D), gl.getParameter(gl.SAMPLER_BINDING)]);"
		+ "  gl.bindTexture(gl.TEXTURE_2D, S.tex[i]); gl.bindSampler(i, i === 0 ? S.smooth : S.exact); gl.uniform1i(P.t[i], i); }"
		+ "var V = S.V, H = V[3] / 2, B = S.box;"
		+ "gl.uniform4f(P.move, V[0] + V[2] / 2 + lx * H, V[1] + H + ly * H, V[0] + V[2] / 2 + fx * H - B[0], V[1] + H + fy * H - B[1]);"
		+ "gl.uniform4f(P.box, B[2], B[3], S.w, S.h); gl.uniform1f(P.zoom, zoom);"
		+ "var part = mask.indexOf('0') >= 0; if (part) { gl.drawBuffers(K.use); }"
		+ "gl.drawArrays(gl.TRIANGLES, 0, 3); if (part) { gl.drawBuffers(K.all); }"
		+ "keep.forEach(function (k) { gl.activeTexture(gl.TEXTURE0 + k[0]); gl.bindTexture(gl.TEXTURE_2D, k[1]); gl.bindSampler(k[0], k[2]); });"
		+ "gl.activeTexture(unit); gl.bindVertexArray(vao); gl.useProgram(prog);")
	private static native void jsPaint(WebGL2RenderingContext gl, float lx, float ly, float fx, float fy, float zoom);
}
