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

	final SmpCarDef def;
	final List<Item> items = new ArrayList<>();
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
	}

	void pose(final SmpCarVars vars) {
		items.clear();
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
		slot(def.seats[i], vars, out, true);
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
