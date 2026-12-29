// SMP cars (docs/DECISIONS.md § The slipstream). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ParticleStatus;
import org.teavm.jso.JSBody;

/**
 * The slipstream as its driver sees it: long streaks of air running back along the car's sides and over its roof while
 * the server gives it more top speed than its own (a race only), stronger the more it gives. From inside only a few, close
 * beside the windscreen's edges, never over the road ahead. With the fewest particles (the Low preset, which every new player
 * starts with) short and faint ones, with reduced motion none; the HUD says the word.
 * Shorter and fainter streaks are the wind of the car's own speed, with its sound: from half its top speed, growing all
 * the way to it, so the last blocks per second are felt although the pull has faded (docs/GEARBOX-PLAN.md).
 */
final class SmpCarWake {
	private static final int LINES = 14, INSIDE = 6;
	private static final double LONG = 2.6, TOW_LONG = 5, AHEAD = 4, BEHIND = 5;
	/** prefers-reduced-motion, read once (-1: not yet). */
	private static int still = -1;
	private static Identifier streak;
	private static double last = Double.NaN, run;
	/** 0 to 1, eased: how strongly the car is being pulled along. */
	static double level;
	/** The tow's streaks as last drawn: 0 none, 1 faint, 2 full. */
	static int lines;
	/** 0 to 1: the wind, for whoever rides the car, inside and out. */
	static double wind;

	/** The wind of this speed: nothing below half of the car's top speed, then ever faster growing up to it. */
	static double windAt(final double speed, final double top) {
		double k = Math.max(0, Math.min(1, (speed / top - 0.5) / 0.5));
		return k * k;
	}

	/** Once a frame, in a car or not: the wind this client's player hears. */
	static void rush(final CarClient client, final double now) {
		SmpCarNet.Seen seen = SmpCarNet.myCar != 0 ? SmpCarNet.seen(SmpCarNet.myCar) : null;
		CarView v = client != null && seen != null && seen.spec != null ? client.view(seen.id) : null;
		wind = v == null || seen.spec.topSpeed <= 0 ? 0 : windAt(v.speed(), seen.spec.topSpeed);
		CarState own = client == null || SmpCarNet.myCar == 0 || client.driving() != SmpCarNet.myCar ? null : client.ownState();
		SmpCarSound.gearbox(own != null && own.askTimer < 0);
		SmpCarSound.wind(wind, Minecraft.getInstance().options.getCameraType().isFirstPerson());
	}

	private SmpCarWake() {
	}

	/** Once a frame, before anything reads the level: from the values the car is really driven with. */
	static void tick(final CarState own, final double now) {
		double dt = Double.isNaN(last) ? 0 : Math.max(0, Math.min(0.1, now - last));
		last = now;
		double want = own == null ? 0 : Math.max(0, Math.min(1, (own.topSpeedScale - 1) / 0.09));
		level = own == null ? 0 : level + (want - level) * (1 - Math.exp(-dt * 5));
		if (level < 0.01) {
			level = 0;
		}
	}

	static void submit(final SubmitNodeCollector collector, final CameraRenderState cam, final double now) {
		CarClient client = SmpCarNet.client();
		SmpCarNet.Seen seen = SmpCarNet.myCar != 0 ? SmpCarNet.seen(SmpCarNet.myCar) : null;
		boolean driver = client != null && seen != null && seen.spec != null && client.driving() == seen.id;
		double before = last;
		tick(driver ? client.ownState() : null, now);
		CarView v = client != null && seen != null && seen.spec != null && (level > 0 || wind > 0.02) ? client.view(seen.id) : null;
		lines = 0;
		if (v == null) {
			return;
		}
		if (streak == null) {
			NativeImage img = new NativeImage(8, 32, false);
			for (int y = 0; y < 32; y++) {
				for (int x = 0; x < 8; x++) {
					double across = 1 - Math.abs((x + 0.5) / 4 - 1), along = Math.sin(Math.PI * (y + 0.5) / 32);
					img.setPixel(x, y, (int) Math.round(255 * across * along * along) << 24 | 0xFFFFFF);
				}
			}
			streak = Identifier.fromNamespaceAndPath("smp", "cars/wake");
			Minecraft.getInstance().getTextureManager().register(streak, new DynamicTexture(() -> "smp car wake", img));
		}
		double speed = v.speed();
		run += Double.isNaN(before) ? 0 : Math.max(0, Math.min(0.1, now - before)) * (speed * 0.55 + 4);
		double[] box = box(seen.spec);
		// a shader pack picks its program by the type's name: its "eyes" shine, so there it is the plain blended type
		int kind = EntityRenderDispatcher.web263SkipBlobShadows ? SmpRenderTypes.CAR_TRANSLUCENT : SmpRenderTypes.CAR_LIT;
		RenderType type = SmpRenderTypes.car(kind, 0, streak);
		if (still < 0) {
			still = reducedMotion() ? 1 : 0;
		}
		boolean inside = Minecraft.getInstance().options.getCameraType().isFirstPerson();
		int tow = level <= 0 || still == 1 ? 0 : Minecraft.getInstance().options.particles().get() == ParticleStatus.MINIMAL ? 1 : 2;
		lines = tow;
		collector.submitCustomGeometry(new PoseStack(), type, (pose, vc) -> {
			streaks(vc, v, cam, box, LINES, LONG, AHEAD, 0.15 * wind, speed, 0.022);
			if (tow > 0) {
				if (inside) {
					streaks(vc, v, cam, box, INSIDE, LONG, 1.8, (tow == 1 ? 0.25 : 0.4) * level, speed, 0.016);
				} else if (tow == 1) {
					streaks(vc, v, cam, box, LINES, LONG, AHEAD, 0.34 * level, speed, 0.022);
				} else {
					streaks(vc, v, cam, box, LINES, TOW_LONG, AHEAD, 0.6 * level, speed, 0.03);
				}
			}
		});
	}

	/** So many streaks round the car, each {@code length} long, from {@code ahead} of its middle to behind it. */
	private static void streaks(final VertexConsumer vc, final CarView v, final CameraRenderState cam, final double[] box, final int lines,
			final double length, final double ahead, final double strength, final double speed, final double wide) {
		double span = ahead + BEHIND + length;
		double[] a = new double[3], b = new double[3];
		for (int i = 0; i < lines; i++) {
			// where round the car: seven a side, from the sills to over the roof's edge, each at its own pace
			double side = i % 2 == 0 ? 1 : -1, k = (i / 2 + 0.5) / (lines / 2), odd = frac(i * 0.618034);
			double x = side * (box[0] + 0.25 + 0.5 * odd) * (k > 0.8 ? 0.55 : 1), y = box[1] * (0.15 + 1.05 * k);
			double z = ahead - (run * (0.85 + 0.3 * odd) + odd * span) % span;
			double alpha = strength * Math.min(1, Math.min((ahead - z) / 2, (z + BEHIND + length) / 3)) * Math.min(1, speed / 15);
			if (alpha < 0.01) {
				continue;
			}
			at(v, x, y, z, cam, a);
			at(v, x, y, z - length, cam, b);
			quad(vc, a, b, wide, Math.round((float) alpha * 255) << 24 | 0xEAF4F2);
		}
	}

	@JSBody(script = "try { return matchMedia('(prefers-reduced-motion: reduce)').matches; } catch (e) { return false; }")
	private static native boolean reducedMotion();

	private static double frac(final double t) {
		return t - Math.floor(t);
	}

	/** Half the car's width and its height above the body's origin. */
	private static double[] box(final CarSpec s) {
		double w = 0, h = 0;
		for (int i = 0; i < s.body.length; i += 6) {
			w = Math.max(w, Math.max(Math.abs(s.body[i]), Math.abs(s.body[i + 3])));
			h = Math.max(h, s.body[i + 4]);
		}
		return new double[] {w, h};
	}

	/** A point of the car (left, up from its floor, forward) as the camera has it. */
	private static void at(final CarView v, final double x, final double y, final double z, final CameraRenderState cam, final double[] out) {
		M.rotate(v.qx, v.qy, v.qz, v.qw, x, y - 0.4, z, out);
		out[0] += v.px - cam.pos.x;
		out[1] += v.py - cam.pos.y;
		out[2] += v.pz - cam.pos.z;
	}

	/** A streak from a to b, turned to face the camera, gone where it would brush the eye. */
	private static void quad(final VertexConsumer vc, final double[] a, final double[] b, final double wide, final int color) {
		double dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
		double sx = dy * a[2] - dz * a[1], sy = dz * a[0] - dx * a[2], sz = dx * a[1] - dy * a[0], l = Math.sqrt(sx * sx + sy * sy + sz * sz);
		if (l < 1e-6 || Math.min(a[0] * a[0] + a[1] * a[1] + a[2] * a[2], b[0] * b[0] + b[1] * b[1] + b[2] * b[2]) < 1) {
			return;
		}
		sx *= wide / l;
		sy *= wide / l;
		sz *= wide / l;
		put(vc, a[0] - sx, a[1] - sy, a[2] - sz, color, 0, 0);
		put(vc, b[0] - sx, b[1] - sy, b[2] - sz, color, 0, 1);
		put(vc, b[0] + sx, b[1] + sy, b[2] + sz, color, 1, 1);
		put(vc, a[0] + sx, a[1] + sy, a[2] + sz, color, 1, 0);
	}

	private static void put(final VertexConsumer vc, final double x, final double y, final double z, final int color, final float u, final float v) {
		vc.addVertex((float) x, (float) y, (float) z, color, u, v, OverlayTexture.NO_OVERLAY, 0xF000F0, 0, 1, 0);
	}
}
