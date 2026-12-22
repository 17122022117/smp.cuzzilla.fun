// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;

/**
 * The soft shadow under a car: vanilla's entity shadow (same render type and fading, but drawn whatever the option), but in the shape of the car
 * and on every surface under it, slabs, snow and stairs included. Not drawn under shader packs that cast shadows, like
 * vanilla's (webcraft's web263SkipBlobShadows).
 */
final class SmpCarShadow {
	private static final float EDGE = 0.35f;               // how far it reaches past the body, blocks
	private static final float DEEP = 2.5f;                // no shadow further below the car than this
	private static Identifier texture;
	static int drawn, skipped;                             // last frame: pieces of ground, cars without (the lab)

	private SmpCarShadow() {
	}

	/** A rectangle with soft edges. */
	private static Identifier texture() {
		if (texture == null) {
			int n = 64;
			NativeImage img = new NativeImage(n, n, false);
			for (int y = 0; y < n; y++) {
				for (int x = 0; x < n; x++) {
					double u = Math.min(x + 0.5, n - x - 0.5) / n / 0.16, v = Math.min(y + 0.5, n - y - 0.5) / n / 0.08;
					double k = Math.max(0, Math.min(1, 1 - Math.hypot(Math.max(0, 1 - u), Math.max(0, 1 - v))));
					k = k * k * (3 - 2 * k);
					img.setPixel(x, y, (int) Math.round(k * 255) << 24);
				}
			}
			texture = Identifier.fromNamespaceAndPath("smp", "cars/shadow");
			Minecraft.getInstance().getTextureManager().register(texture, new DynamicTexture(() -> "smp car shadow", img));
		}
		return texture;
	}

	/** A piece of ground in the shadow: its outline (x z pairs, camera-relative), its height, how dark. */
	private record Piece(float[] xz, int n, float y, int alpha) {
	}

	static void submit(final SmpCars.Car c, final SubmitNodeCollector collector, final CameraRenderState cam, final ClientLevel world, final double dist) {
		// always drawn, whatever "Entity Shadows" says (webcraft's fast defaults turn that off; a car without one looks
		// pasted on): supervisor ruling 2026-12-22
		if (EntityRenderDispatcher.web263SkipBlobShadows || dist > 48) {
			skipped++;
			return;
		}
		// fog would tint the dark quad towards the (pale) fog colour: fade it out before the terrain fog starts, so a
		// shadow is never lighter than the ground (vanilla's terrain fog starts at the view distance less a tenth, 4..64)
		double view = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
		double fogStart = view - Math.max(4, Math.min(64, view / 10));
		float fogFade = (float) Math.max(0, Math.min(1, (fogStart - 8 - dist) / 12));
		if (fogFade <= 0) {
			skipped++;
			return;
		}
		SmpCarDef d = c.def;
		// the car's footprint: forward and left on the ground
		Vector3f f = c.rot.transform(new Vector3f(0, 0, 1)), l = c.rot.transform(new Vector3f(1, 0, 0));
		float fl = (float) Math.hypot(f.x, f.z), ll = (float) Math.hypot(l.x, l.z);
		if (fl < 0.3f || ll < 0.3f) {
			return;                                        // on its side or nose: no footprint to speak of
		}
		float fx = f.x / fl, fz = f.z / fl;               // u axis across = the left axis, square to it
		float lx = fz, lz = -fx;
		// the body's box straight down: around its middle as it is turned (a leaning car's shadow stays under it)
		Vector3f mid = c.rot.transform(new Vector3f((d.min[0] + d.max[0]) / 2, (d.min[1] + d.max[1]) / 2, (d.min[2] + d.max[2]) / 2));
		float hx = (d.max[0] - d.min[0]) / 2 * ll + EDGE, hz = (d.max[2] - d.min[2]) / 2 * fl + EDGE;
		float z0 = -hz, z1 = hz, x0 = -hx, x1 = hx;
		float low = Float.MAX_VALUE;                       // the box's lowest corner as it is turned
		for (int i = 0; i < 8; i++) {
			low = Math.min(low, c.rot.transform(new Vector3f((i & 1) == 0 ? d.min[0] : d.max[0], (i & 2) == 0 ? d.min[1] : d.max[1],
				(i & 4) == 0 ? d.min[2] : d.max[2])).y);
		}
		double ox = c.x + mid.x, oz = c.z + mid.z, bottom = c.y + low;
		double[][] corner = new double[4][];
		double ax = 1e9, az = 1e9, bx = -1e9, bz = -1e9;
		for (int i = 0; i < 4; i++) {
			float s = i == 0 || i == 3 ? x0 : x1, t = i < 2 ? z0 : z1;
			corner[i] = new double[] {ox + lx * s + fx * t, oz + lz * s + fz * t};
			ax = Math.min(ax, corner[i][0]);
			az = Math.min(az, corner[i][1]);
			bx = Math.max(bx, corner[i][0]);
			bz = Math.max(bz, corner[i][1]);
		}
		float fade = Math.min(fogFade, (float) Math.min(1, (48 - dist) / 16));
		List<Piece> pieces = new ArrayList<>();
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int bX = (int) Math.floor(ax); bX <= bx; bX++) {
			for (int bZ = (int) Math.floor(az); bZ <= bz; bZ++) {
				for (int bY = (int) Math.floor(bottom + 0.6); bY >= bottom - DEEP - 1; bY--) {
					p.set(bX, bY, bZ);
					var s = world.getBlockState(p);
					if (s.isAir() || s.getRenderShape() == RenderShape.INVISIBLE) {
						continue;
					}
					var shape = s.getShape(world, p);
					if (shape.isEmpty() || s.getCollisionShape(world, p).isEmpty() && !s.is(net.minecraft.world.level.block.Blocks.SNOW)) {
						continue;                          // grass, flowers: the ground below them carries the shadow
					}
					int raw = world.getMaxLocalRawBrightness(p.above());
					for (AABB box : shape.toAabbs()) {
						double top = bY + box.maxY, below = bottom - top;
						if (below > DEEP || below < -0.6 || raw <= 3) {
							continue;
						}
						float dark = 0.75f * fade * (float) Math.min(1, 1 - Math.max(0, below) / DEEP) * Lightmap.getBrightness(world.dimensionType(), raw);
						float[] poly = new float[32];
						int n = clip(corner, bX + box.minX, bZ + box.minZ, bX + box.maxX, bZ + box.maxZ, cam, poly);
						if (n >= 3 && dark > 0.01f) {
							// a hair above the ground, more further off (depth precision), or it fights the block's face
							float lift = 0.004f + (float) dist * 0.0005f;
							pieces.add(new Piece(poly, n, (float) (top + lift - cam.pos.y), Math.round(Math.min(1, dark) * 255)));
						}
					}
					if (s.isCollisionShapeFullBlock(world, p)) {
						break;
					}
				}
			}
		}
		drawn += pieces.size();
		if (pieces.isEmpty()) {
			return;
		}
		float rx = (float) (ox - cam.pos.x), rz = (float) (oz - cam.pos.z);
		collector.submitCustomGeometry(new PoseStack(), RenderTypes.entityShadow(texture()), (pose, vc) -> {
			for (Piece q : pieces) {
				for (int i = 1; i + 1 < q.n; i += 2) {        // a fan of quads: 0 i i+1 i+2
					corner(vc, q, 0, rx, rz, lx, lz, fx, fz, x0, x1, z0, z1);
					corner(vc, q, i, rx, rz, lx, lz, fx, fz, x0, x1, z0, z1);
					corner(vc, q, i + 1, rx, rz, lx, lz, fx, fz, x0, x1, z0, z1);
					corner(vc, q, Math.min(i + 2, q.n - 1), rx, rz, lx, lz, fx, fz, x0, x1, z0, z1);
				}
			}
		});
	}

	private static void corner(final VertexConsumer vc, final Piece q, final int i, final float rx, final float rz, final float lx, final float lz,
			final float fx, final float fz, final float x0, final float x1, final float z0, final float z1) {
		float x = q.xz[i * 2], z = q.xz[i * 2 + 1], dx = x - rx, dz = z - rz;
		float u = (dx * lx + dz * lz - x0) / (x1 - x0), v = (dx * fx + dz * fz - z0) / (z1 - z0);
		vc.addVertex(x, q.y, z, q.alpha << 24 | 0xFFFFFF, Math.max(0.01f, Math.min(0.99f, u)), Math.max(0.01f, Math.min(0.99f, v)),
			OverlayTexture.NO_OVERLAY, 0xF000F0, 0, 1, 0);
	}

	/** The footprint cut to a block's top face; wound to be seen from above. */
	private static int clip(final double[][] foot, final double ax, final double az, final double bx, final double bz, final CameraRenderState cam, final float[] out) {
		List<double[]> poly = new ArrayList<>(List.of(foot));
		for (int side = 0; side < 4 && !poly.isEmpty(); side++) {
			int k = side >> 1;
			double at = side == 0 ? ax : side == 1 ? bx : side == 2 ? az : bz, sign = (side & 1) == 0 ? 1 : -1;
			List<double[]> next = new ArrayList<>();
			for (int i = 0; i < poly.size(); i++) {
				double[] a = poly.get(i), b = poly.get((i + 1) % poly.size());
				double da = (a[k] - at) * sign, db = (b[k] - at) * sign;
				if (da >= 0) {
					next.add(a);
				}
				if (da >= 0 != db >= 0) {
					double t = da / (da - db);
					next.add(new double[] {a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t});
				}
			}
			poly = next;
		}
		int n = Math.min(poly.size(), out.length / 2);
		double area = 0;
		for (int i = 0; i < n; i++) {
			double[] a = poly.get(i), b = poly.get((i + 1) % n);
			area += a[0] * b[1] - b[0] * a[1];
		}
		for (int i = 0; i < n; i++) {
			double[] a = poly.get(area > 0 ? n - 1 - i : i);
			out[i * 2] = (float) (a[0] - cam.pos.x);
			out[i * 2 + 1] = (float) (a[1] - cam.pos.z);
		}
		return n;
	}
}
