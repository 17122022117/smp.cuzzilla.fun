// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * What a car's lamps throw out: flares (IV: a disc facing the camera, seen from in front of the lamp), beams (IV: a cone
 * of light), and real light on the road and the walls: invisible light blocks in this client's copy of the world only, the
 * way the server's dynamic lights do it (DynamicLights), a few blocks ahead of the headlamps, moved along with the car.
 */
final class SmpCarGlow {
	private static final int SEGMENTS = 20;
	private static final int LIT_CARS = 6;                // light blocks for the nearest ones only: moving light costs relighting
	private static final double LIGHT_RANGE = 96, MOVE = 1.25, EVERY_MS = 40;

	// ---------------------------------------------------------------------------------------------- flares and beams
	private record Flare(float x, float y, float z, float w, float h, float dx, float dy, float dz, int color) {
	}

	private record Beam(Vector3f from, Vector3f dir, float r0, float r1, float len, int color) {
	}

	void submit(final SmpCars.Car c, final SubmitNodeCollector collector, final CameraRenderState cam, final ClientLevel world, final double dist) {
		List<Flare> flares = new ArrayList<>();
		List<Beam> beams = new ArrayList<>();
		// day washes lamps out: flares stay, weaker; a beam needs the dark
		float day = brightness(world, c) / 15f;
		float far = (float) Math.max(0, Math.min(1, (160 - dist) / 40));
		for (SmpCarScene.Item it : c.scene.items) {
			SmpCarDef.Light l = it.obj.light;
			if (l == null || it.light < 0.02f || far == 0) {
				continue;
			}
			Matrix4f m = new Matrix4f(c.base).mul(it.m);
			for (SmpCarDef.Component k : l.comps) {
				Vector3f at = m.transformPosition(new Vector3f(k.pos[0], k.pos[1], k.pos[2]));
				Vector3f axis = m.transformDirection(new Vector3f(k.axis[0], k.axis[1], k.axis[2])).normalize();
				float away = Math.max(0.01f, at.length());
				float facing = -axis.dot(at) / away;                    // the eye is at 0 0 0
				if (k.flareW > 0.05f && facing > 0) {
					float level = Math.min(1, it.light) * Math.min(1, facing * 1.4f) * (1 - 0.6f * day) * far;
					// drawn a little nearer the eye, same size on screen: a disc through the lamp would be cut by the body
					float near = Math.min(away * 0.4f, Math.max(k.flareW, k.flareH) * 0.6f + 0.05f), s = (away - near) / away;
					flares.add(new Flare(at.x * s, at.y * s, at.z * s, k.flareW * s, k.flareH * s, 0, 0, 0, SmpCars.argb(level * 0.85f, it.rgb)));
				}
				if (k.beamL > 0 && k.beamD > 0) {
					// short, wide cones are the glow right on the lamp; long ones light the air ahead
					float level = Math.min(1, it.light) * far * (k.beamL <= 3 ? 0.35f * (1 - 0.6f * day) : 0.10f * (float) Math.pow(1 - day, 1.5));
					if (level > 0.004f) {
						beams.add(new Beam(at, axis, k.beamL <= 3 ? 0.06f : 0.1f, k.beamD / 2, k.beamL, SmpCars.argb(level, it.rgb)));
					}
				}
			}
		}
		if (flares.isEmpty() && beams.isEmpty()) {
			return;
		}
		Vector3f right = cam.orientation.transform(new Vector3f(1, 0, 0)), up = cam.orientation.transform(new Vector3f(0, 1, 0));
		collector.submitCustomGeometry(new PoseStack(), SmpRenderTypes.car(SmpRenderTypes.CAR_GLOW, 0, SmpCarPack.white()), (pose, vc) -> {
			for (Beam b : beams) {
				beam(b, vc);
			}
			for (Flare f : flares) {
				flare(f, right, up, vc);
			}
		});
	}

	private static final float[] RING = {0, 0.12f, 0.3f, 0.6f, 1}, GLOW = {1, 0.75f, 0.32f, 0.08f, 0};

	/** A soft disc: rings from full in the middle to nothing at the rim. */
	private static void flare(final Flare f, final Vector3f right, final Vector3f up, final VertexConsumer vc) {
		for (int r = 0; r < RING.length - 1; r++) {
			for (int i = 0; i < SEGMENTS; i++) {
				disc(f, right, up, vc, i, r);
				disc(f, right, up, vc, i + 1, r);
				disc(f, right, up, vc, i + 1, r + 1);
				disc(f, right, up, vc, i, r + 1);
			}
		}
	}

	private static void disc(final Flare f, final Vector3f right, final Vector3f up, final VertexConsumer vc, final int i, final int r) {
		double a = Math.PI * 2 * i / SEGMENTS;
		float u = (float) Math.cos(a) * RING[r] * f.w / 2, v = (float) Math.sin(a) * RING[r] * f.h / 2;
		vertex(vc, f.x + right.x * u + up.x * v, f.y + right.y * u + up.y * v, f.z + right.z * u + up.z * v, fade(f.color, GLOW[r]));
	}

	private static final float[] ALONG = {0, 0.06f, 0.18f, 0.4f, 0.7f, 1}, DIM = {1, 0.7f, 0.42f, 0.2f, 0.07f, 0};

	/** A cone of light: strongest at the lamp, gone at its end, soft at the edges (thin where the side is seen edge-on). */
	private static void beam(final Beam b, final VertexConsumer vc) {
		Vector3f side = Math.abs(b.dir.y) < 0.9f ? new Vector3f(b.dir).cross(0, 1, 0).normalize() : new Vector3f(1, 0, 0);
		Vector3f top = new Vector3f(side).cross(b.dir).normalize();
		for (int r = 0; r < ALONG.length - 1; r++) {
			for (int i = 0; i < SEGMENTS; i++) {
				cone(b, side, top, vc, i, r);
				cone(b, side, top, vc, i + 1, r);
				cone(b, side, top, vc, i + 1, r + 1);
				cone(b, side, top, vc, i, r + 1);
			}
		}
	}

	private static void cone(final Beam b, final Vector3f side, final Vector3f top, final VertexConsumer vc, final int i, final int r) {
		double a = Math.PI * 2 * i / SEGMENTS;
		float u = (float) Math.cos(a), v = (float) Math.sin(a), d = ALONG[r] * b.len, w = b.r0 + (b.r1 - b.r0) * ALONG[r];
		float nx = side.x * u + top.x * v, ny = side.y * u + top.y * v, nz = side.z * u + top.z * v;
		float x = b.from.x + b.dir.x * d + nx * w, y = b.from.y + b.dir.y * d + ny * w, z = b.from.z + b.dir.z * d + nz * w;
		float slope = (b.r1 - b.r0) / b.len, k = 1 / (float) Math.sqrt(1 + slope * slope);
		float cx = (nx - b.dir.x * slope) * k, cy = (ny - b.dir.y * slope) * k, cz = (nz - b.dir.z * slope) * k;
		float edge = Math.abs(cx * x + cy * y + cz * z) / Math.max(0.01f, (float) Math.sqrt(x * x + y * y + z * z));
		vertex(vc, x, y, z, fade(b.color, DIM[r] * Math.min(1, edge * edge * 2.5f)));
	}

	private static int fade(final int color, final float k) {
		return Math.round((color >>> 24) * k) << 24 | color & 0xFFFFFF;
	}

	private static void vertex(final VertexConsumer vc, final float x, final float y, final float z, final int color) {
		vc.addVertex(x, y, z, color, 0.5f, 0.5f, OverlayTexture.NO_OVERLAY, 0xF000F0, 0, 1, 0);
	}

	private static int brightness(final ClientLevel world, final SmpCars.Car c) {
		return world.getMaxLocalRawBrightness(BlockPos.containing(c.x, c.y + 1.2, c.z));
	}

	// ------------------------------------------------------------------------------------------------- light blocks
	/** One light of ours in the world: the block it replaced (air) and what we put there. */
	private static final class Spot {
		BlockPos at;
		BlockState was, ours;
		double x, y, z;
	}

	private final Spot[] spots = new Spot[4];             // near, middle, far ahead; behind

	/** The lab: where this car's light blocks are, "x y z level" each. */
	String spots() {
		StringBuilder b = new StringBuilder("[");
		for (Spot p : spots) {
			if (p != null && p.ours != null) {
				b.append(b.length() > 1 ? "," : "").append('[').append(p.at.getX()).append(',').append(p.at.getY()).append(',')
					.append(p.at.getZ()).append(',').append(p.ours.getValue(LightBlock.LEVEL)).append(']');
			}
		}
		return b.append(']').toString();
	}
	private double last;
	private boolean any;
	// the car's own motion, measured frame to frame (smoothed): the light goes where the car will be
	private double px = Double.NaN, pz, pyaw, pt, vx, vz, wy;
	private double leadX, leadZ;
	static int blocks;                                    // in the world now, for the lab

	/** The nearest cars with their lamps on light the road. */
	void blocks(final SmpCars.Car c, final ClientLevel world, final double dist) {
		float front = 0, back = 0, backWhite = 0;
		for (SmpCarScene.Item it : c.scene.items) {
			if (it.obj.light == null || it.light < 0.3f) {
				continue;
			}
			for (SmpCarDef.Component k : it.obj.light.comps) {
				if (k.beamL >= 3 && k.axis[2] > 0.5f) {
					front = Math.max(front, Math.min(1, it.light));
				} else if (k.dynamic && k.axis[2] < -0.5f) {
					back = Math.max(back, Math.min(1, it.light));
					float[] rgb = it.obj.light.rgb;
					if (rgb != null && Math.min(rgb[0], Math.min(rgb[1], rgb[2])) > 0.6f) {
						backWhite = Math.max(backWhite, Math.min(1, it.light));     // a reversing lamp
					}
				}
			}
		}
		if (front == 0 && back == 0 || dist > LIGHT_RANGE || !nearest(c, dist)) {
			if (any) {
				clear(world);
			}
			return;
		}
		double t = SmpCars.now();
		Vector3f fwd = c.rot.transform(new Vector3f(0, 0, 1));
		double yaw = Math.atan2(fwd.x, fwd.z);
		if (!Double.isNaN(px) && t > pt) {
			double dt = (t - pt) / 1000, k = Math.min(1, dt / 0.15);
			vx += ((c.x - px) / dt - vx) * k;
			vz += ((c.z - pz) / dt - vz) * k;
			wy += (Mth.wrapDegrees(Math.toDegrees(yaw - pyaw)) / dt - wy) * k;
		}
		px = c.x;
		pz = c.z;
		pyaw = yaw;
		pt = t;
		// moved by distance, not by the clock: a spot moves once the car has gone MOVE blocks (put); at most every
		// EVERY_MS, which bounds the relighting. Placed half a step ahead of the car, so the light is never behind it.
		if (t - last < EVERY_MS) {
			return;
		}
		last = t;
		double speed = Math.hypot(vx, vz), lead = speed > 0.5 ? Math.min(0.25, MOVE / 2 / speed) : 0;
		leadX = vx * lead;
		leadZ = vz * lead;
		org.joml.Quaternionf turn = new org.joml.Quaternionf().rotateY((float) Math.toRadians(wy * lead)).mul(c.rot);
		float lamp = 0.5f;
		Vector3f nose = turn.transform(new Vector3f(0, lamp, c.def.max[2] + 0.3f)), tail = turn.transform(new Vector3f(0, lamp, c.def.min[2] - 0.4f));
		Vector3f ahead = turn.transform(new Vector3f(0, -0.03f, 1)).normalize(), behind = turn.transform(new Vector3f(0, -0.03f, -1)).normalize();
		double free = front == 0 ? 0 : reach(world, c, nose, ahead, 22);
		put(world, 0, front > 0, c, nose, ahead, Math.min(3, free), Math.round(13 * front));
		put(world, 1, free > 6, c, nose, ahead, Math.min(11, free), Math.round(15 * front));
		put(world, 2, free > 15, c, nose, ahead, Math.min(20, free), Math.round(14 * front));
		// block light has no colour: a red lamp only lights the road a little (5), a white reversing lamp more (9)
		put(world, 3, back > 0, c, tail, behind, back > 0 ? reach(world, c, tail, behind, 1.5) : 0,
			Math.max(Math.round(5 * back), Math.round(9 * backWhite)));
	}

	private static boolean nearest(final SmpCars.Car me, final double dist) {
		int nearer = 0;
		var eye = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainCamera().position();
		for (SmpCars.Car o : SmpCars.all()) {
			if (o != me && o.glow.any && eye.distanceTo(new Vec3(o.x, o.y, o.z)) < dist) {
				nearer++;
			}
		}
		return nearer < LIT_CARS;
	}

	/** How far the light gets before it hits something, a little short of it. */
	private double reach(final ClientLevel world, final SmpCars.Car c, final Vector3f from, final Vector3f dir, final double max) {
		Vec3 a = new Vec3(c.x + leadX + from.x, c.y + from.y, c.z + leadZ + from.z), b = a.add(dir.x * max, dir.y * max, dir.z * max);
		HitResult hit = world.clip(new ClipContext(a, b, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
		return hit.getType() == HitResult.Type.MISS ? max : Math.max(0, hit.getLocation().distanceTo(a) - 0.6);
	}

	private void put(final ClientLevel world, final int i, final boolean on, final SmpCars.Car c, final Vector3f from, final Vector3f dir, final double d, final int level) {
		if (!on || level <= 0) {
			drop(world, i);
			return;
		}
		double x = c.x + leadX + from.x + dir.x * d, y = c.y + from.y + dir.y * d, z = c.z + leadZ + from.z + dir.z * d;
		Spot s = spots[i];
		if (s != null && s.ours.getValue(LightBlock.LEVEL) == level && world.getBlockState(s.at) == s.ours
			&& Math.abs(x - s.x) + Math.abs(y - s.y) + Math.abs(z - s.z) < MOVE) {
			return;                                      // near enough: every move relights the blocks around
		}
		BlockPos at = BlockPos.containing(x, y, z);
		for (int up = 0; up < 3; up++, at = at.above()) {
			if (s != null && at.equals(s.at)) {
				break;
			}
			if (world.getBlockState(at).isAir()) {
				break;
			}
		}
		if (s != null && at.equals(s.at) && s.ours.getValue(LightBlock.LEVEL) == level && world.getBlockState(at) == s.ours) {
			s.x = x;
			s.y = y;
			s.z = z;
			return;
		}
		if (s != null && at.equals(s.at)) {
			drop(world, i);
		}
		BlockState was = world.getBlockState(at);
		if (!was.isAir()) {                              // inside something (or somebody else's light): none here
			drop(world, i);
			return;
		}
		Spot n = new Spot();
		n.at = at;
		n.was = was;
		n.ours = Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, level).setValue(LightBlock.WATERLOGGED, false);
		n.x = x;
		n.y = y;
		n.z = z;
		world.setBlock(at, n.ours, 19);                  // the new one first: never a dark frame between
		blocks++;
		drop(world, i);
		spots[i] = n;
		any = true;
	}

	/** Our block goes back to what it was, unless the server has put something else there since. */
	private void drop(final ClientLevel world, final int i) {
		Spot s = spots[i];
		if (s == null) {
			return;
		}
		spots[i] = null;
		blocks--;
		if (world != null && world.getBlockState(s.at) == s.ours) {
			world.setBlock(s.at, s.was, 19);
		}
	}

	void clear(final ClientLevel world) {
		for (int i = 0; i < spots.length; i++) {
			drop(world, i);
		}
		any = false;
	}
}
