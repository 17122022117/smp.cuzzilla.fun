// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream. Plain Java (no Minecraft classes):
// unit-tested by client/test/carlab.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joml.Matrix4f;

/** One car of the private car pack: car.json and its binary meshes, parsed (CARS-PLAN § Pack). */
final class SmpCarDef {
	static final int SOLID = 0, TRANSLUCENT = 1, WINDOW = 2;

	/** An object's triangles, stored layer by layer: layer k (a decal) is drawn with polygon offset k. */
	static final class Mesh {
		float[] pos, uv, n;        // per vertex; uv already top-down (v = 1 - OBJ v)
		char[] quad;               // 4 vertex indices per quad; a lone triangle repeats its last corner
		int[] layers;              // quads per layer
		char[] tri;                // the triangles as stored (3 vertex indices each), for the masked copies
		int[] triLayers;           // triangles per layer

		/**
		 * The same mesh drawing only the triangles whose bit is set (§ Pack "Drawn-triangle masks": bit k = triangle k,
		 * least significant first): what the texture shows at full size, so no mip level can bring the rest back.
		 */
		/**
		 * The lab's planted z-fight (the flicker test's positive control): the same faces, each quad drawn from its next
		 * corner, so the GPU splits it along the other diagonal and the two copies' depths round differently.
		 */
		Mesh twisted() {
			Mesh m = new Mesh();
			m.pos = pos;
			m.uv = uv;
			m.n = n;
			m.layers = layers;
			m.tri = tri;
			m.triLayers = triLayers;
			m.quad = new char[quad.length];
			for (int q = 0; q < quad.length; q += 4) {      // each quad from its next corner: split along the other diagonal
				m.quad[q] = quad[q + 1];
				m.quad[q + 1] = quad[q + 2];
				m.quad[q + 2] = quad[q + 3];
				m.quad[q + 3] = quad[q];
			}
			return m;
		}

		Mesh only(final byte[] drawn) {
			Mesh m = new Mesh();
			m.pos = pos;
			m.uv = uv;
			m.n = n;
			int tris = tri.length / 3;
			char[] keep = new char[tri.length];
			int[] lay = new int[triLayers.length];
			int k = 0, t = 0;
			for (int l = 0; l < triLayers.length; l++) {
				for (int e = t + triLayers[l]; t < e; t++) {
					if (t < tris && (drawn[t >> 3] >> (t & 7) & 1) != 0) {
						System.arraycopy(tri, t * 3, keep, k * 3, 3);
						k++;
						lay[l]++;
					}
				}
			}
			m.tri = java.util.Arrays.copyOf(keep, k * 3);
			m.triLayers = lay;
			m.layers = new int[lay.length];
			char[] quad = new char[k * 4];
			int q = 0, from = 0;
			for (int l = 0; l < lay.length; l++) {
				int before = q;
				q = quads(m.tri, from, from + lay[l], quad, q);
				m.layers[l] = q - before;
				from += lay[l];
			}
			m.quad = java.util.Arrays.copyOf(quad, q * 4);
			return m;
		}
	}

	static final class Light {
		int id;                    // index in its car's light list
		float[] rgb;
		boolean emissive, covered, electric, beam;
		SmpCarAnim.Op[] ops;
		Component[] comps;
	}

	/** One blendable component: a flare (width x height), a classic beam cone, or IV's dynamic light. */
	static final class Component {
		float[] pos, axis;         // object space; the axis is normalised
		float flareW, flareH, beamD, beamL;
		boolean dynamic;
		float reach, angle, intensity;
	}

	static final class Obj {
		String name;
		int kind;                  // SOLID (also glass and lights: alpha cut-out), TRANSLUCENT, WINDOW
		boolean glass;             // the packs' own glass
		Mesh mesh;
		Map<String, Mesh> masked;  // texture pack path -> the mesh as drawn in it (no entry: every triangle)
		SmpCarAnim.Op[] ops;
		boolean blend;
		int after = -1;            // index of the parent object in the same list
		Light light;
		Strut strut;               // a spring or shock between the body and a wheel, or null
	}

	/**
	 * A spring or shock absorber that the pack moves with its body_pitch illusion (the quad: front 1 - 0.15 x pitch,
	 * rear 1 + 0.135 x pitch). Ours follows the real suspension instead (CARS-PLAN Later owner decisions, item 14): its
	 * lower end rides on {@code wheel}'s hub, its upper end stays on the body object {@code body}, and it is stretched
	 * along its own axis between the two, so a spring shortens exactly as far as its wheel rises. {@code fixed}: the
	 * pack's constant ops (its tilt), kept; every op on a variable is replaced.
	 */
	record Strut(int wheel, int body, SmpCarAnim.Op[] fixed) {
		/** The mesh's lower and upper end: the centres of its lower and upper half of vertices (by height). */
		static float[][] ends(final Mesh m) {
			int n = m.pos.length / 3;
			float[] ys = new float[n];
			for (int i = 0; i < n; i++) {
				ys[i] = m.pos[i * 3 + 1];
			}
			float[] sorted = ys.clone();
			java.util.Arrays.sort(sorted);
			float mid = (sorted[(n - 1) / 2] + sorted[n / 2]) / 2;
			float[] lo = new float[3], hi = new float[3];
			int nl = 0, nh = 0;
			for (int i = 0; i < n; i++) {
				float[] to = ys[i] <= mid ? lo : hi;
				for (int k = 0; k < 3; k++) {
					to[k] += m.pos[i * 3 + k];
				}
				if (ys[i] <= mid) {
					nl++;
				} else {
					nh++;
				}
			}
			for (int k = 0; k < 3; k++) {
				lo[k] /= Math.max(nl, 1);
				hi[k] /= Math.max(nh, 1);
			}
			return new float[][] {lo, hi};
		}
	}

	static final class Part {
		String key, type, texture;                    // texture: a pack path, or "paint" = the car's
		Obj[] objects;
		SmpCarAnim.Op[] movement;
		SmpCarAnim.Mod[] mods;
		float height, flatHeight;                     // wheels
		JsonObject engine;
	}

	static final class Slot {
		int slot;                                     // 1-based, IV's number
		String type;
		float[] pos;
		Matrix4f place;                               // pos · rotY · rotX · rotZ · scale
		Matrix4f seat;                                // the same without the scale: where a rider sits
		SmpCarAnim.Op[] ops;
		int after = -1;                               // body object
		boolean spare, mirrored, front, driver, steers;
		float scaleY = 1;
		float[] scale = {1, 1, 1};                    // the part's scale: a seat's scales its rider too (wiki Part-Slots)
		Part part;
		int wheel = -1, seatIndex = -1;               // index into wheels / seats
		float steer;                                  // degrees to the right per unit of rudder
	}

	/** A gauge in its place on the dashboard. */
	static final class Gauge {
		int after = -1;                               // body object
		SmpCarAnim.Op[] ops;
		Matrix4f place;                               // to gauge pixels: x right, y up, towards the reader
		String texture;                               // a 1024 x 1024 sheet
		SmpCarAnim.Dial[] dials;                      // drawn in this order, each over the one before
	}

	String id, display;
	Gauge[] gauges;
	String gaugesLitBy;                               // the variable that lights them, null = none
	Obj[] body;
	Slot[] slots;
	double bars;                                    // handlebars: degrees of bar per degree of rudder (0: a wheel)
	Slot[] wheels, seats;                             // in car.json's order (seats: the driver's first)
	Slot trunk;                                       // the joke seat lying in the trunk (owner, item 8), or null
	static final int TRUNK = -1;                      // its seat number, apart from the seats
	String trunkLid;                                  // the door variable that opens its lid
	final Map<String, Part> parts = new HashMap<>();
	SmpCarAnim.Mod[] mods;
	String[][] paints;                                // paint k: [texture, burnt texture...]
	String[] paintNames;
	JsonObject engine;                                // IV's figures of the first engine
	double axleRatio = 1;
	String[] initial;                                 // variables IV sets to 1 on a new car (doors: 1 = open)
	int lights, opCount, slotCount;                   // slotCount: highest slot number + 1
	float[] min = {1e9f, 1e9f, 1e9f}, max = {-1e9f, -1e9f, -1e9f};   // rest pose, blocks

	/** Reads a pack file (a path under assets/smpcars/). */
	interface Files {
		byte[] get(String path);
	}

	/** The files a car needs before it can be drawn, its paints excepted. */
	static List<String> needs(final byte[] carJson) {
		JsonObject c = JsonParser.parseString(text(carJson)).getAsJsonObject();
		List<String> out = new ArrayList<>();
		out.add(c.getAsJsonObject("mesh").get("bin").getAsString());
		for (Map.Entry<String, JsonElement> e : c.getAsJsonObject("parts").entrySet()) {
			JsonObject p = e.getValue().getAsJsonObject();
			out.add(p.getAsJsonObject("mesh").get("bin").getAsString());
			if (p.has("texture") && !p.get("texture").isJsonNull() && !"paint".equals(p.get("texture").getAsString())) {
				out.add(p.get("texture").getAsString());
			}
		}
		if (c.has("instrument_defs")) {
			for (Map.Entry<String, JsonElement> e : c.getAsJsonObject("instrument_defs").entrySet()) {
				String t = e.getValue().getAsJsonObject().get("texture").getAsString();
				if (!out.contains(t)) {
					out.add(t);
				}
			}
		}
		return out;
	}

	static String text(final byte[] b) {
		return new String(b, java.nio.charset.StandardCharsets.UTF_8);
	}

	static SmpCarDef parse(final byte[] carJson, final Files files) {
		JsonObject c = JsonParser.parseString(text(carJson)).getAsJsonObject();
		SmpCarDef d = new SmpCarDef();
		SmpCarAnim.Ids ids = new SmpCarAnim.Ids();
		d.id = c.get("id").getAsString();
		d.display = c.has("display") ? c.get("display").getAsString() : c.get("name").getAsString();
		d.body = d.objects(c, files, ids);
		for (Map.Entry<String, JsonElement> e : c.getAsJsonObject("parts").entrySet()) {
			JsonObject j = e.getValue().getAsJsonObject();
			Part p = new Part();
			p.key = e.getKey();
			p.type = j.get("type").getAsString();
			p.texture = j.has("texture") && !j.get("texture").isJsonNull() ? j.get("texture").getAsString() : "paint";
			p.objects = d.objects(j, files, ids);
			p.movement = SmpCarAnim.ops(j.get("movement"), ids);
			p.mods = SmpCarAnim.mods(j.get("modifiers"), ids);
			if (j.has("ground")) {
				p.height = (float) SmpCarAnim.num(j.getAsJsonObject("ground"), "height");
				p.flatHeight = (float) SmpCarAnim.num(j.getAsJsonObject("ground"), "flatHeight");
			}
			if (j.has("engine")) {
				p.engine = j.getAsJsonObject("engine");
				if (d.engine == null) {
					d.engine = p.engine;
				}
			}
			d.parts.put(p.key, p);
		}
		Map<Integer, Slot> byNumber = new HashMap<>();
		JsonArray sa = c.getAsJsonArray("slots");
		d.slots = new Slot[sa.size()];
		for (int i = 0; i < d.slots.length; i++) {
			Slot s = d.slots[i] = d.slot(sa.get(i).getAsJsonObject(), ids);
			byNumber.put(s.slot, s);
			d.slotCount = Math.max(d.slotCount, s.slot + 1);
		}
		d.wheels = pick(c.getAsJsonArray("wheels"), byNumber);
		for (int i = 0; i < d.wheels.length; i++) {
			d.wheels[i].wheel = i;
		}
		d.seats = pick(c.getAsJsonArray("seats"), byNumber);
		for (int i = 0; i < d.seats.length; i++) {
			d.seats[i].seatIndex = i;
		}
		if (c.has("trunk_seat") && c.get("trunk_seat").isJsonObject()) {
			JsonObject t = c.getAsJsonObject("trunk_seat");
			d.trunk = byNumber.get(t.get("slot").getAsInt());
			d.trunkLid = t.has("lid_var") ? t.get("lid_var").getAsString() : null;
		}
		d.struts();
		d.bars = d.barsRatio();
		d.mods = SmpCarAnim.mods(c.get("modifiers"), ids);
		JsonArray va = c.getAsJsonArray("variants");
		d.paints = new String[va.size()][];
		d.paintNames = new String[va.size()];
		for (int i = 0; i < d.paints.length; i++) {
			JsonObject v = va.get(i).getAsJsonObject();
			JsonArray t = v.getAsJsonArray("textures");
			d.paints[i] = new String[t.size()];
			for (int k = 0; k < t.size(); k++) {
				d.paints[i][k] = t.get(k).getAsString();
			}
			d.paintNames[i] = v.get("paint").getAsString();
		}
		if (c.getAsJsonObject("physics").has("axleRatio")) {
			d.axleRatio = SmpCarAnim.num(c.getAsJsonObject("physics"), "axleRatio");
		}
		JsonArray ia = c.has("initial") ? c.getAsJsonArray("initial") : new JsonArray();
		d.initial = new String[ia.size()];
		for (int i = 0; i < d.initial.length; i++) {
			d.initial[i] = ia.get(i).getAsString();
		}
		d.gauges(c, ids);
		d.opCount = ids.next;
		return d;
	}

	/** Finds the body's springs and shocks (named spring_* / shock_*, moved by body_pitch) and the wheel each sits on. */
	/**
	 * Degrees of handlebar per degree of rudder when the driver holds handlebars (SmpCarScene.BARS: the steering object
	 * turns at most twice the rudder), else 0. Bars are fixed to the fork, so they are drawn at the front wheels' angle
	 * (SmpCarVars "rudder" on the body): the quad's pack turns its bars 1.25 and its wheels 0.65 per degree of rudder.
	 */
	private double barsRatio() {
		double most = 0;
		for (Obj o : body) {
			for (SmpCarAnim.Op op : o.ops == null ? new SmpCarAnim.Op[0] : o.ops) {
				if (op.type == SmpCarAnim.ROT && "rudder".equals(op.var) && o.mesh != null) {
					most = Math.max(most, op.len);
				}
			}
		}
		return most > 0 && most < SmpCarScene.BARS ? most : 0;
	}

	private void struts() {
		int bodyObj = -1;
		for (int i = 0; i < body.length; i++) {
			if ("body".equals(body[i].name)) {
				bodyObj = i;
			}
		}
		for (Obj o : body) {
			if (o.mesh == null || o.after >= 0 || wheels.length == 0 || !(o.name.startsWith("spring_") || o.name.startsWith("shock_"))) {
				continue;
			}
			boolean pitched = false;
			List<SmpCarAnim.Op> fixed = new ArrayList<>();
			for (SmpCarAnim.Op op : o.ops) {
				pitched |= "body_pitch".equals(op.var);
				if (op.var == null && !op.timed) {
					fixed.add(op);
				}
			}
			if (!pitched) {
				continue;
			}
			float[] low = Strut.ends(o.mesh)[0];
			int best = -1;
			double near = Double.MAX_VALUE;
			for (int w = 0; w < wheels.length; w++) {
				double dx = wheels[w].pos[0] - low[0], dz = wheels[w].pos[2] - low[2], d2 = dx * dx + dz * dz;
				if (d2 < near) {
					near = d2;
					best = w;
				}
			}
			o.strut = new Strut(best, o == (bodyObj >= 0 ? body[bodyObj] : null) ? -1 : bodyObj, fixed.toArray(new SmpCarAnim.Op[0]));
		}
	}

	private void gauges(final JsonObject c, final SmpCarAnim.Ids ids) {
		List<Gauge> out = new ArrayList<>();
		for (JsonElement e : c.has("instruments") ? c.getAsJsonArray("instruments") : new JsonArray()) {
			JsonObject j = e.getAsJsonObject();
			if (j.get("instrument").isJsonNull()) {
				continue;                             // an empty hole in the dashboard
			}
			if (j.has("engine") && j.get("engine").getAsInt() != 1) {
				throw new IllegalArgumentException(id + ": a gauge for a second engine");
			}
			JsonObject def = c.getAsJsonObject("instrument_defs").getAsJsonObject(j.get("instrument").getAsString());
			Gauge g = new Gauge();
			float[] p = SmpCarAnim.vec(j, "pos"), r = SmpCarAnim.vec(j, "rot");
			g.place = new Matrix4f().translation(p[0], p[1], p[2]).rotateY((float) Math.toRadians(r[1]))
				.rotateX((float) Math.toRadians(r[0])).rotateZ((float) Math.toRadians(r[2])).rotateY((float) Math.PI)
				.scale((float) SmpCarAnim.num(j, "scale") / 16);
			g.after = j.has("after") ? index(body, j.get("after").getAsString()) : -1;
			g.ops = SmpCarAnim.ops(j.get("ops"), ids);
			g.texture = def.get("texture").getAsString();
			JsonArray a = def.getAsJsonArray("components");
			g.dials = new SmpCarAnim.Dial[a.size()];
			for (int i = 0; i < g.dials.length; i++) {
				g.dials[i] = SmpCarAnim.dial(a.get(i).getAsJsonObject(), ids);
			}
			out.add(g);
		}
		gauges = out.toArray(new Gauge[0]);
		gaugesLitBy = c.has("instruments_lit_by") && !c.get("instruments_lit_by").isJsonNull() ? c.get("instruments_lit_by").getAsString() : null;
	}

	private static Slot[] pick(final JsonArray a, final Map<Integer, Slot> byNumber) {
		Slot[] out = new Slot[a.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = byNumber.get(a.get(i).getAsJsonObject().get("slot").getAsInt());
		}
		return out;
	}

	private Slot slot(final JsonObject j, final SmpCarAnim.Ids ids) {
		Slot s = new Slot();
		s.slot = j.get("slot").getAsInt();
		s.type = j.get("type").getAsString();
		s.pos = SmpCarAnim.vec(j, "pos");
		float[] r = SmpCarAnim.vec(j, "rot");
		s.seat = new Matrix4f().translation(s.pos[0], s.pos[1], s.pos[2]).rotateY((float) Math.toRadians(r[1]))
			.rotateX((float) Math.toRadians(r[0])).rotateZ((float) Math.toRadians(r[2]));
		s.place = new Matrix4f(s.seat);
		if (j.has("scale")) {
			float[] k = SmpCarAnim.vec(j, "scale");
			s.place.scale(k[0], k[1], k[2]);
			s.scaleY = k[1];
			s.scale = k;
		}
		s.ops = SmpCarAnim.ops(j.get("ops"), ids);
		s.after = j.has("after") ? index(body, j.get("after").getAsString()) : -1;
		s.spare = SmpCarAnim.flag(j, "spare");
		s.driver = SmpCarAnim.flag(j, "driver");
		s.steers = SmpCarAnim.flag(j, "steers");
		s.mirrored = (s.pos[0] < 0 || SmpCarAnim.flag(j, "mirrored")) != SmpCarAnim.flag(j, "inverse_mirroring");
		s.front = s.pos[2] > 0;
		s.part = j.has("part") ? parts.get(j.get("part").getAsString()) : null;
		for (SmpCarAnim.Op o : s.ops) {
			if (o.type == SmpCarAnim.ROT && "rudder".equals(o.var)) {
				s.steer -= Math.signum(o.ay) * o.len;     // +y turns towards +x, the car's left
			}
		}
		return s;
	}

	static int index(final Obj[] objects, final String name) {
		for (int i = 0; i < objects.length; i++) {
			if (objects[i].name.equals(name)) {
				return i;
			}
		}
		return -1;                                    // not in this build: identity, as for an object without ops
	}

	/** The objects, lights and meshes of the body (car.json itself) or of a part. */
	private Obj[] objects(final JsonObject j, final Files files, final SmpCarAnim.Ids ids) {
		JsonObject mesh = j.getAsJsonObject("mesh");
		byte[] bin = files.get(mesh.get("bin").getAsString());
		JsonObject heads = mesh.getAsJsonObject("objects");
		JsonArray a = j.getAsJsonArray("objects");
		Obj[] out = new Obj[a.size()];
		for (int i = 0; i < out.length; i++) {
			JsonObject o = a.get(i).getAsJsonObject();
			Obj x = out[i] = new Obj();
			x.name = o.get("name").getAsString();
			String kind = o.get("kind").getAsString();
			x.kind = kind.equals("translucent") ? TRANSLUCENT : kind.equals("window") ? WINDOW : SOLID;
			x.glass = kind.equals("glass");
			x.blend = SmpCarAnim.flag(o, "blend");
			x.ops = SmpCarAnim.ops(o.get("ops"), ids);
			JsonObject h = heads.getAsJsonObject(o.get("mesh").getAsString());
			x.mesh = h == null ? null : mesh(h, bin);
		}
		if (j.has("masks") && j.get("masks").isJsonObject()) {
			long n0 = maskNanos, q0 = maskQuads;
			masks(out, j.getAsJsonObject("masks"));
			ownMaskNanos += maskNanos - n0;
			ownMaskQuads += maskQuads - q0;
		}
		for (int i = 0; i < out.length; i++) {
			JsonObject o = a.get(i).getAsJsonObject();
			String after = o.has("after") ? o.get("after").getAsString() : null;
			out[i].after = after == null || after.equals(out[i].name) ? -1 : index(out, after);
		}
		for (JsonElement e : j.getAsJsonArray("lights")) {
			JsonObject l = e.getAsJsonObject();
			int at = index(out, l.get("object").getAsString());
			if (at < 0) {
				continue;
			}
			Light x = new Light();
			x.id = lights++;
			x.rgb = colour(l.has("color") ? l.get("color").getAsString() : "FFFFFF");
			x.emissive = SmpCarAnim.flag(l, "emissive");
			x.covered = SmpCarAnim.flag(l, "covered");
			x.electric = SmpCarAnim.flag(l, "isElectric");
			x.beam = SmpCarAnim.flag(l, "isBeam");
			x.ops = SmpCarAnim.ops(l.get("brightness"), ids);
			JsonArray ca = l.has("components") ? l.getAsJsonArray("components") : new JsonArray();
			x.comps = new Component[ca.size()];
			for (int k = 0; k < x.comps.length; k++) {
				JsonObject cj = ca.get(k).getAsJsonObject();
				Component c = x.comps[k] = new Component();
				c.pos = SmpCarAnim.vec(cj, "pos");
				c.axis = cj.has("axis") ? SmpCarAnim.vec(cj, "axis") : new float[] {0, 0, 1};
				float len = (float) Math.sqrt(c.axis[0] * c.axis[0] + c.axis[1] * c.axis[1] + c.axis[2] * c.axis[2]);
				if (len == 0) {                    // (one lamp in the packs has no direction: its twin on the other side looks ahead)
					c.axis = new float[] {0, 0, 1};
				}
				for (int q = 0; q < 3 && len > 0; q++) {
					c.axis[q] /= len;
				}
				c.flareW = (float) SmpCarAnim.num(cj, "flareWidth");
				c.flareH = (float) SmpCarAnim.num(cj, "flareHeight");
				c.beamD = (float) SmpCarAnim.num(cj, "beamDiameter");
				c.beamL = (float) SmpCarAnim.num(cj, "beamLength");
				c.dynamic = SmpCarAnim.flag(cj, "isDynamicLight");
				c.reach = (float) SmpCarAnim.num(cj, "lightReach");
				c.angle = (float) SmpCarAnim.num(cj, "lightAngle");
				c.intensity = (float) SmpCarAnim.num(cj, "beamIntensity");
			}
			out[at].light = x;
		}
		return out;
	}

	private static float[] colour(final String hex) {
		int v = Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16);
		return new float[] {(v >> 16 & 255) / 255f, (v >> 8 & 255) / 255f, (v & 255) / 255f};
	}

	/** Shared masks (identical ones listed once) are decoded once and give one shared mesh per object. */
	private static void masks(final Obj[] objs, final JsonObject masks) {
		long t0 = System.nanoTime();
		for (Obj o : objs) {
			if (o.mesh == null || !masks.has(o.name)) {
				continue;
			}
			o.masked = new HashMap<>();
			for (JsonElement e : masks.getAsJsonArray(o.name)) {
				JsonObject m = e.getAsJsonObject();
				Mesh only = o.mesh.only(java.util.Base64.getDecoder().decode(m.get("drawn").getAsString()));
				maskQuads += only.quad.length / 4;
				for (JsonElement t : m.getAsJsonArray("textures")) {
					o.masked.put(t.getAsString(), only);
				}
			}
		}
		maskNanos += System.nanoTime() - t0;
	}

	/** Load cost of the masked meshes, all cars so far (window.__smpCars, § Client); own*: this car's. */
	static long maskNanos, maskQuads;
	long ownMaskNanos, ownMaskQuads;

	/** The mesh this object draws when it wears texture {@code path}. */
	static Mesh mesh(final Obj o, final String path) {
		Mesh m = o.masked == null || path == null ? null : o.masked.get(path);
		return m == null ? o.mesh : m;
	}

	private static Mesh mesh(final JsonObject h, final byte[] b) {
		int verts = h.get("verts").getAsInt(), tris = h.get("tris").getAsInt();
		Mesh m = new Mesh();
		m.pos = floats(b, h.get("pos").getAsInt(), verts * 3);
		m.uv = floats(b, h.get("uv").getAsInt(), verts * 2);
		for (int i = 1; i < m.uv.length; i += 2) {
			m.uv[i] = 1 - m.uv[i];
		}
		m.n = floats(b, h.get("n").getAsInt(), verts * 3);
		char[] tri = new char[tris * 3];
		int at = h.get("i").getAsInt();
		for (int i = 0; i < tri.length; i++, at += 2) {
			tri[i] = (char) (b[at] & 255 | (b[at + 1] & 255) << 8);
		}
		int[] layers = {tris};
		if (h.has("layers")) {
			JsonArray l = h.getAsJsonArray("layers");
			layers = new int[l.size()];
			for (int i = 0; i < layers.length; i++) {
				layers[i] = l.get(i).getAsInt();
			}
		}
		m.layers = new int[layers.length];
		char[] quad = new char[tris * 4];
		int n = 0, from = 0;
		for (int k = 0; k < layers.length; k++) {
			int before = n;
			n = quads(tri, from, from + layers[k], quad, n);
			m.layers[k] = n - before;
			from += layers[k];
		}
		m.quad = java.util.Arrays.copyOf(quad, n * 4);
		m.tri = tri;
		m.triLayers = layers;
		return m;
	}

	/**
	 * The game draws quads (corners 0 1 2, 2 3 0): two triangles that share an edge, corner for corner, become one, which
	 * draws the very same two triangles from 4 vertices instead of 8. Returns the quads written so far.
	 */
	static int quads(final char[] tri, final int from, final int to, final char[] out, final int have) {
		Map<Integer, Integer> open = new HashMap<>();           // a directed edge of a triangle still alone -> its quad
		int n = have;
		for (int t = from; t < to; t++) {
			boolean joined = false;
			for (int e = 0; e < 3 && !joined; e++) {
				char a = tri[t * 3 + e], b = tri[t * 3 + (e + 1) % 3], w = tri[t * 3 + (e + 2) % 3];
				Integer q = open.get(b << 16 | a);              // its neighbour runs along the edge the other way
				if (q != null) {
					char x = out[q * 4], y = out[q * 4 + 1], z = out[q * 4 + 2];
					char m = x != a && x != b ? x : y != a && y != b ? y : z;
					out[q * 4] = a;                             // neighbour: b a m = (a m b); this one: (b w a)
					out[q * 4 + 1] = m;
					out[q * 4 + 2] = b;
					out[q * 4 + 3] = w;
					open.values().removeIf(v -> v.equals(q));
					joined = true;
				}
			}
			if (!joined) {
				for (int c = 0; c < 3; c++) {
					out[n * 4 + c] = tri[t * 3 + c];
					open.put(tri[t * 3 + c] << 16 | tri[t * 3 + (c + 1) % 3], n);
				}
				out[n * 4 + 3] = tri[t * 3 + 2];
				n++;
			}
		}
		return n;
	}

	private static float[] floats(final byte[] b, final int at, final int n) {
		float[] out = new float[n];
		for (int i = 0, p = at; i < n; i++, p += 4) {
			out[i] = Float.intBitsToFloat(b[p] & 255 | (b[p + 1] & 255) << 8 | (b[p + 2] & 255) << 16 | b[p + 3] << 24);
		}
		return out;
	}
}
