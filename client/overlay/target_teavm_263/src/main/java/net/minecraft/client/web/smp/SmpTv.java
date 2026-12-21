// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.teavm.jso.JSBody;

/**
 * TV spike (docs/TV-PLAN.md step 1). A video player can't be drawn into the game (its pixels are cross-origin), so it
 * sits BEHIND the canvas and the game leaves a hole where the screen is: the screen quad is drawn with the world, depth
 * tested, writing colour and alpha 0 (SmpStencil "smp_tv/hole"). Whatever stands in front of it (blocks, players, the
 * hand, glass) is drawn over the hole as usual, so it covers the video. A CSS matrix3d pins the player to the screen's
 * four corners, from the same camera matrices, every frame.
 *
 * Spike only: the screen comes from window.__smpTvSpike = {bl:[x,y,z], face:"north"|"south"|"east"|"west", w, h,
 * src?}; the player is a stand-in page (CSS animation, no network) unless src is given.
 */
public final class SmpTv {
	private static final float[] NDC = new float[12];
	private static final float[] CLIP = new float[16];
	private static int frames;
	private static boolean holeThisFrame, reversedZ;

	private SmpTv() {
	}

	public static void install() {
		net.minecraft.client.renderer.LevelRenderer.webWorldSubmit = SmpTv::submit;
		net.minecraft.client.renderer.GameRenderer.webAfterPostPasses = SmpTv::afterPostPasses;
	}

	/** LevelRenderer.submitFeatures, right after the entities (so it is drawn with them, before translucent terrain). */
	private static void submit(final SubmitNodeCollector collector, final CameraRenderState cam) {
		frames++;
		holeThisFrame = false;
		String spec = jsScreen();
		if (spec == null || cam == null || cam.pos == null) {
			place(false);
			return;
		}
		String[] parts = spec.split(",");
		float[] s = new float[parts.length];
		for (int i = 0; i < parts.length; i++) {
			s[i] = Float.parseFloat(parts[i]);
		}
		// s: blX, blY, blZ, rightX, rightZ (unit, viewer's right), normalX, normalZ, w, h
		double cx = cam.pos.x, cy = cam.pos.y, cz = cam.pos.z;
		float e = 0.002f;                       // just in front of the case's face
		float bx = (float) (s[0] + s[5] * e - cx), by = (float) (s[1] - cy), bz = (float) (s[2] + s[6] * e - cz);
		float rx = s[3] * s[7], rz = s[4] * s[7], h = s[8];
		// corners as the viewer sees them: top-left, top-right, bottom-right, bottom-left
		float[] c = {bx, by + h, bz, bx + rx, by + h, bz + rz, bx + rx, by, bz + rz, bx, by, bz};
		PoseStack ps = new PoseStack();
		collector.submitCustomGeometry(ps, SmpRenderTypes.tvHole(), (pose, vc) -> {
			for (int i : new int[] {0, 1, 2, 3, 3, 2, 1, 0}) {   // both windings: never culled
				vertex(vc, pose, c[i * 3], c[i * 3 + 1], c[i * 3 + 2]);
			}
		});
		Matrix4f m = new Matrix4f(cam.projectionMatrix).mul(cam.viewRotationMatrix);
		Vector4f v = new Vector4f();
		boolean ok = true;
		for (int i = 0; i < 4; i++) {
			m.transform(v.set(c[i * 3], c[i * 3 + 1], c[i * 3 + 2], 1));
			if (v.w < 0.05f) {
				ok = false;                     // a corner beside or behind the eye: no plane mapping (spike: hidden)
			}
			CLIP[i * 4] = v.x;
			CLIP[i * 4 + 1] = v.y;
			CLIP[i * 4 + 2] = v.z;
			CLIP[i * 4 + 3] = v.w;
			NDC[i * 3] = v.x / v.w;
			NDC[i * 3 + 1] = v.y / v.w;
			NDC[i * 3 + 2] = v.w;
		}
		Vector4f near = m.transform(new Vector4f(0, 0, -0.5f, 1)), far = m.transform(new Vector4f(0, 0, -50f, 1));
		reversedZ = near.z / near.w > far.z / far.w;
		holeThisFrame = true;
		place(ok);
	}

	/** GameRenderer, after a shader pack's post passes (they draw the whole frame again): the hole once more. */
	private static void afterPostPasses() {
		if (!holeThisFrame || !net.minecraft.client.web.shaderpack.ShaderPacks.isActive()) {
			return;
		}
		var main = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
		com.mojang.renderpearl.backend.opengl.SmpTvHole.punch(main.getColorTexture(), main.getDepthTexture(), CLIP, reversedZ);
	}

	private static void place(final boolean ok) {
		float[] n = NDC;
		jsPlace(ok, n[0], n[1], n[3], n[4], n[6], n[7], n[9], n[10], frames);
	}

	private static void vertex(final VertexConsumer vc, final PoseStack.Pose pose, final float x, final float y, final float z) {
		vc.addVertex(pose, x, y, z).setColor(-1).setUv(0.5f, 0.5f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0)
			.setNormal(0, 0, 1);
	}

	@JSBody(script = ""
		+ "var t = window.__smpTvSpike; if (!t || !t.bl) { return null; }"
		+ "var F = {north: [-1, 0, 0, -1], south: [1, 0, 0, 1], east: [0, -1, 1, 0], west: [0, 1, -1, 0]}[t.face || 'north'];"
		+ "if (!F) { return null; } return [t.bl[0], t.bl[1], t.bl[2], F[0], F[1], F[2], F[3], t.w || 1, t.h || 1].join(',');")
	private static native String jsScreen();

	/** Pins the player element to the four corners (NDC x, y; ok false = hide), in the same frame the GL draws. */
	@JSBody(params = {"ok", "x0", "y0", "x1", "y1", "x2", "y2", "x3", "y3", "frames"}, script = ""
		+ "var n = ok ? [x0, y0, 0, x1, y1, 0, x2, y2, 0, x3, y3, 0] : null;"
		+ "var S = window.__smpTv || (window.__smpTv = {frames: 0, shown: 0}); S.frames = frames;"
		+ "var c = document.getElementById('game_frame'); if (!c) { return; }"
		+ "var el = document.getElementById('smp-tv'), t = window.__smpTvSpike;"
		+ "if (!n || !t) { if (el && el.style.display !== 'none') { el.style.display = 'none'; c.style.background = ''; } return; }"
		+ "var W = 960, H = 540;"
		+ "if (!el || el.__src !== (t.src || '')) { if (el) { el.remove(); }"
		+ "  el = document.createElement('iframe'); el.id = 'smp-tv'; el.__src = t.src || ''; el.setAttribute('allow', 'autoplay; encrypted-media');"
		+ "  el.style.cssText = 'position:fixed;left:0;top:0;width:' + W + 'px;height:' + H + 'px;border:0;margin:0;padding:0;transform-origin:0 0;z-index:0;pointer-events:none;background:#000';"
		+ "  if (t.src) { el.src = t.src; } else { el.srcdoc = '<!doctype html><style>html,body{margin:0;height:100%;overflow:hidden;background:#123}'"
		+ "    + '@keyframes s{to{background-position:240px 0}}@keyframes b{0%{left:0}100%{left:860px}}'"
		+ "    + 'body{background:repeating-linear-gradient(90deg,#e33 0 40px,#3e3 40px 80px,#33e 80px 120px,#fe3 120px 160px,#e3e 160px 200px,#3ee 200px 240px);animation:s 2s linear infinite}'"
		+ "    + 'i{position:absolute;top:200px;width:100px;height:140px;background:#fff;animation:b 3s linear infinite alternate}'"
		+ "    + 'p{position:absolute;left:30px;top:20px;margin:0;font:bold 80px sans-serif;color:#fff;text-shadow:0 0 8px #000}</style><p>TV TEST</p><i></i>'; }"
		+ "  c.parentNode.insertBefore(el, c); }"
		+ "if (getComputedStyle(c).position === 'static') { c.style.position = 'relative'; } c.style.zIndex = '1'; c.style.background = 'transparent';"
		+ "var r = c.getBoundingClientRect(), P = [];"
		+ "for (var i = 0; i < 4; i++) { P.push([r.left + (n[i * 3] + 1) / 2 * r.width, r.top + (1 - n[i * 3 + 1]) / 2 * r.height]); }"
		// homography: the player's rectangle (0,0)-(W,0)-(W,H)-(0,H) onto the four screen points
		+ "function adj(m) { return [m[4]*m[8]-m[5]*m[7], m[2]*m[7]-m[1]*m[8], m[1]*m[5]-m[2]*m[4], m[5]*m[6]-m[3]*m[8], m[0]*m[8]-m[2]*m[6], m[2]*m[3]-m[0]*m[5], m[3]*m[7]-m[4]*m[6], m[1]*m[6]-m[0]*m[7], m[0]*m[4]-m[1]*m[3]]; }"
		+ "function mul(a, b) { var o = []; for (var i = 0; i < 3; i++) { for (var j = 0; j < 3; j++) { o.push(a[i*3]*b[j] + a[i*3+1]*b[3+j] + a[i*3+2]*b[6+j]); } } return o; }"
		+ "function mv(m, v) { return [m[0]*v[0]+m[1]*v[1]+m[2]*v[2], m[3]*v[0]+m[4]*v[1]+m[5]*v[2], m[6]*v[0]+m[7]*v[1]+m[8]*v[2]]; }"
		+ "function basis(p) { var m = [p[0][0], p[1][0], p[2][0], p[0][1], p[1][1], p[2][1], 1, 1, 1], v = mv(adj(m), [p[3][0], p[3][1], 1]);"
		+ "  return mul(m, [v[0], 0, 0, 0, v[1], 0, 0, 0, v[2]]); }"
		+ "var h = mul(basis(P), adj(basis([[0, 0], [W, 0], [W, H], [0, H]]))); for (var k = 0; k < 9; k++) { h[k] /= h[8]; }"
		+ "el.style.transform = 'matrix3d(' + [h[0], h[3], 0, h[6], h[1], h[4], 0, h[7], 0, 0, 1, 0, h[2], h[5], 0, h[8]].join(',') + ')';"
		+ "if (el.style.display === 'none') { el.style.display = ''; } S.shown++; S.corners = P;")
	private static native void jsPlace(boolean ok, float x0, float y0, float x1, float y1, float x2, float y2, float x3,
		float y3, int frames);
}
