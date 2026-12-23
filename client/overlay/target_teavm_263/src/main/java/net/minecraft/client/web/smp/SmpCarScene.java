// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream. Plain Java (no Minecraft classes):
// unit-tested by client/test/carlab.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix4f;

/**
 * One car posed: every object's matrix in the car's model space (CARS-PLAN § Pack "Assembly"), evaluated from its
 * variables. {@link #pose} fills {@link #items}; they are valid until the next call.
 */
final class SmpCarScene {
	/** One visible object. */
	static final class Item {
		final SmpCarDef.Obj obj;
		final SmpCarDef.Part part;          // null = the body
		final int slot;
		final Matrix4f m = new Matrix4f();
		float alpha;                        // a blend object's opacity
		float light;                        // a light's brightness, 0 = off or no light
		final float[] rgb = {1, 1, 1};
		float[][] ends;                     // a strut's mesh ends (lower, upper), found once

		Item(final SmpCarDef.Obj obj, final SmpCarDef.Part part, final int slot) {
			this.obj = obj;
			this.part = part;
			this.slot = slot;
		}
	}

	/** An object list in one slot (or the body), with per-pose state. */
	private static final class Group {
		final SmpCarDef.Slot slot;          // null = the body
		final Item[] items;
		final boolean[] done, seen;
		final Matrix4f pre = new Matrix4f();

		Group(final SmpCarDef.Slot slot, final SmpCarDef.Obj[] objects) {
			this.slot = slot;
			items = new Item[objects.length];
			for (int i = 0; i < items.length; i++) {
				items[i] = new Item(objects[i], slot == null ? null : slot.part, slot == null ? 0 : slot.slot);
			}
			done = new boolean[items.length];
			seen = new boolean[items.length];
		}
	}

	/** One visible piece of a gauge: a w x h quad around its origin (or a number) in its own frame. */
	static final class Piece {
		final SmpCarDef.Gauge gauge;
		final SmpCarAnim.Dial dial;
		final int layer;
		final Matrix4f m = new Matrix4f();
		final float[] uv = new float[8];    // corners top left, bottom left, bottom right, top right, in sheet pixels
		String text;
		boolean lit;                        // full bright

		Piece(final SmpCarDef.Gauge gauge, final int layer) {
			this.gauge = gauge;
			this.dial = gauge.dials[layer];
			this.layer = layer;
		}
	}

	final SmpCarDef def;
	final List<Item> items = new ArrayList<>();
	final List<Piece> pieces = new ArrayList<>();   // the gauges, filled by gauges()
	private final Piece[][] dials;
	private final Group body;
	private final Group[] parts;
	private final float[] fade = new float[1];

	SmpCarScene(final SmpCarDef def) {
		this.def = def;
		body = new Group(null, def.body);
		List<Group> g = new ArrayList<>();
		for (SmpCarDef.Slot s : def.slots) {
			if (s.part != null) {
				g.add(new Group(s, s.part.objects));
			}
		}
		parts = g.toArray(new Group[0]);
		dials = new Piece[def.gauges.length][];
		for (int i = 0; i < dials.length; i++) {
			dials[i] = new Piece[def.gauges[i].dials.length];
			for (int k = 0; k < dials[i].length; k++) {
				dials[i][k] = new Piece(def.gauges[i], k);
			}
		}
	}

	/** Fills {@link #pieces}, after {@link #pose}: the dashboard is only worth it near by. */
	void gauges(final SmpCarVars vars) {
		pieces.clear();
		boolean on = def.gaugesLitBy != null && vars.get(def.gaugesLitBy, 0) > 0 && vars.get("electric_power", 0) > 3;
		Matrix4f base = new Matrix4f();
		for (int i = 0; i < dials.length; i++) {
			SmpCarDef.Gauge g = def.gauges[i];
			base.identity();
			if (g.after >= 0) {
				if (!body.seen[g.after]) {
					continue;
				}
				base.set(body.items[g.after].m);
			}
			if (!SmpCarAnim.apply(g.ops, vars, 0, base, false, null)) {
				continue;
			}
			base.mul(g.place);
			for (Piece p : dials[i]) {
				if (SmpCarAnim.place(p.dial, vars, p.m.set(base), p.uv)) {
					p.lit = on && p.dial.lightsUp || p.dial.alwaysLit;
					p.text = p.dial.text == null ? null
						: SmpCarAnim.number(vars.get(p.dial.text, 0) * p.dial.factor + p.dial.offset, p.dial.digits, p.dial.decimals);
					pieces.add(p);
				}
			}
		}
	}

	void pose(final SmpCarVars vars) {
		items.clear();
		last = vars;
		body.pre.identity();
		group(body, vars);
		for (Group g : parts) {
			if (slot(g.slot, vars, g.pre, false) & SmpCarAnim.apply(g.slot.part.movement, vars, g.slot.slot, g.pre, false, null)) {
				group(g, vars);
			}
		}
	}

	/** A slot's matrix into {@code m}; false = hidden. {@code rider}: without the part's scale. */
	private boolean slot(final SmpCarDef.Slot s, final SmpCarVars vars, final Matrix4f m, final boolean rider) {
		boolean visible = true;
		m.identity();
		if (s.after >= 0) {
			visible = body.seen[s.after];
			m.set(body.items[s.after].m);
		}
		if (s.wheel >= 0) {
			double up = vars.wheelTravel[s.wheel];
			if (vars.wheelFlat[s.wheel]) {               // the rim comes down to the flat tyre's height (IV flatHeight)
				up -= (s.part.height - s.part.flatHeight) * s.scaleY / 2;
			}
			m.translate(0, (float) up, 0);
		}
		visible &= SmpCarAnim.apply(s.ops, vars, s.slot, m, false, null);
		m.mul(rider ? s.seat : s.place);
		return visible;
	}

	/** Where seat {@code i} (car.json's seats order) is in model space, as last posed: the point IV puts a rider on. */
	void seat(final int i, final SmpCarVars vars, final Matrix4f out) {
		slot(i == SmpCarDef.TRUNK ? def.trunk : def.seats[i], vars, out, true);
	}

	private void group(final Group g, final SmpCarVars vars) {
		java.util.Arrays.fill(g.done, false);
		int slot = g.slot == null ? 0 : g.slot.slot;
		for (int i = 0; i < g.items.length; i++) {
			Item it = g.items[i];
			if (!object(g, i, vars, slot, 0)) {
				continue;
			}
			SmpCarDef.Light l = it.obj.light;
			it.light = l == null ? 0 : (float) SmpCarAnim.light(l.ops, vars, slot, l.rgb, l.electric,
				vars.get("electric_power", slot), it.rgb);
			if (it.obj.mesh != null) {
				items.add(it);
			}
		}
	}

	private boolean object(final Group g, final int i, final SmpCarVars vars, final int slot, final int depth) {
		if (g.done[i]) {
			return g.seen[i];
		}
		Item it = g.items[i];
		boolean visible = true;
		if (it.obj.strut != null && g.slot == null) {
			SmpCarDef.Strut st = it.obj.strut;
			if (st.body() >= 0) {
				object(g, st.body(), vars, slot, depth + 1);
			}
			strut(it, st, g.pre, st.body() >= 0 ? g.items[st.body()].m : g.pre, vars);
			it.alpha = 1;
			g.done[i] = true;
			g.seen[i] = true;
			return true;
		}
		if (it.obj.after >= 0 && depth < 16) {
			visible = object(g, it.obj.after, vars, slot, depth + 1);
			it.m.set(g.items[it.obj.after].m);
		} else {
			it.m.set(g.pre);
		}
		visible &= SmpCarAnim.apply(it.obj.ops, vars, slot, it.m, it.obj.blend, fade);
		it.alpha = fade[0];
		g.done[i] = true;
		g.seen[i] = visible;
		return visible;
	}

	private static final org.joml.Vector3f SB = new org.joml.Vector3f(), ST = new org.joml.Vector3f(), SB2 = new org.joml.Vector3f(),
		ST2 = new org.joml.Vector3f(), SA = new org.joml.Vector3f(), SA2 = new org.joml.Vector3f();
	private static final Matrix4f SR = new Matrix4f(), SS = new Matrix4f();
	private static final org.joml.Quaternionf SQ = new org.joml.Quaternionf();

	/**
	 * A spring or shock between the body and a wheel (SmpCarDef.Strut): its lower end on the wheel's hub as the
	 * suspension puts it, its upper end where the body object carries it, stretched along its own axis between them.
	 */
	private void strut(final Item it, final SmpCarDef.Strut st, final Matrix4f pre, final Matrix4f bodyM, final SmpCarVars vars) {
		if (it.ends == null) {
			it.ends = SmpCarDef.Strut.ends(it.obj.mesh);
		}
		SR.identity();
		SmpCarAnim.apply(st.fixed(), vars, 0, SR, false, null);        // the pack's own tilt, at rest
		SR.transformPosition(SB.set(it.ends[0][0], it.ends[0][1], it.ends[0][2]));
		SR.transformPosition(ST.set(it.ends[1][0], it.ends[1][1], it.ends[1][2]));
		SmpCarDef.Slot w = def.wheels[st.wheel()];
		double up = vars.wheelTravel[st.wheel()];
		if (vars.wheelFlat[st.wheel()] && w.part != null) {             // as slot(): the rim comes down on a flat tyre
			up -= (w.part.height - w.part.flatHeight) * w.scaleY / 2;
		}
		pre.transformPosition(SB2.set(SB.x, (float) (SB.y + up), SB.z));
		bodyM.transformPosition(ST2.set(ST));
		SA.set(ST).sub(SB);
		SA2.set(ST2).sub(SB2);
		float rest = SA.length(), now = SA2.length();
		if (rest < 1e-5f || now < 1e-5f) {
			it.m.set(pre).mul(SR);
			return;
		}
		SA.div(rest);
		SA2.div(now);
		float k = now / rest - 1;                                         // I + (k - 1) a a^T: a stretch along a
		SS.set(1 + k * SA.x * SA.x, k * SA.x * SA.y, k * SA.x * SA.z, 0,
			k * SA.y * SA.x, 1 + k * SA.y * SA.y, k * SA.y * SA.z, 0,
			k * SA.z * SA.x, k * SA.z * SA.y, 1 + k * SA.z * SA.z, 0,
			0, 0, 0, 1);
		SQ.rotationTo(SA, SA2);
		it.m.translation(SB2).rotate(SQ).mul(SS).translate(-SB.x, -SB.y, -SB.z).mul(SR);
	}

	/** What the driver holds: the steering wheel or handlebar. */
	record Wheel(Item item, float[] centre, float[] axis, float radius, float degrees, boolean bars, float front) {
		/**
		 * Where a driver's hand holds, in the wheel item's frame: a quarter to three, going with the rim up to where the
		 * arms would cross; on handlebars on the grips through the whole steering range. {@code front} out along the axis
		 * from the turning centre (which can sit at the column's foot, 0.53 behind the sports wheel's rim): on a wheel the
		 * rim's face towards the driver, so half the hand wraps the rim and half shows in front; on handlebars the grips'
		 * middle.
		 */
		void hold(final boolean left, final org.joml.Vector3f out) {
			float turn = bars ? (float) Math.toRadians(degrees)
				: (float) Math.toRadians(70 * Math.tanh(degrees / 70));
			grip(left, (float) (turn - Math.toRadians(degrees)), out);
			float s = towardsDriver(axis) * front;
			out.add(axis[0] * s, axis[1] * s, axis[2] * s);
		}

		/** +1 or -1: which way along the axis the driver sits (behind the wheel: towards the car's back, -z). */
		static float towardsDriver(final float[] axis) {
			return axis[2] > 0 ? -1 : 1;
		}

		/** Where a hand is on the rim: at a quarter to (left) or a quarter past, turned on by {@code turn} radians. */
		void grip(final boolean left, final float turn, final org.joml.Vector3f out) {
			// the direction to the car's left that lies in the rim's plane
			org.joml.Vector3f a = new org.joml.Vector3f(axis[0], axis[1], axis[2]), l = new org.joml.Vector3f(left ? 1 : -1, 0, 0);
			l.sub(new org.joml.Vector3f(a).mul(a.dot(l))).normalize().rotateAxis(turn, a.x, a.y, a.z).mul(radius);
			out.set(centre[0] + l.x, centre[1] + l.y, centre[2] + l.z);
		}
	}

	/**
	 * Handlebars turn with the road wheels (the quad's 1.25 degrees a degree of rudder); a steering wheel turns through a
	 * steering ratio (our cars 3 to 6.1). The tilt of the axis can't tell them apart: truck and bus wheels lie flatter
	 * (24.6 to 35 degrees off upright) than the quad's bars (36.9).
	 */
	static final double BARS = 2;

	private boolean wheelSought;
	private Item wheelItem;
	private SmpCarAnim.Op wheelOp;
	private float wheelRadius;
	private float wheelFront;
	private SmpCarVars last;

	/** The lab: whether this item turns with the steering (wheel, hub, column, handlebar). */
	boolean steering(final Item it) {
		for (SmpCarAnim.Op o : it.obj.ops) {
			if (o.type == SmpCarAnim.ROT && "rudder".equals(o.var)) {
				return true;
			}
		}
		return false;
	}

	/** The steering wheel's object, or null. */
	Item wheelItem() {
		Wheel w = wheel();
		return w == null ? null : w.item();
	}

	Wheel wheel() {
		if (!wheelSought) {
			wheelSought = true;
			for (Item it : body.items) {
				for (SmpCarAnim.Op o : it.obj.ops) {
					if (o.type == SmpCarAnim.ROT && "rudder".equals(o.var) && it.obj.mesh != null) {
						float r = 0;                       // how far it reaches sideways from its axis
						float[] q = it.obj.mesh.pos;
						for (int i = 0; i < q.length; i += 3) {
							float x = q[i] - (float) o.cx, y = q[i + 1] - (float) o.cy, z = q[i + 2] - (float) o.cz;
							float d = (float) ((x * o.ax + y * o.ay + z * o.az) / o.len);
							x -= (float) (o.ax / o.len * d);
							y -= (float) (o.ay / o.len * d);
							z -= (float) (o.az / o.len * d);
							r = Math.max(r, (float) Math.sqrt(x * x + y * y + z * z));
						}
						if (r > wheelRadius && r < 0.8f) {
							wheelRadius = r;
							wheelItem = it;
							wheelOp = o;
							// the rim's depth towards the driver: its outer vertices' furthest reach along the axis
							float[] ax = {(float) (o.ax / o.len), (float) (o.ay / o.len), (float) (o.az / o.len)};
							// (handlebars: the grips' middle, their mean depth; a wheel: the rim's face)
							float sgn = Wheel.towardsDriver(ax), f = -1e9f, sum = 0;
							int n = 0;
							for (int i = 0; i < q.length; i += 3) {
								float x = q[i] - (float) o.cx, y = q[i + 1] - (float) o.cy, z = q[i + 2] - (float) o.cz;
								float d = x * ax[0] + y * ax[1] + z * ax[2];
								float rx = x - ax[0] * d, ry = y - ax[1] * d, rz = z - ax[2] * d;
								if (Math.sqrt(rx * rx + ry * ry + rz * rz) > 0.7f * r) {
									f = Math.max(f, d * sgn);
									sum += d * sgn;
									n++;
								}
							}
							wheelFront = o.len < BARS ? sum / Math.max(1, n) : f;
						}
					}
				}
			}
		}
		if (wheelItem == null || last == null) {
			return null;
		}
		SmpCarAnim.Op o = wheelOp;
		double deg = SmpCarAnim.amount(o, SmpCarAnim.value(o, last, 0), o.len);
		return new Wheel(wheelItem, new float[] {(float) o.cx, (float) o.cy, (float) o.cz},
			new float[] {(float) (o.ax / o.len), (float) (o.ay / o.len), (float) (o.az / o.len)}, wheelRadius * 0.95f,
			(float) deg, o.len < BARS, wheelFront);
	}

	/** The rest pose's box in model space, into the definition. */
	static void bounds(final SmpCarDef d) {
		SmpCarScene s = new SmpCarScene(d);
		SmpCarVars v = new SmpCarVars(d);
		s.pose(v);
		org.joml.Vector3f p = new org.joml.Vector3f();
		for (Item it : s.items) {
			float[] q = it.obj.mesh.pos;
			for (int i = 0; i < q.length; i += 3) {
				it.m.transformPosition(p.set(q[i], q[i + 1], q[i + 2]));
				for (int k = 0; k < 3; k++) {
					d.min[k] = Math.min(d.min[k], p.get(k));
					d.max[k] = Math.max(d.max[k], p.get(k));
				}
			}
		}
	}
}
