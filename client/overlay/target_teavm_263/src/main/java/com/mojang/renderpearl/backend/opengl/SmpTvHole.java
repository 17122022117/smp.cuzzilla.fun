// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import com.mojang.blaze3d.webgl.WebGL2RenderingContext;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSObject;

/**
 * TV spike: a shader pack's post passes write the whole frame again (the hole from the world pass is gone), so after
 * them the screen's quad is drawn once more, straight into the main target, depth tested against the world's depth
 * (with a little offset: a pack may jitter its projection) and writing colour and alpha 0. The hand comes after, so it
 * still covers. Raw GL with everything it touches put back (the state caches above stay right).
 */
public final class SmpTvHole {
	private SmpTvHole() {
	}

	/** clip: the four corners' clip coordinates (x, y, z, w each), as the world was drawn; reversed: reversed-Z depth. */
	public static void punch(final com.mojang.renderpearl.api.textures.GpuTexture color, final com.mojang.renderpearl.api.textures.GpuTexture depth,
			final float[] clip, final boolean reversed) {
		if (!(color instanceof GlTexture c) || !(depth instanceof GlTexture d)) {
			return;
		}
		jsPunch(GlApi.smpGl(), GlApi.smpTexture(c.glId()), GlApi.smpTexture(d.glId()), color.getWidth(0), color.getHeight(0),
			clip[0], clip[1], clip[2], clip[3], clip[4], clip[5], clip[6], clip[7],
			clip[8], clip[9], clip[10], clip[11], clip[12], clip[13], clip[14], clip[15], reversed);
	}

	@JSBody(params = {"gl", "ct", "dt", "w", "h", "a0", "a1", "a2", "a3", "b0", "b1", "b2", "b3", "c0", "c1", "c2", "c3", "d0", "d1", "d2", "d3", "rev"},
		script = ""
		+ "if (!ct || !dt) { return; } var S = gl.__smpTv; if (!S) { S = gl.__smpTv = {fb: gl.createFramebuffer(), vao: gl.createVertexArray()};"
		+ "  var sh = function (t, src) { var s = gl.createShader(t); gl.shaderSource(s, src); gl.compileShader(s); return s; };"
		+ "  var p = gl.createProgram(); gl.attachShader(p, sh(gl.VERTEX_SHADER, '#version 300 es\\nuniform vec4 q[4];\\n"
		+ "void main() { int i = gl_VertexID == 0 ? 0 : gl_VertexID == 1 ? 1 : gl_VertexID == 2 ? 2 : gl_VertexID == 3 ? 0 : gl_VertexID == 4 ? 2 : 3; gl_Position = q[i]; }'));"
		+ "  gl.attachShader(p, sh(gl.FRAGMENT_SHADER, '#version 300 es\\nprecision mediump float;\\nout vec4 o;\\nvoid main() { o = vec4(0.0); }'));"
		+ "  gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) { console.error('[smp] tv hole: ' + gl.getProgramInfoLog(p)); S.p = null; }"
		+ "  else { S.p = p; S.q = gl.getUniformLocation(p, 'q'); } S.ct = null; }"
		+ "if (!S.p) { return; }"
		+ "var fbD = gl.getParameter(gl.DRAW_FRAMEBUFFER_BINDING), fbR = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING);"
		+ "gl.bindFramebuffer(gl.FRAMEBUFFER, S.fb);"
		+ "if (S.ct !== ct || S.dt !== dt) { S.ct = ct; S.dt = dt;"
		+ "  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, ct, 0);"
		+ "  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_STENCIL_ATTACHMENT, gl.TEXTURE_2D, null, 0);"
		+ "  gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.TEXTURE_2D, dt, 0);"
		+ "  if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) { gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.TEXTURE_2D, null, 0);"
		+ "    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_STENCIL_ATTACHMENT, gl.TEXTURE_2D, dt, 0); }"
		+ "  S.ok = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE; if (!S.ok) { console.error('[smp] tv hole: incomplete framebuffer'); } }"
		+ "if (S.ok) {"
		+ "  var st = {prog: gl.getParameter(gl.CURRENT_PROGRAM), vao: gl.getParameter(gl.VERTEX_ARRAY_BINDING), vp: gl.getParameter(gl.VIEWPORT),"
		+ "    dt: gl.isEnabled(gl.DEPTH_TEST), bl: gl.isEnabled(gl.BLEND), cu: gl.isEnabled(gl.CULL_FACE), sc: gl.isEnabled(gl.SCISSOR_TEST),"
		+ "    po: gl.isEnabled(gl.POLYGON_OFFSET_FILL), stc: gl.isEnabled(gl.STENCIL_TEST), df: gl.getParameter(gl.DEPTH_FUNC), dm: gl.getParameter(gl.DEPTH_WRITEMASK),"
		+ "    cm: gl.getParameter(gl.COLOR_WRITEMASK), pf: gl.getParameter(gl.POLYGON_OFFSET_FACTOR), pu: gl.getParameter(gl.POLYGON_OFFSET_UNITS)};"
		+ "  gl.viewport(0, 0, w, h); gl.enable(gl.DEPTH_TEST); gl.depthFunc(rev ? gl.GEQUAL : gl.LEQUAL); gl.depthMask(false);"
		+ "  gl.disable(gl.BLEND); gl.disable(gl.CULL_FACE); gl.disable(gl.SCISSOR_TEST); gl.disable(gl.STENCIL_TEST); gl.colorMask(true, true, true, true);"
		+ "  gl.enable(gl.POLYGON_OFFSET_FILL); gl.polygonOffset(rev ? 2 : -2, rev ? 4 : -4);"
		+ "  gl.useProgram(S.p); gl.bindVertexArray(S.vao);"
		+ "  gl.uniform4fv(S.q, [a0, a1, a2, a3, b0, b1, b2, b3, c0, c1, c2, c3, d0, d1, d2, d3]); gl.drawArrays(gl.TRIANGLES, 0, 6);"
		+ "  gl.useProgram(st.prog); gl.bindVertexArray(st.vao); gl.viewport(st.vp[0], st.vp[1], st.vp[2], st.vp[3]);"
		+ "  (st.dt ? gl.enable : gl.disable).call(gl, gl.DEPTH_TEST); (st.bl ? gl.enable : gl.disable).call(gl, gl.BLEND);"
		+ "  (st.cu ? gl.enable : gl.disable).call(gl, gl.CULL_FACE); (st.sc ? gl.enable : gl.disable).call(gl, gl.SCISSOR_TEST);"
		+ "  (st.po ? gl.enable : gl.disable).call(gl, gl.POLYGON_OFFSET_FILL); (st.stc ? gl.enable : gl.disable).call(gl, gl.STENCIL_TEST);"
		+ "  gl.depthFunc(st.df); gl.depthMask(st.dm); gl.colorMask(st.cm[0], st.cm[1], st.cm[2], st.cm[3]); gl.polygonOffset(st.pf, st.pu); }"
		+ "gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, fbD); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, fbR);")
	private static native void jsPunch(WebGL2RenderingContext gl, JSObject ct, JSObject dt, int w, int h,
		float a0, float a1, float a2, float a3, float b0, float b1, float b2, float b3,
		float c0, float c1, float c2, float c3, float d0, float d1, float d2, float d3, boolean rev);
}
