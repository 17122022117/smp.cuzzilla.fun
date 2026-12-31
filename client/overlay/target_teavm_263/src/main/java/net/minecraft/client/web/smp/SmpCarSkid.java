// SMP cars (docs/DRIFT-PLAN.md § What a slide looks like). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;

/**
 * What sliding tyres leave behind: dark marks on the ground and smoke that hangs in the air (dust in the ground's own
 * colour on grass, sand and gravel; nothing on ice). Only for cars with the drift handling: their slides last seconds.
 * How much each tyre slides comes from the car as it is drawn, so the driver and everyone watching see the same.
 *
 * The marks are strips lying a hair above the ground, joined end to end; the smoke is soft discs facing the camera,
 * thinner close to the eye so a driver always sees the road through their own smoke. Both are kept in small numbers.
 */
final class SmpCarSkid {
	private static final double FROM = 3, FULL = 10;          // blocks a second of sliding: nothing below, all of it above
	private static final double STEP = 0.55, STAY = 28, FADE = 9, FAR = 80;
	private static final int MARKS = 1500, PUFFS = 240;

	/** One tyre's trail: where its last mark ended. */
	static final class Trail {
		private double x, y, z, lx, lz, k, smoke;
		private float alpha;
		private boolean on;
	}

	/** A strip of rubber: its near edge (two corners), its far edge, how dark at each. */
	private record Mark(double[] at, float a0, float a1, int rgb, double born) {
	}

	private static final class Puff {
		double x, y, z, vx, vy, vz, born, life;
		float size, grow, alpha, turn;
		int rgb;
		boolean mine;
		double away;                                          // this frame: from the camera
	}

	/**
	 * Our own car's marks, and everybody else's. There are never more than MARKS and PUFFS of all together; when it gets tight our own
	 * car keeps half of each: a slide is read from one's own marks, and eight cars would leave one second of them.
	 */
	private static final ArrayDeque<Mark> LAID = new ArrayDeque<>(), OTHERS = new ArrayDeque<>();
	private static final List<Puff> AIR = new ArrayList<>();
	private static final Random RND = new Random(5);
	private static final double[] P = new double[3], V = new double[3];
	private static Identifier strip, puff;
	private static double last = Double.NaN;
	/** For the tests: strips laid and puffs made since the page opened, and the hardest sliding tyre of the last car. */
	static int laid, puffed;
	static double hardest;

	private SmpCarSkid() {
	}

	static int marks() {
		return LAID.size() + OTHERS.size();
	}

	/** Marks of our own car. */
	static int mine() {
		return LAID.size();
	}

	static int puffs() {
		return AIR.size();
	}

	static void clear() {
		LAID.clear();
		OTHERS.clear();
		AIR.clear();
	}

	/** One car this frame ({@code now} in seconds). The trails are the car's own; returns them. */
	static Trail[] car(final Trail[] had, final ClientLevel world, final CarSpec spec, final CarView view, final double now, final double dt, final boolean mine) {
		if (spec.drift == null || world == null) {
			return had;
		}
		double away = mine ? 0 : Minecraft.getInstance().gameRenderer.mainCamera().position().distanceTo(new net.minecraft.world.phys.Vec3(view.px, view.py, view.pz));
		if (away > FAR) {
			return null;                                      // nobody would see it: nothing is laid, and nothing joined up later
		}
		Trail[] trails = had;
		if (trails == null || trails.length != view.wheels) {
			trails = new Trail[view.wheels];
			for (int i = 0; i < trails.length; i++) {
				trails[i] = new Trail();
			}
		}
		M.unrotate(view.qx, view.qy, view.qz, view.qw, view.vx, view.vy, view.vz, V);
		double left = V[0], on = V[2];
		M.unrotate(view.qx, view.qy, view.qz, view.qw, view.wx, view.wy, view.wz, V);
		double turn = V[1];                                   // about the car's own up axis, to the left positive
		hardest = 0;
		for (int i = 0; i < view.wheels; i++) {
			CarSpec.Wheel w = spec.wheels[i];
			Trail t = trails[i];
			if (view.compression[i] <= 1e-4) {                // in the air
				t.on = false;
				t.k = 0;
				continue;
			}
			// the tyre's own motion over the ground: the car's plus its turning, along and across where the wheel points
			double vx = left + turn * w.z, vz = on - turn * w.x;
			double s = -view.steer * w.steer, len = Math.sqrt(1 + s * s);
			double along = (vz + vx * s) / len, across = (vx - vz * s) / len;
			double slide = Math.hypot(view.spin[i] * w.radius - along, across);
			double want = Math.max(0, Math.min(1, (slide - FROM) / (FULL - FROM)));
			t.k += (want - t.k) * (1 - Math.exp(-dt / 0.08));
			hardest = Math.max(hardest, t.k);
			if (t.k < 0.04) {
				t.on = false;
				continue;
			}
			M.rotate(view.qx, view.qy, view.qz, view.qw, w.x, w.y - (w.restLength - view.compression[i]) - w.radius, w.z, P);
			ground(world, t, view.px + P[0], view.py + P[1], view.pz + P[2], view, w, now, dt, mine, away);
		}
		return trails;
	}

	private static final BlockPos.MutableBlockPos AT = new BlockPos.MutableBlockPos();

	private static void ground(final ClientLevel world, final Trail t, final double x, final double y, final double z, final CarView view,
			final CarSpec.Wheel w, final double now, final double dt, final boolean mine, final double away) {
		// the block the tyre stands on, and its top (a carpet or a slab counts, a flower doesn't)
		BlockState on = null;
		double top = y;
		for (double down : new double[] {-0.03, 0.12}) {
			AT.set((int) Math.floor(x), (int) Math.floor(y - down), (int) Math.floor(z));
			BlockState b = world.getBlockState(AT);
			var shape = b.getCollisionShape(world, AT);
			if (!shape.isEmpty()) {
				double h = AT.getY() + shape.max(Direction.Axis.Y);
				if (Math.abs(h - y) < 0.3) {
					on = b;
					top = h;
					break;
				}
			}
		}
		if (on == null || on.is(BlockTags.ICE)) {
			t.on = false;
			return;
		}
		boolean loose = on.is(BlockTags.MINEABLE_WITH_SHOVEL);
		int rgb = loose ? on.getMapColor(world, AT).col : 0xE4E6EA;

		// ---- the mark: a strip from where the last one ended, square to the way the tyre went
		float dark = (float) (loose ? 0.30 : 0.62) * (float) t.k;
		double dx = x - t.x, dz = z - t.z, d = Math.hypot(dx, dz);
		if (t.on && (d > 4 || Math.abs(top - t.y) > 0.6)) {   // put somewhere else, or off a step
			t.on = false;
		}
		if (!t.on) {
			t.on = true;
			t.lx = t.lz = 0;
			t.x = x;
			t.y = top;
			t.z = z;
			t.alpha = 0;                                      // (it starts from nothing: no hard edge)
		} else if (d >= STEP * (1 + away / 25)) {                 // (longer strips far away: the near ones keep more of the room)
			double half = 0.12 * w.tyres, lx = dz / d * half, lz = -dx / d * half;
			if (t.lx == 0 && t.lz == 0) {
				t.lx = lx;
				t.lz = lz;
			}
			(mine ? LAID : OTHERS).add(new Mark(new double[] {t.x + t.lx, t.y, t.z + t.lz, t.x - t.lx, x - lx, top, z - lz, x + lx, t.z - t.lz, z + lz},
				t.alpha, dark, loose ? shade(rgb, 0.35) : 0x0B0B0D, now));
			laid++;
			if (marks() > MARKS) {
				(LAID.size() > MARKS / 2 || OTHERS.isEmpty() ? LAID : OTHERS).poll();
			}
			t.x = x;
			t.y = top;
			t.z = z;
			t.lx = lx;
			t.lz = lz;
			t.alpha = dark;
		}

		// ---- the smoke
		t.smoke += dt * t.k * (loose ? 9 : 17) / (1 + away / 25);
		while (t.smoke >= 1) {
			t.smoke -= 1;
			if (!room(mine)) {
				continue;
			}
			Puff p = new Puff();
			p.x = x + (RND.nextDouble() - 0.5) * 0.4;
			p.y = top + 0.14;
			p.z = z + (RND.nextDouble() - 0.5) * 0.4;
			p.vx = view.vx * 0.16 + (RND.nextDouble() - 0.5) * 0.9;
			p.vz = view.vz * 0.16 + (RND.nextDouble() - 0.5) * 0.9;
			p.vy = loose ? 0.5 : 0.45 + 0.4 * RND.nextDouble();
			p.born = now;
			p.life = (loose ? 0.7 : 1.2) + 0.7 * RND.nextDouble();
			p.size = 0.28f;
			p.grow = (float) ((loose ? 0.9 : 1.5) * (0.8 + 0.5 * RND.nextDouble()));
			p.alpha = (float) ((loose ? 0.30 : 0.26) * (0.35 + 0.65 * t.k));
			p.turn = (float) (RND.nextDouble() * Math.PI * 2);
			p.rgb = rgb;
			p.mine = mine;
			AIR.add(p);
			puffed++;
		}
	}

	/** Room for one more puff: the others together never have more than half, and ours takes the place of one of theirs. */
	private static boolean room(final boolean mine) {
		int theirs = 0, old = -1;
		for (int i = 0; i < AIR.size(); i++) {
			if (!AIR.get(i).mine) {
				theirs++;
				if (old < 0 || AIR.get(i).born < AIR.get(old).born) {
					old = i;
				}
			}
		}
		if (AIR.size() < PUFFS) {
			return mine || theirs < PUFFS / 2;
		}
		if (mine && old >= 0) {
			AIR.remove(old);
			return true;
		}
		return false;
	}

	private static int shade(final int rgb, final double k) {
		return (int) ((rgb >> 16 & 255) * k) << 16 | (int) ((rgb >> 8 & 255) * k) << 8 | (int) ((rgb & 255) * k);
	}

	// -------------------------------------------------------------------------------------------------------- drawing
	private static Identifier texture(final String name, final int w, final int h, final java.util.function.DoubleBinaryOperator alpha) {
		NativeImage img = new NativeImage(w, h, false);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				double a = Math.max(0, Math.min(1, alpha.applyAsDouble((x + 0.5) / w * 2 - 1, (y + 0.5) / h * 2 - 1)));
				img.setPixel(x, y, (int) Math.round(a * 255) << 24 | 0xFFFFFF);
			}
		}
		Identifier id = Identifier.fromNamespaceAndPath("smp", "cars/" + name);
		Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "smp car " + name, img));
		return id;
	}

	private static double soft(final double t) {
		double k = Math.max(0, Math.min(1, t));
		return k * k * (3 - 2 * k);
	}

	/** After the cars, once a frame. */
	static void submit(final SubmitNodeCollector collector, final CameraRenderState cam, final ClientLevel world, final double now) {
		double dt = Double.isNaN(last) ? 0 : Math.max(0, Math.min(0.1, now - last));
		last = now;
		while (!LAID.isEmpty() && now - LAID.peek().born > STAY) {
			LAID.poll();
		}
		while (!OTHERS.isEmpty() && now - OTHERS.peek().born > STAY) {
			OTHERS.poll();
		}
		for (Iterator<Puff> it = AIR.iterator(); it.hasNext(); ) {
			Puff p = it.next();
			if (now - p.born > p.life) {
				it.remove();
				continue;
			}
			double slow = Math.exp(-dt * 1.8);
			p.x += p.vx * dt;
			p.y += p.vy * dt;
			p.z += p.vz * dt;
			p.vx *= slow;
			p.vz *= slow;
			p.away = Math.sqrt((p.x - cam.pos.x) * (p.x - cam.pos.x) + (p.y - cam.pos.y) * (p.y - cam.pos.y) + (p.z - cam.pos.z) * (p.z - cam.pos.z));
		}
		if (marks() == 0 && AIR.isEmpty()) {
			return;
		}
		if (strip == null) {
			strip = texture("skid", 16, 4, (u, v) -> soft((1 - Math.abs(u)) / 0.45));
			puff = texture("smoke", 64, 64, (u, v) -> {
				double r = Math.hypot(u, v), a = Math.atan2(v, u);
				// a lumpy disc: soft to the rim, a few billows in it
				double rim = 0.86 + 0.07 * Math.sin(3 * a + 0.7) + 0.05 * Math.sin(5 * a + 2.1);
				double lumps = 0.86 + 0.14 * Math.sin(u * 6.1 + 1.3) * Math.cos(v * 5.3 - 0.4);
				return soft((rim - r) / 0.75) * lumps;
			});
		}
		// a shader pack picks its program by the type's name: its "eyes" shine, so there it is the plain blended type
		int kind = EntityRenderDispatcher.web263SkipBlobShadows ? SmpRenderTypes.CAR_TRANSLUCENT : SmpRenderTypes.CAR_LIT;
		RenderType flat = SmpRenderTypes.car(kind, 1, strip), round = SmpRenderTypes.car(kind, 0, puff);
		Vector3f ahead = cam.orientation.transform(new Vector3f(0, 0, -1));
		if (marks() > 0) {
			collector.submitCustomGeometry(new PoseStack(), flat, (pose, vc) -> {
				for (Mark m : LAID) {
					strip(m, cam, ahead, now, vc);
				}
				for (Mark m : OTHERS) {
					strip(m, cam, ahead, now, vc);
				}
			});
		}
		if (AIR.isEmpty()) {
			return;
		}
		AIR.sort((a, b) -> Double.compare(b.away, a.away));    // far ones first: they are blended over one another
		Vector3f right = cam.orientation.transform(new Vector3f(1, 0, 0)), up = cam.orientation.transform(new Vector3f(0, 1, 0));
		Puff first = AIR.get(AIR.size() - 1);
		AT.set((int) Math.floor(first.x), (int) Math.floor(first.y + 0.5), (int) Math.floor(first.z));
		float bright = Math.max(0.12f, Lightmap.getBrightness(world.dimensionType(), world.getMaxLocalRawBrightness(AT)));
		collector.submitCustomGeometry(new PoseStack(), round, (pose, vc) -> {
			for (Puff p : AIR) {
				puff(p, cam, ahead, right, up, bright, now, vc);
			}
		});
	}

	private static void strip(final Mark m, final CameraRenderState cam, final Vector3f ahead, final double now, final VertexConsumer vc) {
		double[] a = m.at;
		// at: x0l y0 z0l x0r | x1r y1 z1r x1l | z0r z1l
		float x0l = (float) (a[0] - cam.pos.x), z0l = (float) (a[2] - cam.pos.z), x0r = (float) (a[3] - cam.pos.x), z0r = (float) (a[8] - cam.pos.z);
		float x1r = (float) (a[4] - cam.pos.x), z1r = (float) (a[6] - cam.pos.z), x1l = (float) (a[7] - cam.pos.x), z1l = (float) (a[9] - cam.pos.z);
		float y0 = (float) (a[1] - cam.pos.y), y1 = (float) (a[5] - cam.pos.y);
		double dist = Math.sqrt(x0l * x0l + y0 * y0 + z0l * z0l);
		if (dist > FAR || dist > 3 && x0l * ahead.x + y0 * ahead.y + z0l * ahead.z < 0) {
			return;
		}
		float old = (float) Math.min(1, (STAY - (now - m.born)) / FADE) * (float) Math.min(1, (FAR - dist) / 20);
		float lift = 0.008f + (float) dist * 0.0006f;
		int c0 = Math.round(m.a0 * old * 255) << 24 | m.rgb, c1 = Math.round(m.a1 * old * 255) << 24 | m.rgb;
		boolean seen = (z1l - z0l) * (x0r - x0l) - (x1l - x0l) * (z0r - z0l) > 0;     // wound to be seen from above
		if (seen) {
			at(vc, x0l, y0 + lift, z0l, c0, 0, 0);
			at(vc, x1l, y1 + lift, z1l, c1, 0, 1);
			at(vc, x1r, y1 + lift, z1r, c1, 1, 1);
			at(vc, x0r, y0 + lift, z0r, c0, 1, 0);
		} else {
			at(vc, x0r, y0 + lift, z0r, c0, 1, 0);
			at(vc, x1r, y1 + lift, z1r, c1, 1, 1);
			at(vc, x1l, y1 + lift, z1l, c1, 0, 1);
			at(vc, x0l, y0 + lift, z0l, c0, 0, 0);
		}
	}

	private static void puff(final Puff p, final CameraRenderState cam, final Vector3f ahead, final Vector3f right, final Vector3f up,
			final float bright, final double now, final VertexConsumer vc) {
		float x = (float) (p.x - cam.pos.x), y = (float) (p.y - cam.pos.y), z = (float) (p.z - cam.pos.z);
		if (p.away > FAR || x * ahead.x + y * ahead.y + z * ahead.z < 0) {
			return;
		}
		double age = (now - p.born) / p.life;
		float size = p.size + p.grow * (float) Math.sqrt(age);
		// in quickly, out slowly; thin near the eye
		double a = p.alpha * Math.min(1, age / 0.08) * soft(1 - age) * soft((p.away - 1.5) / 4.5) * Math.min(1, (FAR - p.away) / 20);
		if (a < 0.004) {
			return;
		}
		int c = (int) Math.round(a * 255) << 24 | shade(p.rgb, bright);
		double turn = p.turn + age * 0.6;
		float cos = (float) Math.cos(turn) * size, sin = (float) Math.sin(turn) * size;
		for (int i = 0; i < 4; i++) {
			float u = i == 0 || i == 3 ? -1 : 1, v = i < 2 ? -1 : 1, s = u * cos - v * sin, t = u * sin + v * cos;
			at(vc, x + right.x * s + up.x * t, y + right.y * s + up.y * t, z + right.z * s + up.z * t, c, (u + 1) / 2, (v + 1) / 2);
		}
	}

	private static void at(final VertexConsumer vc, final float x, final float y, final float z, final int color, final float u, final float v) {
		vc.addVertex(x, y, z, color, u, v, OverlayTexture.NO_OVERLAY, 0xF000F0, 0, 1, 0);
	}
}
