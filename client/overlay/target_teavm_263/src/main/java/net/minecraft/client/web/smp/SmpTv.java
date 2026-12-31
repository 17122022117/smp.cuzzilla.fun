// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.backend.opengl.SmpTvHole;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.web.smp.SmpTvNet.Tv;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.teavm.jso.JSBody;

/**
 * TVs in the world (docs/TV-PLAN.md): the frame, the glow, what an empty or waiting screen shows, and the picture. A video
 * player can't be drawn into the game (its pixels are cross-origin), so it sits BEHIND the canvas and the game leaves a
 * hole where the picture is: a quad drawn with the world, depth tested, writing colour and alpha 0 (SmpStencil
 * "smp_tv/hole"). Whatever stands in front of it (blocks, players, the hand, glass) is drawn over the hole as usual, so it
 * covers the video. A CSS matrix3d pins the player to the picture's corners, from the same camera matrices, every frame.
 * <p>
 * One player at a time (SmpTvNet: the nearest running TV); the others show their video's still and title. Where the
 * picture comes from is one switch in {@link #picture}: input 0 is the video, a console's screen would be a texture there.
 * <p>
 * Tests on a local page can put a bare screen up with window.__smpTvSpike = {bl:[x,y,z], face, w, h, src?} and a player
 * element of their own (test_tv_spike, test_tv_skeptic).
 */
public final class SmpTv {
	private static final float[] CLIP = new float[16];
	private static final float[] POLY = new float[12];   // the screen's outline in pixels, clipped at the eye's plane
	private static final int[] BOX = new int[4];
	// CLIP, POLY and BOX are the TV that is being drawn: with several of them the next one writes over them. What the frame's hole
	// still needs after the world is drawn is kept here (and its outline by SmpTvHole.open)
	private static final float[] HOLE_CLIP = new float[16];
	private static final int[] HOLE_BOX = new int[4];
	private static final float[] SPEC = new float[9];
	private static final float[] C = new float[12];
	private static final float[] PX = new float[24];      // clipping scratch: x, y, w per point
	private static final Matrix4f M = new Matrix4f();
	private static final Vector4f V = new Vector4f();
	private static int frames, polyN;
	private static boolean haveSpec;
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
		if (cam != null && cam.pos != null) {
			tvs(collector, cam);
		}
		if (!SmpQolNet.localPage()) {
			return;
		}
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
		if (SmpTvHole.active) {
			return;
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
		if (!project(cam)) {
			place(false);
			return;
		}
		if (!place(true)) {                     // no player frame (see jsPlace): leave the screen as the world draws it
			blocked = true;
			return;
		}
		hole(collector);
	}

	/** C's four corners through this frame's camera: CLIP, and the outline in pixels. False = nothing of it is in view. */
	private static boolean project(final CameraRenderState cam) {
		// the projection the world is drawn with this frame, not the camera's bare one: GameRenderer.renderLevel adds the
		// view shake (hurt tilt, view bobbing, a gun's recoil) and the nausea warp, and the hole is drawn with those.
		// Placed by the bare one, the picture slid out of its hole whenever the view shook
		Matrix4f m = M.set(net.minecraft.client.renderer.GameRenderer.webLevelProjection).mul(cam.viewRotationMatrix);
		int front = 0;
		for (int i = 0; i < 4; i++) {
			m.transform(V.set(C[i * 3], C[i * 3 + 1], C[i * 3 + 2], 1));
			CLIP[i * 4] = V.x;
			CLIP[i * 4 + 1] = V.y;
			CLIP[i * 4 + 2] = V.z;
			CLIP[i * 4 + 3] = V.w;
			if (V.w > 0) {
				front++;
			}
		}
		polyN = 0;
		if (front > 0) {                        // (else wholly behind the eye)
			outline();
		}
		return polyN >= 3;
	}

	private static void hole(final SubmitNodeCollector collector) {
		final float[] c = C.clone();
		collector.submitCustomGeometry(new PoseStack(), SmpRenderTypes.tvHole(), (pose, vc) -> {
			for (int i = 0; i < 8; i++) {       // both windings: never culled
				int k = i < 4 ? i : 7 - i;
				vertex(vc, pose, c[k * 3], c[k * 3 + 1], c[k * 3 + 2]);
			}
		});
		System.arraycopy(CLIP, 0, HOLE_CLIP, 0, CLIP.length);
		System.arraycopy(BOX, 0, HOLE_BOX, 0, BOX.length);
		SmpTvHole.open(POLY, polyN);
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
			SmpTvHole.copyDepth(main.getDepthTexture(), HOLE_BOX);
		}
	}

	/**
	 * GameRenderer, after a pack's post passes, before the hand: they wrote the whole frame again, so the alpha goes to 1
	 * everywhere, then the hole again where the screen was the nearest thing (the depth kept before the passes). Without a
	 * pack the hole is still there. What is around it goes to 1 at the very end (SmpTvHole.take).
	 */
	private static void afterPostPasses() {
		if (SmpTvHole.active && net.minecraft.client.web.shaderpack.ShaderPacks.isActive()) {
			var main = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
			SmpTvHole.fill(main.getColorTexture(), POLY, 0);
			SmpTvHole.punch(main.getColorTexture(), HOLE_CLIP);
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

	// ------------------------------------------------------------------------------------------------- the TVs
	static net.minecraft.client.KeyMapping keyFull;
	private static final int LIT = 0xF000F0;
	/** Per size: the rim's colour, and the thin lit line inside it (0 = none). */
	private static final int[] RIM = {0xFF3B4147, 0xFF8A9298, 0xFF20262A, 0xFFB08A3C, 0xFF2B2629}, LINE = {0, 0, 0xFF4F7A52, 0xFFC8A24A, 0xFF8FD19E};
	private static final float[] EDGE = {0.13f, 0.12f, 0.11f, 0.11f, 0.17f};
	private static float bx, by, bz;                     // the drawn TV's bottom-left front corner, seen from the camera
	private static Tv cur;
	private static long lastNs;
	private static boolean pinned;

	/** One coloured rectangle on the TV's front: blocks from its bottom left, {@code out} = in front of the case. */
	private record Quad(float x0, float y0, float x1, float y1, float out, int color, int light) {}

	private static void quads(final SubmitNodeCollector to, final RenderType type, final List<Quad> l) {
		quads(to, 0, type, l);
	}

	/** What shines writes no depth, so its order says what lies on top: the poster (0), our quads (1), the text (2). */
	private static void quads(final SubmitNodeCollector to, final int order, final RenderType type, final List<Quad> l) {
		if (l.isEmpty()) {
			return;
		}
		final Quad[] q = l.toArray(new Quad[0]);
		final Tv t = cur;
		final float x = bx, y = by, z = bz;
		to.order(order).submitCustomGeometry(new PoseStack(), type, (pose, vc) -> {
			for (Quad k : q) {
				corner(vc, pose, t, x, y, z, k.x0, k.y0, k.out, 0, 1, k.color, k.light);
				corner(vc, pose, t, x, y, z, k.x1, k.y0, k.out, 1, 1, k.color, k.light);
				corner(vc, pose, t, x, y, z, k.x1, k.y1, k.out, 1, 0, k.color, k.light);
				corner(vc, pose, t, x, y, z, k.x0, k.y1, k.out, 0, 0, k.color, k.light);
			}
		});
	}

	private static void corner(final VertexConsumer vc, final PoseStack.Pose pose, final Tv t, final float x, final float y, final float z,
		final float u, final float v, final float out, final float tu, final float tv, final int color, final int light) {
		vc.addVertex(pose, x + t.rx * u + t.nx * out, y + v, z + t.rz * u + t.nz * out).setColor(color).setUv(tu, tv)
			.setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(t.nx, 0, t.nz);
	}

	private static RenderType plain(final boolean lit) {
		return SmpRenderTypes.car(lit ? SmpRenderTypes.CAR_LIT : SmpRenderTypes.CAR_CUTOUT, 0, SmpCarPack.white());
	}

	private static int fade(final int color, final double k) {
		return (int) Math.round((color >>> 24) * Math.max(0, Math.min(1, k))) << 24 | color & 0xFFFFFF;
	}

	private static int dim(final int color, final double k) {
		int r = (int) ((color >> 16 & 255) * k), g = (int) ((color >> 8 & 255) * k), b = (int) ((color & 255) * k);
		return color & 0xFF000000 | Math.min(255, r) << 16 | Math.min(255, g) << 8 | Math.min(255, b);
	}

	private static void tvs(final SubmitNodeCollector to, final CameraRenderState cam) {
		pinned = false;
		long ns = System.nanoTime();
		float dt = Math.min(0.1f, (ns - lastNs) / 1e9f);
		lastNs = ns;
		var level = Minecraft.getInstance().level;
		if (level != null) {
			for (Tv t : SmpTvNet.tvs.values()) {
				t.seen = false;
				t.on = Math.max(0, Math.min(1, t.on + (t.power ? dt / 0.55f : -dt / 0.3f)));
				if (t.known) {
					one(to, cam, t, level);
				}
			}
		}
		if (full) {
			placeFull();
		} else if (!pinned && SmpTvNet.playing != null) {
			jsPin(false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
		}
	}

	private static void one(final SubmitNodeCollector to, final CameraRenderState cam, final Tv t, final net.minecraft.client.multiplayer.ClientLevel level) {
		double cx = cam.pos.x, cy = cam.pos.y, cz = cam.pos.z;
		// the case hangs at the back of its blocks, 3/16 thick
		double x = t.x + 0.5 - t.rx * 0.5 - t.nx * 0.3125, z = t.z + 0.5 - t.rz * 0.5 - t.nz * 0.3125;
		double front = (cx - x) * t.nx + (cz - z) * t.nz;
		if (front <= 0.01) {
			return;                                 // from behind there is only the case
		}
		cur = t;
		bx = (float) (x - cx);
		by = (float) (t.y - cy);
		bz = (float) (z - cz);
		int tier = Math.min(t.tier, RIM.length - 1);
		float w = t.w, h = t.h, e = EDGE[tier], pw = Math.min(w - 2 * e, (h - 2 * e) * 16 / 9f), ph = pw * 9 / 16;
		float px = (w - pw) / 2, py = (h - ph) / 2;
		var at = new net.minecraft.core.BlockPos.MutableBlockPos((int) Math.floor(t.midX()), (int) Math.floor(t.midY()), (int) Math.floor(t.midZ()));
		int light = SmpCars.pack(level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, at) * 16, level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at) * 16);
		List<Quad> q = new ArrayList<>(), lit = new ArrayList<>();
		// the glass around the picture (it is 16:9, the TV nearly), then the rim
		ring(q, 0, 0, w, h, px, py, px + pw, py + ph, 0.002f, 0xFF0C0E10, light);
		float rim = Math.min(0.055f, e * 0.45f);
		ring(q, 0, 0, w, h, rim, rim, w - rim, h - rim, 0.02f, RIM[tier], light);
		if (LINE[tier] != 0) {
			(t.on > 0.5 ? lit : q).add(new Quad(rim, rim, w - rim, rim + 0.02f, 0.021f, dim(LINE[tier], t.on > 0.5 ? 1 : 0.4), light));
			(t.on > 0.5 ? lit : q).add(new Quad(rim, h - rim - 0.02f, w - rim, h - rim, 0.021f, dim(LINE[tier], t.on > 0.5 ? 1 : 0.4), light));
		}
		// the small lamp under the picture: dark without power, ember while it waits, green while it plays
		float ly = rim + (e - rim) * 0.35f + 0.012f, lw = 0.035f;
		(t.power ? lit : q).add(new Quad(w / 2 - lw, ly, w / 2 + lw, ly + 0.025f, 0.022f, !t.power ? 0xFF2A1512 : t.entry != 0 && t.playing ? 0xFF8FD19E : 0xFFC8A24A, light));
		double far = Math.hypot(cx - t.midX(), cz - t.midZ());      // on the level, to its middle: texts to 40 blocks, the glow to 64
		if (t.on <= 0) {
			q.add(new Quad(px, py, px + pw, py + ph, 0.002f, 0xFF0B0D0F, light));
			q.add(new Quad(px + pw * 0.08f, py + ph * 0.90f, px + pw * 0.30f, py + ph * 0.93f, 0.004f, 0xFF14181B, light));   // a faint reflection
			q.add(new Quad(px + pw * 0.08f, py + ph * 0.84f, px + pw * 0.18f, py + ph * 0.87f, 0.004f, 0xFF111518, light));
			if (far < 12) {
				text(to, px, py, pw, ph, 240, List.of(new Row("no power", 56, 0xFFC5CCD0, 1.4f), new Row("put a lever beside it and switch it on", 80, 0xFFA8B0B5, 1)), light);
			}
		} else if (t.on < 1) {
			// like an old tube: a line jumps out of the middle, then it opens
			float k = t.on < 0.4f ? 0.008f : (float) Math.pow((t.on - 0.4) / 0.6, 2), wide = Math.min(1, t.on / 0.35f);
			q.add(new Quad(px, py, px + pw, py + ph, 0.002f, 0xFF050607, light));
			lit.add(new Quad(px + pw * (1 - wide) / 2, py + ph * (1 - k) / 2, px + pw * (1 + wide) / 2, py + ph * (1 + k) / 2, 0.004f,
				dim(0xFFE9F5EC, 1 - 0.75 * Math.max(0, (t.on - 0.4) / 0.6)), LIT));
		} else {
			picture(to, cam, t, px, py, pw, ph, lit, far);
		}
		quads(to, plain(false), q);
		quads(to, 1, plain(true), lit);
		if (t.on > 0 && far < 64) {
			glow(to, t, w, h);
		}
	}

	private static void ring(final List<Quad> q, final float x0, final float y0, final float x1, final float y1, final float a0, final float b0,
		final float a1, final float b1, final float out, final int color, final int light) {
		q.add(new Quad(x0, y0, x1, b0, out, color, light));
		q.add(new Quad(x0, b1, x1, y1, out, color, light));
		q.add(new Quad(x0, b0, a0, b1, out, color, light));
		q.add(new Quad(a1, b0, x1, b1, out, color, light));
	}

	/** What a running TV shows. */
	private static void picture(final SubmitNodeCollector to, final CameraRenderState cam, final Tv t, final float px, final float py, final float pw,
		final float ph, final List<Quad> lit, final double far) {
		float[] c = C;                             // corners as the viewer sees them: top-left, top-right, bottom-right, bottom-left
		float o = 0.002f, x = bx + t.nx * o, z = bz + t.nz * o;
		c[0] = x + t.rx * px; c[1] = by + py + ph; c[2] = z + t.rz * px;
		c[3] = x + t.rx * (px + pw); c[4] = c[1]; c[5] = z + t.rz * (px + pw);
		c[6] = c[3]; c[7] = by + py; c[8] = c[5];
		c[9] = c[0]; c[10] = c[7]; c[11] = c[2];
		boolean view = project(cam);
		t.seen = view;
		if (t.input == SmpTvNet.VIDEO && t.entry != 0) {
			if (view && !full && SmpTvNet.playing == t) {
				float[] k = CLIP;
				boolean shows = SmpTvNet.shows(t);
				int own = t.tier >= 4 ? 1600 : t.tier >= 3 ? 1280 : 960;      // the player's own size: YouTube sends a picture to match
				if (SmpHeavy.lowMemory()) {
					own = Math.min(own, 960);
				}
				// (before its first picture it is there already, under the card: hidden players don't start)
				pinned = jsPin(true, k[0], k[1], k[3], k[4], k[5], k[7], k[12], k[13], k[15], own, own * 9 / 16, 1);
				if (shows && pinned) {
					hole(to);
					return;
				}
			}
			card(to, t, px, py, pw, ph, lit, far);
			return;
		}
		if (t.input != SmpTvNet.VIDEO) {               // (a console's picture goes here: a texture drawn by us)
			lit.add(new Quad(px, py, px + pw, py + ph, 0.002f, 0xFF0A1410, LIT));
			text(to, px, py, pw, ph, 240, List.of(new Row("HDMI " + t.input + " · no signal", 62, SmpHudKit.IRON, 1.4f)), LIT);
			return;
		}
		// nothing on: slow bands of the brand's green, and what to do
		double s = System.nanoTime() / 1e9;
		lit.add(new Quad(px, py, px + pw, py + ph, 0.002f, 0xFF07100B, LIT));
		int n = 14;
		for (int i = 0; i < n; i++) {
			double k = 0.5 + 0.5 * Math.sin(i * 0.55 - s * 0.6) * Math.sin(i * 0.23 + s * 0.31);
			float y0 = py + ph * i / n, y1 = py + ph * (i + 1) / n - ph * 0.012f;
			lit.add(new Quad(px, y0, px + pw, y1, 0.003f, dim(0xFF1F3A29, 0.35 + 0.65 * k), LIT));
		}
		if (far < 40) {
			text(to, px, py, pw, ph, 240, List.of(new Row("▚ smp.cuzzilla.fun", 44, SmpHudKit.GLOW, 1.5f),
				new Row(SmpInput.use() + " · paste a YouTube link", 72, SmpHudKit.TEXT, 1)), LIT);
		}
	}

	/** A video without its picture here: another TV plays, it loads, it can't, or this player hasn't said yes to YouTube. */
	private static void card(final SubmitNodeCollector to, final Tv t, final float px, final float py, final float pw, final float ph,
		final List<Quad> lit, final double far) {
		SmpTvPoster.Poster p = SmpTvNet.consent == 1 ? SmpTvPoster.get(t.video) : null;
		if (p != null) {
			quads(to, SmpRenderTypes.car(SmpRenderTypes.CAR_LIT, 0, p.id()), List.of(new Quad(px, py, px + pw, py + ph, 0.002f, 0xFF8C8C8C, LIT)));
		} else {
			lit.add(new Quad(px, py, px + pw, py + ph, 0.002f, 0xFF101A15, LIT));
		}
		lit.add(new Quad(px, py, px + pw, py + ph * 0.36f, 0.004f, 0xFF050607, LIT));
		if (t.length > 0) {
			float k = (float) Math.min(1, t.position() / (double) t.length);
			lit.add(new Quad(px, py + ph * 0.345f, px + pw, py + ph * 0.36f, 0.005f, 0xFF26312B, LIT));
			lit.add(new Quad(px, py + ph * 0.345f, px + pw * k, py + ph * 0.36f, 0.006f, SmpHudKit.GLOW, LIT));
		}
		if (far > 40) {
			return;
		}
		String why = SmpTvNet.playing == t ? SmpTvNet.why() : "";
		boolean touch = SmpFullscreen.touchOnly();
		String line = SmpTvNet.consent != 1 ? SmpInput.use() + " to watch · it plays from YouTube"
			: !SmpTvNet.clicked() ? (touch /* any tap on the page is enough for the browser */ ? "tap" : "click") + " to watch"
			: !why.isEmpty() ? why : t.waits ? "waits for somebody to watch" : !t.playing ? "paused" : SmpTvNet.playing == t ? "loading ..." : "from " + t.by;
		int color = why.isEmpty() ? SmpTvNet.consent == 1 && !SmpTvNet.clicked() ? SmpHudKit.GLOW : SmpHudKit.IRON : SmpHudKit.EMBER;
		String first = Minecraft.getInstance().font.plainSubstrByWidth(line, 224);
		int cut = first.length() < line.length() ? first.lastIndexOf(' ') : -1;
		if (cut > 0) {                                  // a reason is never cut off
			text(to, px, py, pw, ph, 240, List.of(new Row(t.title, 90, SmpHudKit.TEXT, 1.1f), new Row(line.substring(0, cut), 106, color, 1),
				new Row(line.substring(cut + 1), 118, color, 1)), LIT);
		} else {
			text(to, px, py, pw, ph, 240, List.of(new Row(t.title, 96, SmpHudKit.TEXT, 1.2f), new Row(line, 116, color, 1)), LIT);
		}
	}

	/** One line on a screen: y in a picture 135 high (240 wide), centred. */
	private record Row(String text, float y, int color, float scale) {}

	/** For the tests: what the last screen with words said. */
	static String drawn = "";

	private static void text(final SubmitNodeCollector to, final float px, final float py, final float pw, final float ph, final float wide,
		final List<Row> rows, final int light) {
		var font = Minecraft.getInstance().font;
		float s = pw / wide;
		PoseStack ps = new PoseStack();
		ps.translate(bx + cur.rx * px + cur.nx * 0.012f, by + py + ph, bz + cur.rz * px + cur.nz * 0.012f);
		ps.rotate(new org.joml.Quaternionf().rotationY((float) Math.atan2(-cur.rz, cur.rx)));
		ps.scale(s, -s, s);
		drawn = String.join(" / ", rows.stream().map(Row::text).toList());
		for (Row r : rows) {
			String fit = SmpHudKit.fit(font, r.text, (int) ((wide - 16) / r.scale));
			ps.pushPose();
			ps.translate(wide / 2, r.y, 0);
			ps.scale(r.scale, r.scale, r.scale);
			to.order(2).submitText(ps, -font.width(fit) / 2f, 0, net.minecraft.network.chat.Component.literal(fit).getVisualOrderText(), false,
				net.minecraft.client.gui.Font.DisplayMode.POLYGON_OFFSET, light, r.color, 0, 0);
			ps.popPose();
		}
	}

	/** Light on the wall around it, in the video's own colour, with a little life in it. Two rings of soft-edged quads. */
	private static void glow(final SubmitNodeCollector to, final Tv t, final float w, final float h) {
		SmpTvPoster.Poster p = t.entry != 0 && SmpTvNet.consent == 1 ? SmpTvPoster.get(t.video) : null;
		double s = System.nanoTime() / 1e9, live = t.entry != 0 && t.playing ? 0.82 + 0.1 * Math.sin(s * 2.3) + 0.08 * Math.sin(s * 5.1 + 1) : 0.45;
		final int in = fade((p == null ? 0xFF8FD19E : p.color()) & 0xFFFFFF | 0x46000000, live * t.on), none = in & 0xFFFFFF;
		final float r = Math.min(2.2f, 0.5f + h * 0.18f), out = -0.18f, x = bx, y = by, z = bz;
		to.submitCustomGeometry(new PoseStack(), SmpRenderTypes.car(SmpRenderTypes.CAR_GLOW, 0, SmpCarPack.white()), (pose, vc) -> {
			float[] X = {0, w, w, 0}, Y = {0, 0, h, h}, A = {-r, w + r, w + r, -r}, B = {-r, -r, h + r, h + r};
			for (int i = 0; i < 4; i++) {
				int j = (i + 1) % 4;
				corner(vc, pose, t, x, y, z, X[i], Y[i], out, 0, 0, in, LIT);
				corner(vc, pose, t, x, y, z, X[j], Y[j], out, 0, 0, in, LIT);
				corner(vc, pose, t, x, y, z, A[j], B[j], out, 0, 0, none, LIT);
				corner(vc, pose, t, x, y, z, A[i], B[i], out, 0, 0, none, LIT);
			}
		});
	}

	// ------------------------------------------------------------------------------------------------- the whole screen
	private static boolean full;
	private static long lostAt;

	static boolean full() {
		return full;
	}

	/** A film's picture really lies over this screen now ({@link #full} alone also holds for a moment after the film or the server is gone). */
	static boolean fullShows(final net.minecraft.client.gui.screens.Screen s) {
		return full && SmpTvNet.playing != null && Minecraft.getInstance().player != null
			&& (s instanceof SmpTvFull || s instanceof net.minecraft.client.gui.screens.ChatScreen);
	}

	/** The same running player, over the whole window. */
	static void openFull() {
		Minecraft mc = Minecraft.getInstance();
		if (SmpTvNet.playing != null && !full) {
			SmpTvNet.pressed();
			full = true;
			lostAt = 0;
			mc.gui.setScreen(new SmpTvFull());
		}
	}

	static void closeFull() {
		full = false;
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof SmpTvFull) {
			mc.gui.setScreen(null);
		}
	}

	/** The world is gone (a kick, a lost connection, another server): the player goes with it. It lay over the "connection lost" screen and its
	 *  buttons otherwise, and went on sounding, because nothing of ours runs without a world. */
	static void gone() {
		full = false;
		SmpTvNet.stop();
	}

	private static final int COLOSSUS = 4;
	private static float house = 1;
	private static long houseAt;

	/** The biggest TV dims the lamps of its hall while it plays (1 = as they are). Asked when the light map is made (10 a second). */
	public static float houseLights() {
		return house;
	}

	private static void dimHouse(final Minecraft mc) {
		long now = System.nanoTime();
		float dt = Math.min(0.1f, (now - houseAt) / 1e9f);
		houseAt = now;
		Tv t = SmpTvNet.playing;
		boolean show = t != null && t.tier == COLOSSUS && t.playing && SmpTvNet.inItsRoom() && mc.player != null
			&& t.distance(mc.player.getEyePosition()) < 40;
		float to = show ? 0.45f : 1;
		house += Math.signum(to - house) * Math.min(Math.abs(to - house), dt * 0.35f);       // (about a second and a half, like a cinema)
	}

	/** Every frame (SmpHud.frame): the key, and what ends the full picture. */
	static void frame(final Minecraft mc) {
		dimHouse(mc);
		while (keyFull != null && keyFull.consumeClick()) {
			if (mc.gui.screen() == null && SmpTvNet.playing != null) {
				openFull();
			}
		}
		if (!full) {
			return;
		}
		var s = mc.gui.screen();
		boolean gone = SmpTvNet.playing == null;
		lostAt = !gone ? 0 : lostAt == 0 ? System.currentTimeMillis() : lostAt;
		if (mc.player.hurtTime > 0 || mc.player.isDeadOrDying() || gone && System.currentTimeMillis() - lostAt > 3000
			|| s != null && !(s instanceof SmpTvFull) && !(s instanceof net.minecraft.client.gui.screens.ChatScreen)) {
			closeFull();
		} else if (s == null) {
			mc.gui.setScreen(new SmpTvFull());               // the chat was closed: back to the picture
		}
	}

	/** Where the picture is on the whole screen, as parts of the window: left, top, width, height. Smaller while you chat. */
	private static void placeFull() {
		Minecraft mc = Minecraft.getInstance();
		float w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
		if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen) {
			jsFull(0.38f, 0.02f, 0.6f, 0.6f, fullShows(mc.gui.screen()));
		} else {
			jsFull(0, 0, 1, Math.max(0.5f, (h - SmpTvFull.BAR) / h), fullShows(mc.gui.screen()));
		}
	}

	static void command(final String what) {                 // (the phone's menu, and tests)
		Minecraft mc = Minecraft.getInstance();
		switch (what) {
			case "settings" -> mc.gui.setScreen(new SmpTvSettings(null, 0));
			case "full" -> openFull();
			case "leave" -> closeFull();
			default -> {
			}
		}
	}

	/** (jsPlace's sums, for the page's own player; mode 1 = behind the canvas, false = hidden.) */
	@JSBody(params = {"ok", "ax", "ay", "aw", "bx", "by", "bw", "dx", "dy", "dw", "W", "H", "mode"}, script = ""
		+ "var P = window.__smpTvPlayer; if (!P) { return false; } if (!ok) { P.pin('', 0, 0, 0); return false; }"
		+ "var S = window.__smpTvPin; if (!S) { S = window.__smpTvPin = {r: null}; var dirty = function () { S.r = null; }; addEventListener('resize', dirty);"
		+ "  addEventListener('scroll', dirty, true); if (window.ResizeObserver) { new ResizeObserver(dirty).observe(document.getElementById('game_frame')); } }"
		+ "var r = S.r || (S.r = document.getElementById('game_frame').getBoundingClientRect());"
		+ "var sx = r.width / 2, sy = -r.height / 2, ox = r.left + r.width / 2, oy = r.top + r.height / 2;"
		+ "var px = function (x, w) { return x * sx + w * ox; }, py = function (y, w) { return y * sy + w * oy; };"
		+ "var A = [px(ax, aw), py(ay, aw), aw], U = [(px(bx, bw) - A[0]) / W, (py(by, bw) - A[1]) / W, (bw - aw) / W],"
		+ "  V = [(px(dx, dw) - A[0]) / H, (py(dy, dw) - A[1]) / H, (dw - aw) / H];"
		+ "var k = Math.max(Math.abs(A[2]), Math.abs(U[2]) * W, Math.abs(V[2]) * H) || 1;"
		+ "var f = function (v) { return (v / k).toPrecision(7); };"
		+ "return P.pin('matrix3d(' + [f(U[0]), f(U[1]), 0, f(U[2]), f(V[0]), f(V[1]), 0, f(V[2]), 0, 0, 1, 0, f(A[0]), f(A[1]), 0, f(A[2])].join(',') + ')', W, H, mode);")
	private static native boolean jsPin(boolean ok, float ax, float ay, float aw, float bx, float by, float bw, float dx, float dy, float dw,
		int W, int H, int mode);

	/** In front of the canvas, in this part of it, 16:9 in its middle; it takes taps (its own buttons, an ad's "skip"). */
	@JSBody(params = {"x", "y", "w", "h", "taps"}, script = "var P = window.__smpTvPlayer; if (!P) { return; }"
		+ "var r = document.getElementById('game_frame').getBoundingClientRect(), bw = r.width * w, bh = r.height * h;"
		+ "var pw = Math.min(bw, bh * 16 / 9), ph = pw * 9 / 16, px = r.left + r.width * x + (bw - pw) / 2, py = r.top + r.height * y + (bh - ph) / 2;"
		+ "P.pin('matrix3d(1,0,0,0,0,1,0,0,0,0,1,0,' + px.toFixed(1) + ',' + py.toFixed(1) + ',0,1)', Math.round(pw), Math.round(ph), 3);"
		+ "var T = window.__smpTouch; if (taps && T && T.hole) { T.hole(px, py, pw, ph); }")      // (a phone's touch layer lies over everything)
	private static native void jsFull(float x, float y, float w, float h, boolean taps);
}
