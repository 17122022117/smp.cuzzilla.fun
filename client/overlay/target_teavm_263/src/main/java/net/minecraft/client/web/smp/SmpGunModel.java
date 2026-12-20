package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * A Bedrock geometry model (TaCZ gun pack), drawn as custom geometry. Guns (docs/GUNS-PLAN.md).
 *
 * Same space as TaCZ's own loader so its animations and view bones line up exactly: vanilla ModelPart style (y down,
 * a root bone sits at (px, 24 - py, pz) pixels, a child at its pivot minus the parent's with y flipped), rest
 * rotations in radians as written, rendered under translate(0, 1.5, 0) + 180° around Z. Per-face UVs come from the
 * opposite-named face on x and y (TaCZ's FaceUVsItem: east draws "west", up draws "down"), corners in TaCZ's order.
 * Cube vertices are baked once (pixels → blocks, cube rotation applied); a frame only multiplies matrices.
 */
final class SmpGunModel {
	static final class Bone {
		final String name;
		final Bone parent;
		final List<Bone> children = new ArrayList<>();
		final float x, y, z;              // position relative to the parent, pixels (TaCZ BedrockPart.x/y/z)
		final float xRot, yRot, zRot;     // rest rotation, radians
		float[] quads = new float[0];     // per vertex: x y z u v nx ny nz (bone-local, blocks); 4 vertices per quad
		// this frame's animation (TaCZ: offset = translation, extra = additionalQuaternion as euler, scale)
		float ox, oy, oz, ex, ey, ez, sx = 1, sy = 1, sz = 1;
		boolean hidden;
		final boolean glow;               // TaCZ: "..._illuminated" bones (and what hangs on them) are full bright

		Bone(final String name, final Bone parent, final float x, final float y, final float z, final float xRot,
				final float yRot, final float zRot) {
			this.name = name;
			this.parent = parent;
			this.x = x;
			this.y = y;
			this.z = z;
			this.xRot = xRot;
			this.yRot = yRot;
			this.zRot = zRot;
			this.glow = name.endsWith("_illuminated") || parent != null && parent.glow;
		}

		void resetAnim() {
			ox = oy = oz = ex = ey = ez = 0;
			sx = sy = sz = 1;
		}

		/** TaCZ BedrockPart.translateAndRotateAndScale. */
		void apply(final PoseStack ps) {
			ps.translate(ox, oy, oz);
			ps.translate(x / 16f, y / 16f, z / 16f);
			if (zRot != 0) {
				ps.rotate(new Quaternionf().rotationZ(zRot));
			}
			if (yRot != 0) {
				ps.rotate(new Quaternionf().rotationY(yRot));
			}
			if (xRot != 0) {
				ps.rotate(new Quaternionf().rotationX(xRot));
			}
			if (ex != 0 || ey != 0 || ez != 0) {
				ps.rotate(new Quaternionf().rotationZYX(ez, ey, ex)); // MathUtil.toQuaternion(pitch=x, yaw=y, roll=z)
			}
			if (sx != 1 || sy != 1 || sz != 1) {
				ps.scale(sx, sy, sz);
			}
		}
	}

	final int texW, texH;
	final List<Bone> roots = new ArrayList<>();
	private java.util.Set<String> skipCubes = java.util.Set.of();
	final Map<String, Bone> bones = new HashMap<>();

	private SmpGunModel(final int texW, final int texH) {
		this.texW = texW;
		this.texH = texH;
	}

	static SmpGunModel parse(final JsonObject root) {
		return parse(root, java.util.Set.of());
	}

	/** ..., leaving out single cubes ("bone#index", client/guns.json optic_hide_bones: the C79's eyepiece slats). */
	static SmpGunModel parse(final JsonObject root, final java.util.Set<String> skipCubes) {
		JsonObject geo = root.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject();
		JsonObject desc = geo.getAsJsonObject("description");
		SmpGunModel m = new SmpGunModel(desc.get("texture_width").getAsInt(), desc.get("texture_height").getAsInt());
		m.skipCubes = skipCubes;
		Map<String, JsonObject> byName = new HashMap<>();
		List<String> order = new ArrayList<>();
		for (JsonElement e : geo.getAsJsonArray("bones")) {
			JsonObject b = e.getAsJsonObject();
			byName.put(b.get("name").getAsString(), b);
			order.add(b.get("name").getAsString());
		}
		for (String name : order) {    // parents may come after their children
			m.bone(name, byName);
		}
		return m;
	}

	private Bone bone(final String name, final Map<String, JsonObject> byName) {
		Bone have = bones.get(name);
		if (have != null) {
			return have;
		}
		JsonObject b = byName.get(name);
		JsonObject pj = b.has("parent") ? byName.get(b.get("parent").getAsString()) : null;
		Bone parent = pj != null ? bone(b.get("parent").getAsString(), byName) : null;
		float[] p = vec(b, "pivot");
		float[] r = vec(b, "rotation");
		float x, y, z;
		if (pj != null) {
			float[] pp = vec(pj, "pivot");
			x = p[0] - pp[0];
			y = pp[1] - p[1];
			z = p[2] - pp[2];
		} else {
			x = p[0];
			y = 24 - p[1];
			z = p[2];
		}
		Bone bone = new Bone(name, parent, x, y, z, rad(r[0]), rad(r[1]), rad(r[2]));
		bones.put(name, bone);
		if (parent == null) {
			roots.add(bone);
		} else {
			parent.children.add(bone);
		}
		if (b.has("cubes")) {
			List<float[]> verts = new ArrayList<>();
			int index = 0;
			for (JsonElement c : b.getAsJsonArray("cubes")) {
				if (!skipCubes.contains(name + "#" + index++)) {
					cube(p, c.getAsJsonObject(), verts);
				}
			}
			float[] flat = new float[verts.size() * 8];
			for (int i = 0; i < verts.size(); i++) {
				System.arraycopy(verts.get(i), 0, flat, i * 8, 8);
			}
			bone.quads = flat;
		}
		return bone;
	}

	private static float rad(final float deg) {
		return (float) (deg * Math.PI / 180.0);
	}

	private static float[] vec(final JsonObject o, final String key) {
		if (o == null || !o.has(key)) {
			return new float[3];
		}
		JsonArray a = o.getAsJsonArray(key);
		return new float[] {a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()};
	}

	/** TaCZ BedrockModel cube conversion + BedrockCubePerFace. */
	private void cube(final float[] bonePivot, final JsonObject c, final List<float[]> out) {
		JsonObject uv = c.has("uv") && c.get("uv").isJsonObject() ? c.getAsJsonObject("uv") : null;
		if (uv == null) {
			return; // box UV doesn't occur in the roster (checked in the spike)
		}
		float[] o = vec(c, "origin");
		float[] s = vec(c, "size");
		float d = c.has("inflate") ? c.get("inflate").getAsFloat() : 0;
		float x, y, z;
		Matrix4f tf = null;
		if (c.has("rotation")) {
			float[] cp = vec(c, "pivot");
			float[] cr = vec(c, "rotation");
			x = o[0] - cp[0];
			y = cp[1] - o[1] - s[1];
			z = o[2] - cp[2];
			tf = new Matrix4f().translation(cp[0] - bonePivot[0], bonePivot[1] - cp[1], cp[2] - bonePivot[2])
					.rotateZ(rad(cr[2])).rotateY(rad(cr[1])).rotateX(rad(cr[0]));
		} else {
			x = o[0] - bonePivot[0];
			y = bonePivot[1] - o[1] - s[1];
			z = o[2] - bonePivot[2];
		}
		float x1 = x + s[0] + d, y1 = y + s[1] + d, z1 = z + s[2] + d;
		x -= d;
		y -= d;
		z -= d;
		float[] v1 = {x, y, z}, v2 = {x1, y, z}, v3 = {x1, y1, z}, v4 = {x, y1, z};
		float[] v5 = {x, y, z1}, v6 = {x1, y, z1}, v7 = {x1, y1, z1}, v8 = {x, y1, z1};
		quad(out, uv, "up", tf, new float[][] {v6, v5, v1, v2}, 0, -1, 0);        // DOWN draws "up"
		quad(out, uv, "down", tf, new float[][] {v3, v4, v8, v7}, 0, 1, 0);       // UP draws "down"
		quad(out, uv, "east", tf, new float[][] {v1, v5, v8, v4}, -1, 0, 0);      // WEST draws "east"
		quad(out, uv, "north", tf, new float[][] {v2, v1, v4, v3}, 0, 0, -1);     // NORTH
		quad(out, uv, "west", tf, new float[][] {v6, v2, v3, v7}, 1, 0, 0);       // EAST draws "west"
		quad(out, uv, "south", tf, new float[][] {v5, v6, v7, v8}, 0, 0, 1);      // SOUTH
	}

	private void quad(final List<float[]> out, final JsonObject uvs, final String face, final Matrix4f tf,
			final float[][] corners, final float nx, final float ny, final float nz) {
		if (!uvs.has(face)) {
			return;
		}
		JsonObject f = uvs.getAsJsonObject(face);
		JsonArray uv = f.getAsJsonArray("uv");
		JsonArray size = f.has("uv_size") ? f.getAsJsonArray("uv_size") : null;
		float u1 = uv.get(0).getAsFloat(), v1 = uv.get(1).getAsFloat();
		float u2 = u1 + (size != null ? size.get(0).getAsFloat() : 0), v2 = v1 + (size != null ? size.get(1).getAsFloat() : 0);
		float[][] tex = {{u2, v1}, {u1, v1}, {u1, v2}, {u2, v2}};   // BedrockPolygon.remap order
		Vector3f n = new Vector3f(nx, ny, nz);
		if (tf != null) {
			tf.transformDirection(n);
		}
		for (int i = 0; i < 4; i++) {
			Vector3f p = new Vector3f(corners[i][0], corners[i][1], corners[i][2]);
			if (tf != null) {
				tf.transformPosition(p);
			}
			out.add(new float[] {p.x / 16f, p.y / 16f, p.z / 16f, tex[i][0] / texW, tex[i][1] / texH, n.x, n.y, n.z});
		}
	}

	/** One bone's pose at submit time (relative to the submit pose) and its baked vertices. */
	record Part(org.joml.Matrix4f pose, org.joml.Matrix3f normal, float[] quads, boolean glow) {
		Part(final org.joml.Matrix4f pose, final org.joml.Matrix3f normal, final float[] quads) {
			this(pose, normal, quads, false);
		}
	}

	/**
	 * The model as posed right now, frozen: the geometry callbacks run later in the frame, after other submits (another
	 * player's gun of the same type, the first-person animation) have moved the shared bones.
	 */
	java.util.List<Part> snapshot() {
		java.util.List<Part> out = new ArrayList<>();
		PoseStack ps = new PoseStack();
		for (Bone b : roots) {
			snapshot(b, ps, out);
		}
		return out;
	}

	/** One bone with its children (hidden ones left out), wherever it hangs, hidden parents or not. */
	java.util.List<Part> snapshotUnder(final Bone b) {
		java.util.List<Part> out = new ArrayList<>();
		PoseStack ps = new PoseStack();
		List<Bone> path = path(b.name);
		boneTransform(path.subList(0, path.size() - 1), ps);
		snapshot(b, ps, out);
		return out;
	}

	/** Only the bones `take` accepts (each by its own name, not via a parent group), whatever is hidden: e.g. an
	 *  optic's eyepiece discs (the 8x's "oculars" group also holds its piggyback sight's lens). */
	java.util.List<Part> snapshotOnly(final java.util.function.Predicate<Bone> take) {
		return snapshotOnly(take, false);
	}

	/** ..., or with `withChildren` every bone under an accepted one too (an eyepiece ring's segments). */
	java.util.List<Part> snapshotOnly(final java.util.function.Predicate<Bone> take, final boolean withChildren) {
		java.util.List<Part> out = new ArrayList<>();
		PoseStack ps = new PoseStack();
		for (Bone b : roots) {
			snapshotOnly(b, ps, out, take, false, withChildren);
		}
		return out;
	}

	private static void snapshotOnly(final Bone b, final PoseStack ps, final java.util.List<Part> out,
			final java.util.function.Predicate<Bone> take, final boolean under, final boolean withChildren) {
		boolean in = (withChildren && under) || take.test(b);
		ps.pushPose();
		b.apply(ps);
		if (in && b.quads.length > 0) {
			out.add(new Part(new org.joml.Matrix4f(ps.last().pose()), new org.joml.Matrix3f(ps.last().normal()), b.quads, b.glow));
		}
		for (Bone c : b.children) {
			snapshotOnly(c, ps, out, take, in, withChildren);
		}
		ps.popPose();
	}

	private static void snapshot(final Bone b, final PoseStack ps, final java.util.List<Part> out) {
		if (b.hidden) {
			return;
		}
		ps.pushPose();
		b.apply(ps);
		if (b.quads.length > 0) {
			out.add(new Part(new org.joml.Matrix4f(ps.last().pose()), new org.joml.Matrix3f(ps.last().normal()), b.quads, b.glow));
		}
		for (Bone c : b.children) {
			snapshot(c, ps, out);
		}
		ps.popPose();
	}

	/** Emit a snapshot under the submit-time pose. */
	static void draw(final java.util.List<Part> parts, final PoseStack.Pose base, final VertexConsumer vc, final int light,
			final int overlay) {
		draw(parts, base, vc, light, overlay, -1);
	}

	/** The same, tinted (ARGB multiplier: e.g. an eyepiece as dark glass). */
	static void draw(final java.util.List<Part> parts, final PoseStack.Pose base, final VertexConsumer vc, final int light,
			final int overlay, final int argb) {
		PoseStack.Pose pose = new PoseStack().last();
		for (Part p : parts) {
			pose.pose().set(base.pose()).mul(p.pose());
			pose.normal().set(base.normal()).mul(p.normal());
			float[] q = p.quads();
			for (int i = 0; i < q.length; i += 8) {
				VertexConsumer v = vc.addVertex(pose, q[i], q[i + 1], q[i + 2]).setColor(argb).setUv(q[i + 3], q[i + 4]).setOverlay(overlay);
				if (p.glow()) {                // unshaded: straight up is full light in every dimension
					v.setLight(0xF000F0).setNormal(0, 1, 0);
				} else {
					v.setLight(light).setNormal(pose, q[i + 5], q[i + 6], q[i + 7]);
				}
			}
		}
	}

	/** Draw every visible bone (with this frame's animation) into one vertex consumer. The caller has set up TaCZ's
	 *  root space (translate(0, 1.5, 0), 180° around Z, the view positioning). */
	void draw(final PoseStack ps, final VertexConsumer vc, final int light, final int overlay) {
		for (Bone b : roots) {
			draw(b, ps, vc, light, overlay);
		}
	}

	private static void draw(final Bone b, final PoseStack ps, final VertexConsumer vc, final int light, final int overlay) {
		if (b.hidden) {
			return;
		}
		ps.pushPose();
		b.apply(ps);
		PoseStack.Pose pose = ps.last();
		float[] q = b.quads;
		for (int i = 0; i < q.length; i += 8) {
			vc.addVertex(pose, q[i], q[i + 1], q[i + 2]).setColor(-1).setUv(q[i + 3], q[i + 4]).setOverlay(overlay)
					.setLight(light).setNormal(pose, q[i + 5], q[i + 6], q[i + 7]);
		}
		for (Bone c : b.children) {
			draw(c, ps, vc, light, overlay);
		}
		ps.popPose();
	}

	/** Root → bone, or null when the model has no such bone. */
	List<Bone> path(final String name) {
		Bone t = bones.get(name);
		if (t == null) {
			return null;
		}
		List<Bone> path = new ArrayList<>();
		for (Bone b = t; b != null; b = b.parent) {
			path.add(0, b);
		}
		return path;
	}

	/** TaCZ getPositioningNodeInverse: the matrix that puts a view bone (idle_view / iron_view) at the camera. Rest
	 *  pose only, as in TaCZ (the animations move the gun, not the camera's anchor). */
	static Matrix4f viewInverse(final List<Bone> path) {
		Matrix4f m = new Matrix4f();
		if (path == null) {
			return m;
		}
		for (int i = path.size() - 1; i >= 0; i--) {
			Bone b = path.get(i);
			m.rotateX(-b.xRot).rotateY(-b.yRot).rotateZ(-b.zRot);
			if (b.parent != null) {
				m.translate(-b.x / 16f, -b.y / 16f, -b.z / 16f);
			} else {
				m.translate(-b.x / 16f, 1.5f - b.y / 16f, -b.z / 16f);
			}
		}
		return m;
	}

	/** Where a bone is (root → bone, animation included) under the current pose: muzzle_pos, lefthand_pos, ... */
	void boneTransform(final List<Bone> path, final PoseStack ps) {
		for (Bone b : path) {
			b.apply(ps);
		}
	}
}
