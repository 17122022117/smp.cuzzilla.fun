// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.backend.opengl.SmpTvHole;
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
	private static final float[] CLIP = new float[16];
	private static final float[] POLY = new float[12];   // the screen's outline in pixels, clipped at the eye's plane
	private static final int[] BOX = new int[4];
	private static final float[] SPEC = new float[9];
	private static final float[] C = new float[12];
	private static final float[] PX = new float[24];      // clipping scratch: x, y, w per point
	private static final Matrix4f M = new Matrix4f();
	private static final Vector4f V = new Vector4f();
	private static int frames, polyN;
	private static boolean haveSpec, reversedZ, revKnown;
	private static boolean blocked;         // the page refused the player frame: no hole either (it would only show black)

	private SmpTv() {
	}

	public static void install() {
		net.minecraft.client.renderer.LevelRenderer.webWorldSubmit = SmpTv::submit;
		net.minecraft.client.renderer.GameRenderer.webBeforePostPasses = SmpTv::beforePostPasses;
		net.minecraft.client.renderer.GameRenderer.webAfterPostPasses = SmpTv::afterPostPasses;
	}

	/** LevelRenderer.submitFeatures, right after the entities (so it is drawn with them, before translucent terrain). */
	private static void submit(final SubmitNodeCollector collector, final CameraRenderState cam) {
		frames++;
		SmpTvHole.active = false;
		String spec = jsScreen();               // "" = unchanged since the last frame, null = no screen
		if (spec == null) {
			haveSpec = false;
		} else if (!spec.isEmpty()) {
			String[] parts = spec.split(",");
			for (int i = 0; i < 9; i++) {
				SPEC[i] = Float.parseFloat(parts[i]);
			}
			haveSpec = true;
		}
		float yaw = jsYaw();                    // test only: turn the view, yaw alone
		var player = net.minecraft.client.Minecraft.getInstance().player;
		if (!Float.isNaN(yaw) && player != null) {
			player.setYRot(yaw);
			player.yRotO = yaw;
		}
		if (!haveSpec || blocked || cam == null || cam.pos == null) {
			place(false);
			return;
		}
		float[] s = SPEC;
		// s: blX, blY, blZ, rightX, rightZ (unit, viewer's right), normalX, normalZ, w, h
		double cx = cam.pos.x, cy = cam.pos.y, cz = cam.pos.z;
		float e = 0.002f;                       // just in front of the case's face
		float bx = (float) (s[0] + s[5] * e - cx), by = (float) (s[1] - cy), bz = (float) (s[2] + s[6] * e - cz);
		float rx = s[3] * s[7], rz = s[4] * s[7], h = s[8];
		// corners as the viewer sees them: top-left, top-right, bottom-right, bottom-left
		float[] c = C;
		c[0] = bx; c[1] = by + h; c[2] = bz;
		c[3] = bx + rx; c[4] = by + h; c[5] = bz + rz;
		c[6] = bx + rx; c[7] = by; c[8] = bz + rz;
		c[9] = bx; c[10] = by; c[11] = bz;
		// the projection the world is drawn with this frame, not the camera's bare one: GameRenderer.renderLevel adds the
		// view shake (hurt tilt, view bobbing, a gun's recoil) and the nausea warp, and the hole is drawn with those.
		// Placed by the bare one, the picture slid out of its hole whenever the view shook
		Matrix4f m = M.set(net.minecraft.client.renderer.GameRenderer.webLevelProjection).mul(cam.viewRotationMatrix);
		int front = 0;
		for (int i = 0; i < 4; i++) {
			m.transform(V.set(c[i * 3], c[i * 3 + 1], c[i * 3 + 2], 1));
			CLIP[i * 4] = V.x;
			CLIP[i * 4 + 1] = V.y;
			CLIP[i * 4 + 2] = V.z;
			CLIP[i * 4 + 3] = V.w;
			if (V.w > 0) {
				front++;
			}
		}
		if (front == 0) {                       // wholly behind the eye
			place(false);
			return;
		}
		outline();
		if (polyN < 3) {
			place(false);
			return;
		}
		if (!place(true)) {                     // no player frame (see jsPlace): leave the screen as the world draws it
			blocked = true;
			return;
		}
		PoseStack ps = new PoseStack();
		collector.submitCustomGeometry(ps, SmpRenderTypes.tvHole(), (pose, vc) -> {
			for (int i = 0; i < 8; i++) {       // both windings: never culled
				int k = i < 4 ? i : 7 - i;
				vertex(vc, pose, C[k * 3], C[k * 3 + 1], C[k * 3 + 2]);
			}
		});
		if (!revKnown) {                        // the projection's depth convention doesn't change
			reversedZ = isReversed(m);
			revKnown = true;
		}
		SmpTvHole.active = true;
	}

	private static boolean isReversed(final Matrix4f m) {
		Vector4f near = m.transform(new Vector4f(0, 0, -0.5f, 1)), far = m.transform(new Vector4f(0, 0, -50f, 1));
		return near.z / near.w > far.z / far.w;
	}

	/**
	 * The screen's outline in pixels (y up, as gl_FragCoord): the quad clipped at w = small (a corner behind the eye
	 * still leaves the part in front), then divided; plus its box. Not clipped to the frame: the fill tests per pixel.
	 */
	private static void outline() {
		var main = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
		int W = main.width, H = main.height;
		float wMin = 1e-3f;
		int n = 0;
		for (int i = 0; i < 4; i++) {
			int j = (i + 1) % 4;
			float wi = CLIP[i * 4 + 3], wj = CLIP[j * 4 + 3];
			if (wi >= wMin) {
				PX[n * 3] = CLIP[i * 4];
				PX[n * 3 + 1] = CLIP[i * 4 + 1];
				PX[n * 3 + 2] = wi;
				n++;
			}
			if ((wi >= wMin) != (wj >= wMin)) {
				float t = (wMin - wi) / (wj - wi);
				PX[n * 3] = CLIP[i * 4] + t * (CLIP[j * 4] - CLIP[i * 4]);
				PX[n * 3 + 1] = CLIP[i * 4 + 1] + t * (CLIP[j * 4 + 1] - CLIP[i * 4 + 1]);
				PX[n * 3 + 2] = wMin;
				n++;
			}
		}
		float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
		for (int i = 0; i < n; i++) {
			float x = (PX[i * 3] / PX[i * 3 + 2] + 1) * 0.5f * W, y = (PX[i * 3 + 1] / PX[i * 3 + 2] + 1) * 0.5f * H;
			x = Math.max(-1e6f, Math.min(1e6f, x));
			y = Math.max(-1e6f, Math.min(1e6f, y));
			POLY[i * 2] = x;
			POLY[i * 2 + 1] = y;
			x0 = Math.min(x0, x);
			y0 = Math.min(y0, y);
			x1 = Math.max(x1, x);
			y1 = Math.max(y1, y);
		}
		polyN = n;
		BOX[0] = (int) Math.max(0, Math.floor(x0) - 2);
		BOX[1] = (int) Math.max(0, Math.floor(y0) - 2);
		BOX[2] = (int) Math.min(W, Math.ceil(x1) + 2);
		BOX[3] = (int) Math.min(H, Math.ceil(y1) + 2);
		if (BOX[2] <= BOX[0] || BOX[3] <= BOX[1]) {
			polyN = 0;                          // off the frame
		}
	}

	/** GameRenderer, before a shader pack's post passes: they leave the depth changed, so keep the screen's piece of it. */
	private static void beforePostPasses() {
		if (SmpTvHole.active && net.minecraft.client.web.shaderpack.ShaderPacks.isActive()) {
			var main = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
			SmpTvHole.copyDepth(main.getDepthTexture(), BOX);
		}
	}

	/**
	 * GameRenderer, after the world (and a pack's post passes), before the hand: the canvas alpha to 1 except the hole.
	 * Vanilla: outside the screen's outline (inside it the hole and what covers it are right). A pack: everywhere, then
	 * the hole again where the screen was the nearest thing (the depth kept before the passes).
	 */
	private static void afterPostPasses() {
		if (!SmpTvHole.active) {
			return;
		}
		var main = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
		if (net.minecraft.client.web.shaderpack.ShaderPacks.isActive()) {
			SmpTvHole.fill(main.getColorTexture(), POLY, 0);
			SmpTvHole.punch(main.getColorTexture(), CLIP);
		} else {
			SmpTvHole.fill(main.getColorTexture(), POLY, polyN);
		}
	}

	/** The player element: a CSS matrix3d straight from the camera (clip x, y, w of the top-left, top-right and
	 * bottom-left corners), so a corner behind the eye is clipped by the browser instead of flipping. */
	private static boolean place(final boolean ok) {
		float[] q = CLIP;
		return jsPlace(ok, q[0], q[1], q[3], q[4], q[5], q[7], q[12], q[13], q[15], frames);
	}

	private static void vertex(final VertexConsumer vc, final PoseStack.Pose pose, final float x, final float y, final float z) {
		vc.addVertex(pose, x, y, z).setColor(-1).setUv(0.5f, 0.5f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0)
			.setNormal(0, 0, 1);
	}

	@JSBody(script = ""
		+ "var t = window.__smpTvSpike; if (!t || !t.bl) { window.__smpTvLast = null; return null; } if (t === window.__smpTvLast) { return ''; } window.__smpTvLast = t;"
		+ "var F = {north: [-1, 0, 0, -1], south: [1, 0, 0, 1], east: [0, -1, 1, 0], west: [0, 1, -1, 0]}[t.face || 'north'];"
		+ "if (!F) { return null; } return [t.bl[0], t.bl[1], t.bl[2], F[0], F[1], F[2], F[3], t.w || 1, t.h || 1].join(',');")
	private static native String jsScreen();

	@JSBody(script = "var t = window.__smpTvSpike; return t && typeof t.yaw === 'number' ? t.yaw : NaN;")
	private static native float jsYaw();

	/** Pins the player element to the screen, in the same frame the GL draws (ok false = hide). Per frame: no layout
	 * reads (the canvas box is kept and refreshed on resize/scroll), and the style is only written when it changed.
	 * False: the page won't let us make the frame. The pinned webcraft's account protection (minecraft-web-auth-vault.js)
	 * blocks every createElement('iframe'); unguarded, that threw out of the world render every frame and the game stood
	 * still for as long as a screen was in view. Said once in the console; step 2 has to settle where the frame comes from. */
	@JSBody(params = {"ok", "ax", "ay", "aw", "bx", "by", "bw", "dx", "dy", "dw", "frames"}, script = ""
		+ "var S = window.__smpTv || (window.__smpTv = {frames: 0, shown: 0}); S.frames = frames;"
		+ "var t = window.__smpTvSpike, el = S.el;"
		+ "if (!ok || !t) { if (el && el.style.display !== 'none') { el.style.display = 'none'; S.c.style.background = '#000'; S.tf = ''; } return false; }"
		+ "var W = 960, H = 540;"
		+ "if (!el || el.__src !== (t.src || '')) { var c = document.getElementById('game_frame'); if (!c) { return false; } if (el) { el.remove(); S.el = null; }"
		+ "  try { el = document.createElement('iframe'); } catch (e) { S.blocked = String(e && e.message || e);"
		+ "    console.error('[smp] tv: no player frame, the screen stays as it is (' + S.blocked + ')'); return false; }"
		+ "  S.el = el; el.id = 'smp-tv'; el.__src = t.src || ''; el.setAttribute('allow', 'autoplay; encrypted-media');"
		+ "  el.style.cssText = 'position:fixed;left:0;top:0;width:' + W + 'px;height:' + H + 'px;border:0;margin:0;padding:0;transform-origin:0 0;z-index:0;pointer-events:none;background:#000;will-change:transform';"
		+ "  if (t.src) { el.src = t.src; } else { el.srcdoc = '<!doctype html><style>html,body{margin:0;height:100%;overflow:hidden;background:#123}'"
		+ "    + '@keyframes s{to{transform:translateX(-240px)}}div{position:absolute;left:0;top:0;width:1200px;height:100%;will-change:transform;animation:s 2s linear infinite;'"
		+ "    + 'background:repeating-linear-gradient(90deg,#e33 0 40px,#3e3 40px 80px,#33e 80px 120px,#fe3 120px 160px,#e3e 160px 200px,#3ee 200px 240px)}'"
		+ "    + 'p{position:absolute;left:30px;top:20px;margin:0;font:bold 80px sans-serif;color:#fff;text-shadow:0 0 8px #000}</style><div></div><p>TV TEST</p>'; }"
		+ "  c.parentNode.insertBefore(el, c); S.c = c; S.tf = '';"
		+ "  if (getComputedStyle(c).position === 'static') { c.style.position = 'relative'; } c.style.zIndex = '1';"
		+ "  S.r = null; if (!S.watch) { S.watch = true; var dirty = function () { S.r = null; }; addEventListener('resize', dirty); addEventListener('scroll', dirty, true);"
		+ "    if (window.ResizeObserver) { new ResizeObserver(dirty).observe(c); } } }"
		+ "var r = S.r || (S.r = S.c.getBoundingClientRect());"
		// homogeneous pixel coordinates of a clip point: x = (cx/cw + 1)/2 * width + left, times cw
		+ "var sx = r.width / 2, sy = -r.height / 2, ox = r.left + r.width / 2, oy = r.top + r.height / 2;"
		+ "var px = function (x, w) { return x * sx + w * ox; }, py = function (y, w) { return y * sy + w * oy; };"
		+ "var A = [px(ax, aw), py(ay, aw), aw], U = [(px(bx, bw) - A[0]) / W, (py(by, bw) - A[1]) / W, (bw - aw) / W],"
		+ "  V = [(px(dx, dw) - A[0]) / H, (py(dy, dw) - A[1]) / H, (dw - aw) / H];"
		+ "var k = Math.max(Math.abs(A[2]), Math.abs(U[2]) * W, Math.abs(V[2]) * H) || 1;"
		+ "var f = function (v) { return (v / k).toPrecision(7); };"
		+ "var tf = 'matrix3d(' + [f(U[0]), f(U[1]), 0, f(U[2]), f(V[0]), f(V[1]), 0, f(V[2]), 0, 0, 1, 0, f(A[0]), f(A[1]), 0, f(A[2])].join(',') + ')';"
		+ "if (tf !== S.tf) { el.style.transform = S.tf = tf; }"
		+ "if (el.style.display === 'none' || S.c.style.background !== 'transparent') { el.style.display = ''; S.c.style.background = 'transparent'; } S.shown++;"
		+ "S.corners = aw > 0 && bw > 0 && dw > 0 ? [[A[0] / aw, A[1] / aw], [px(bx, bw) / bw, py(by, bw) / bw], [px(dx, dw) / dw, py(dy, dw) / dw]] : null;"
		+ "return true;")
	private static native boolean jsPlace(boolean ok, float ax, float ay, float aw, float bx, float by, float bw, float dx,
		float dy, float dw, int frames);
}
