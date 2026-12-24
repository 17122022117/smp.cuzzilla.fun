// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream. Plain Java (no Minecraft classes):
// unit-tested by client/test/carlab.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Matrix4f;

/**
 * Immersive Vehicles animation semantics, as the car pack writes them (CARS-PLAN § Pack "Animation ops"; IV's wiki pages
 * Animations, Variable-Modifiers and Lights):
 * <ul>
 * <li>rot/move/scale: amount = value × |axis| + offset; min and max apply each on its own, one of 0 (or missing) not at
 * all. rot turns around center by the right-hand rule, move goes along the axis, scale stretches by the axis' direction
 * × amount (a factor of 0 = 1) around center. Ops compose like a matrix stack: the first op is the outermost.</li>
 * <li>show: visible while min ≤ value ≤ max; a {@code blend} object fades between them. stop: when active, the following
 * ops are skipped until an active go.</li>
 * <li>"!" (inv): 1 when the value is 0, else 0; abs: the absolute value.</li>
 * <li>dur/fdelay/rdelay/ease/skip: a clock per op instance. The variable is a command: forwards while it is above 0,
 * else back. After the delay the op's value moves 0 → 1 (or back) over dur ticks, through the direction's easing; skip
 * jumps to the end after the delay, and voids the other direction's delay. A reversal mid-move continues from where
 * the movement is. The value the op sees is that 0..1 movement.</li>
 * </ul>
 */
final class SmpCarAnim {
	private SmpCarAnim() {
	}

	static final int ROT = 0, MOVE = 1, SCALE = 2, SHOW = 3, STOP = 4, GO = 5;

	/** One op. Variables are resolved through {@link Vals}, in the op's slot context. */
	static final class Op {
		int type;
		String var;                // null = const
		double cnst;
		boolean inv, abs, inverted;
		double cx, cy, cz, ax, ay, az, len;   // double: modifiers match the pack tool to the last digit
		double offset, min, max;
		int[] cycle;               // [ticks off, ticks on, ticks off]
		int[] piston;              // [sector X, of Y, offset degrees, 1 = cam]
		double dur, fdelay, rdelay;
		int easeF, easeR;
		boolean skipF, skipR, timed;
		int id;                    // this op's clock within its car (unique per car definition)
	}

	/** What an op reads. {@code slot}: 0 = the vehicle, else the part slot the op belongs to (IV: part first, then car). */
	interface Vals {
		double get(Op op, int slot);

		/** Animation time in ticks (with the partial tick). */
		double now();

		/** The clock of op {@code id} in the slot context. */
		Clock clock(int slot, int id);
	}

	// ----------------------------------------------------------------------------------------------------- parsing
	/** Gives every op parsed through this counter a unique clock id. */
	static final class Ids {
		int next;
	}

	static Op[] ops(final JsonElement e, final Ids ids) {
		if (e == null || !e.isJsonArray()) {
			return new Op[0];
		}
		JsonArray a = e.getAsJsonArray();
		Op[] out = new Op[a.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = op(a.get(i).getAsJsonObject(), ids);
		}
		return out;
	}

	static Op op(final JsonObject j, final Ids ids) {
		Op o = new Op();
		switch (j.get("op").getAsString()) {
			case "rot": o.type = ROT; break;
			case "move": o.type = MOVE; break;
			case "scale": o.type = SCALE; break;
			case "show": o.type = SHOW; break;
			case "stop": o.type = STOP; break;
			case "go": o.type = GO; break;
			default: throw new IllegalArgumentException("op " + j.get("op"));
		}
		if (j.has("var")) {
			o.var = j.get("var").getAsString();
		} else {
			o.cnst = num(j, "const");
		}
		o.inv = flag(j, "inv");
		o.abs = flag(j, "abs");
		o.inverted = flag(j, "inverted");
		double[] c = vecD(j, "center");
		o.cx = c[0];
		o.cy = c[1];
		o.cz = c[2];
		double[] a = vecD(j, "axis");
		o.ax = a[0];
		o.ay = a[1];
		o.az = a[2];
		o.len = Math.sqrt(o.ax * o.ax + o.ay * o.ay + o.az * o.az);
		o.offset = num(j, "offset");
		o.min = num(j, "min");
		o.max = num(j, "max");
		if (j.has("cycle")) {
			JsonArray ca = j.getAsJsonArray("cycle");
			o.cycle = new int[] {ca.get(0).getAsInt(), ca.get(1).getAsInt(), ca.get(2).getAsInt()};
		}
		if (j.has("piston")) {
			JsonArray pa = j.getAsJsonArray("piston");
			o.piston = new int[] {pa.get(0).getAsInt(), pa.get(1).getAsInt(), pa.get(2).getAsInt(),
				"cam".equals(pa.get(3).getAsString()) ? 1 : 0};
		}
		o.dur = num(j, "dur");
		o.fdelay = num(j, "fdelay");
		o.rdelay = num(j, "rdelay");
		o.easeF = easing(j, "ease_f");
		o.easeR = easing(j, "ease_r");
		o.skipF = flag(j, "skip_f");
		o.skipR = flag(j, "skip_r");
		o.timed = o.dur > 0 || o.fdelay > 0 || o.rdelay > 0 || o.skipF || o.skipR;
		o.id = ids.next++;
		return o;
	}

	static boolean flag(final JsonObject j, final String k) {
		return j.has(k) && j.get(k).getAsBoolean();
	}

	static double num(final JsonObject j, final String k) {
		return j.has(k) && !j.get(k).isJsonNull() ? j.get(k).getAsDouble() : 0;
	}

	static double[] vecD(final JsonObject j, final String k) {
		double[] v = new double[3];
		if (j.has(k)) {
			JsonArray a = j.getAsJsonArray(k);
			for (int i = 0; i < 3 && i < a.size(); i++) {
				v[i] = a.get(i).getAsDouble();
			}
		}
		return v;
	}

	static float[] vec(final JsonObject j, final String k) {
		float[] v = new float[3];
		if (j.has(k)) {
			JsonArray a = j.getAsJsonArray(k);
			for (int i = 0; i < 3 && i < a.size(); i++) {
				v[i] = a.get(i).getAsFloat();
			}
		}
		return v;
	}

	// ----------------------------------------------------------------------------------------------------- easing
	private static final String[] EASES = {"linear", "easeinsine", "easeoutsine", "easeinoutsine", "easeinquad",
		"easeoutquad", "easeinoutquad", "easeincubic", "easeoutcubic", "easeinoutcubic", "easeinquart", "easeoutquart",
		"easeinoutquart", "easeinquint", "easeoutquint", "easeinoutquint", "easeincirc", "easeoutcirc", "easeinoutcirc",
		"easeinback", "easeoutback", "easeinoutback", "easeinelastic", "easeoutelastic", "easeinoutelastic",
		"easeinbounce", "easeoutbounce", "easeinoutbounce", "easeinexpo", "easeoutexpo", "easeinoutexpo"};

	private static int easing(final JsonObject j, final String k) {
		if (!j.has(k)) {
			return 0;
		}
		String name = j.get(k).getAsString().toLowerCase(java.util.Locale.ROOT);
		for (int i = 0; i < EASES.length; i++) {
			if (EASES[i].equals(name)) {
				return i;
			}
		}
		throw new IllegalArgumentException("easing " + name);
	}

	/** The wiki's easing curves (the standard ones), t in 0..1. */
	static double ease(final int kind, final double t) {
		if (t <= 0 || t >= 1) {
			return t <= 0 ? 0 : 1;
		}
		final double pi = Math.PI, c1 = 1.70158, c2 = c1 * 1.525, c3 = c1 + 1, c4 = 2 * pi / 3, c5 = 2 * pi / 4.5;
		final double u = 1 - t, w = 2 - 2 * t;
		switch (kind) {
			case 1: return 1 - Math.cos(t * pi / 2);
			case 2: return Math.sin(t * pi / 2);
			case 3: return (1 - Math.cos(pi * t)) / 2;
			case 4: return t * t;
			case 5: return 1 - u * u;
			case 6: return t < 0.5 ? 2 * t * t : 1 - w * w / 2;
			case 7: return t * t * t;
			case 8: return 1 - u * u * u;
			case 9: return t < 0.5 ? 4 * t * t * t : 1 - w * w * w / 2;
			case 10: return t * t * t * t;
			case 11: return 1 - u * u * u * u;
			case 12: return t < 0.5 ? 8 * t * t * t * t : 1 - w * w * w * w / 2;
			case 13: return t * t * t * t * t;
			case 14: return 1 - u * u * u * u * u;
			case 15: return t < 0.5 ? 16 * t * t * t * t * t : 1 - w * w * w * w * w / 2;
			case 16: return 1 - Math.sqrt(1 - t * t);
			case 17: return Math.sqrt(1 - u * u);
			case 18: return t < 0.5 ? (1 - Math.sqrt(1 - 4 * t * t)) / 2 : (Math.sqrt(1 - w * w) + 1) / 2;
			case 19: return c3 * t * t * t - c1 * t * t;
			case 20: return 1 - c3 * u * u * u + c1 * u * u;
			case 21: return t < 0.5 ? 4 * t * t * ((c2 + 1) * 2 * t - c2) / 2 : (w * w * (c2 - (c2 + 1) * w) + 2) / 2;
			case 22: return -Math.pow(2, 10 * t - 10) * Math.sin((t * 10 - 10.75) * c4);
			case 23: return Math.pow(2, -10 * t) * Math.sin((t * 10 - 0.75) * c4) + 1;
			case 24: return t < 0.5 ? -(Math.pow(2, 20 * t - 10) * Math.sin((20 * t - 11.125) * c5)) / 2
				: Math.pow(2, 10 - 20 * t) * Math.sin((20 * t - 11.125) * c5) / 2 + 1;
			case 25: return 1 - bounceOut(u);
			case 26: return bounceOut(t);
			case 27: return t < 0.5 ? (1 - bounceOut(1 - 2 * t)) / 2 : (1 + bounceOut(2 * t - 1)) / 2;
			case 28: return Math.pow(2, 10 * t - 10);
			case 29: return 1 - Math.pow(2, -10 * t);
			case 30: return t < 0.5 ? Math.pow(2, 20 * t - 10) / 2 : 1 - Math.pow(2, 10 - 20 * t) / 2;
			default: return t;
		}
	}

	private static double bounceOut(final double t) {
		final double n = 7.5625, d = 2.75;
		if (t < 1 / d) {
			return n * t * t;
		}
		double s = t - (t < 2 / d ? 1.5 : t < 2.5 / d ? 2.25 : 2.625) / d;
		return n * s * s + (t < 2 / d ? 0.75 : t < 2.5 / d ? 0.9375 : 0.984375);
	}

	// ----------------------------------------------------------------------------------------------------- clocks
	/** An op's movement over time (duration, delays, easing, skips). Starts settled at its first command. */
	static final class Clock {
		private boolean init, fwd;
		private double t0, f0;

		double at(final Op o, final boolean command, final double now) {
			if (!init) {
				init = true;
				fwd = command;
				f0 = command ? 1 : 0;
				t0 = Double.NEGATIVE_INFINITY;
			}
			if (command != fwd) {
				f0 = linear(o, now);
				fwd = command;
				t0 = now;
			}
			double lin = linear(o, now);
			return fwd ? ease(o.easeF, lin) : 1 - ease(o.easeR, 1 - lin);
		}

		private double linear(final Op o, final double now) {
			double delay = fwd ? (o.skipR ? 0 : o.fdelay) : (o.skipF ? 0 : o.rdelay);
			double e = now - t0 - delay;
			if (e < 0) {
				return f0;
			}
			if ((fwd ? o.skipF : o.skipR) || o.dur <= 0) {
				return fwd ? 1 : 0;
			}
			return fwd ? Math.min(1, f0 + e / o.dur) : Math.max(0, f0 - e / o.dur);
		}
	}

	// ------------------------------------------------------------------------------------------------------- ops
	/** The value op {@code o} sees: the variable (or const), "!" and abs applied, then its clock if it is timed. */
	static double value(final Op o, final Vals vals, final int slot) {
		return value(o, o.var == null ? o.cnst : vals.get(o, slot), vals, slot);
	}

	/** The op's value from its variable's reading {@code v}: inverted, absolute, through its clock as it asks. */
	static double value(final Op o, double v, final Vals vals, final int slot) {
		if (o.inv) {
			v = v == 0 ? 1 : 0;
		}
		if (o.abs) {
			v = Math.abs(v);
		}
		return o.timed ? vals.clock(slot, o.id).at(o, v > 0, vals.now()) : v;
	}

	/** The op's amount: the value times {@code factor} plus the offset, between its limits. */
	static double amount(final Op o, final double value, final double factor) {
		double a = value * factor + o.offset;
		return o.min != 0 && a < o.min ? o.min : o.max != 0 && a > o.max ? o.max : a;
	}

	/**
	 * Applies {@code ops} to {@code m} (post-multiplied: the first op is the outermost). Returns the visibility, and in
	 * {@code alpha[0]} a {@code blend} object's opacity.
	 */
	static boolean apply(final Op[] ops, final Vals vals, final int slot, final Matrix4f m, final boolean blend,
			final float[] alpha) {
		boolean gated = false, visible = true;
		float fade = 1;
		for (Op o : ops) {
			double v = value(o, vals, slot);      // always: a gated op's clock keeps following its variable
			boolean inside = o.min <= v && v <= o.max;
			if (o.type == STOP) {
				gated |= inside;
			} else if (o.type == GO) {
				gated &= !inside;
			} else if (gated) {
				continue;
			} else if (o.type == SHOW) {
				if (blend && o.max > o.min) {
					fade = Math.min(fade, (float) Math.max(0, Math.min(1, (v - o.min) / (o.max - o.min))));
					visible &= v > o.min;
				} else {
					visible &= inside;
				}
			} else if (o.len != 0) {
				double a = amount(o, v, o.len);
				if (o.type == SCALE) {
					float k = (float) (a / o.len);
					m.translate((float) o.cx, (float) o.cy, (float) o.cz)
						.scale(o.ax * k != 0 ? (float) (o.ax * k) : 1, o.ay * k != 0 ? (float) (o.ay * k) : 1, o.az * k != 0 ? (float) (o.az * k) : 1)
						.translate((float) -o.cx, (float) -o.cy, (float) -o.cz);
				} else if (o.type == MOVE) {
					float d = (float) (a / o.len);
					m.translate((float) (o.ax * d), (float) (o.ay * d), (float) (o.az * d));
				} else if (a != 0) {
					m.translate((float) o.cx, (float) o.cy, (float) o.cz)
						.rotate((float) Math.toRadians(a % 360), (float) (o.ax / o.len), (float) (o.ay / o.len), (float) (o.az / o.len))
						.translate((float) -o.cx, (float) -o.cy, (float) -o.cz);
				}
			}
		}
		if (alpha != null) {
			alpha[0] = fade;
		}
		return visible;
	}

	// ------------------------------------------------------------------------------------------------- modifiers
	/** One of IV's variableModifiers. */
	static final class Mod {
		String var;
		double set, add;           // set 0 = none
		double min, max;           // of the result: a pair, both 0 = none
		Op[] ops;
		String[] delta;            // inputs its ops read as their change since the previous tick (§ Pack "delta"), or null
	}

	static Mod[] mods(final JsonElement e, final Ids ids) {
		if (e == null || !e.isJsonArray()) {
			return new Mod[0];
		}
		JsonArray a = e.getAsJsonArray();
		Mod[] out = new Mod[a.size()];
		for (int i = 0; i < out.length; i++) {
			JsonObject j = a.get(i).getAsJsonObject();
			Mod m = out[i] = new Mod();
			m.var = j.get("var").getAsString();
			m.set = num(j, "set");
			m.add = num(j, "add");
			m.min = num(j, "min");
			m.max = num(j, "max");
			m.ops = ops(j.get("ops"), ids);
			if (j.has("delta") && j.get("delta").isJsonArray() && j.getAsJsonArray("delta").size() > 0) {
				JsonArray d = j.getAsJsonArray("delta");
				m.delta = new String[d.size()];
				for (int k = 0; k < m.delta.length; k++) {
					m.delta[k] = d.get(k).getAsString();
				}
			}
		}
		return out;
	}

	/** Where a context's modifier results live. */
	interface Store {
		double current(String var);

		void put(String var, double value);
	}

	/** Where a `delta` input's value at the previous tick is kept in the store (as cars_pack.DELTA_PREV). */
	static final String PREV = "~prev";

	/**
	 * One tick of a modifier list, in order (each sees the results before it). A modifier with {@code delta} reads
	 * those inputs as their change since the previous tick (0 before the first: the previous value reads 0); every such
	 * input's value is remembered after the whole list (cars_pack.eval_modifiers).
	 */
	static void tick(final Mod[] mods, final Vals vals, final int slot, final Store store) {
		java.util.Map<String, Double> seen = null;
		for (Mod m : mods) {
			double c = m.set != 0 ? m.set : store.current(m.var) + m.add;
			boolean gated = false, active = true;
			for (Op o : m.ops) {
				double v;
				if (m.delta != null && o.var != null && java.util.Arrays.asList(m.delta).contains(o.var)) {
					double raw = vals.get(o, slot);
					if (seen == null) {
						seen = new java.util.HashMap<>();
					}
					seen.put(o.var, raw);
					v = value(o, raw - store.current(o.var + PREV), vals, slot);
				} else {
					v = value(o, vals, slot);
				}
				double x = o.ax, y = o.ay, z = o.az;
				boolean inside = o.min <= v && v <= o.max;
				if (o.type == STOP) {
					gated |= inside;
				} else if (o.type == GO) {
					gated &= !inside;
				} else if (gated) {
					continue;
				} else if (o.type == SHOW) {
					active &= inside;
				} else if (o.type == MOVE) {              // x wins over y, y over z
					if (x != 0) {
						double a = amount(o, v, x);
						c *= y != 0 ? pow(a, y) : a;
					} else if (y != 0) {
						double a = amount(o, v, y);
						c += z != 0 ? pow(a, z) : a;
					} else {
						c = amount(o, v, z);
					}
				} else if (o.type == ROT && o.inverted) {
					c *= (x != 0 ? x * Math.toDegrees(Math.asin(v + o.cx)) : 0) + (y != 0 ? y * Math.toDegrees(Math.acos(v + o.cy)) : 0)
						+ (z != 0 ? z * Math.toDegrees(Math.atan(v + o.cz)) : 0);
				} else if (o.type == ROT) {
					double a = amount(o, v, 1);
					c *= x * Math.sin(Math.toRadians(a + o.cx)) + y * Math.cos(Math.toRadians(a + o.cy))
						+ (z != 0 ? z * Math.tan(Math.toRadians(a + o.cz)) : 0);
				}
			}
			if (active) {
				store.put(m.var, m.min != 0 || m.max != 0 ? Math.min(Math.max(c, m.min), m.max) : c);
			}
		}
		if (seen != null) {
			for (java.util.Map.Entry<String, Double> e : seen.entrySet()) {
				store.put(e.getKey() + PREV, e.getValue());
			}
		}
	}

	private static double pow(final double base, final double exp) {
		return base > 0 || exp == Math.rint(exp) && (base != 0 || exp > 0) ? Math.pow(base, exp) : 0;
	}

	// ---------------------------------------------------------------------------------------------------- lights
	/**
	 * A light's brightness (0 = off; IV's Lights page): it starts at 0; move x multiplies, else y adds, else z sets; with
	 * no active move it is on at 1; a false show switches it off; rot sums into the colour, clamped per channel, and
	 * replaces {@code base}. {@code electric}: times the electric power / 12 V, at most 1. The colour goes to {@code rgb}.
	 */
	static double light(final Op[] ops, final Vals vals, final int slot, final float[] base, final boolean electric,
			final double power, final float[] rgb) {
		double b = 0;
		boolean gated = false, moved = false, on = true, coloured = false;
		double r = 0, g = 0, bl = 0;
		for (Op o : ops) {
			double v = value(o, vals, slot);
			boolean inside = o.min <= v && v <= o.max;
			if (o.type == STOP) {
				gated |= inside;
			} else if (o.type == GO) {
				gated &= !inside;
			} else if (gated) {
				continue;
			} else if (o.type == SHOW) {
				on &= inside;
			} else if (o.type == MOVE) {
				moved = true;
				if (o.ax != 0) {
					b *= amount(o, v, o.ax);
				} else if (o.ay != 0) {
					b += amount(o, v, o.ay);
				} else {
					b = amount(o, v, o.az);
				}
			} else if (o.type == ROT) {
				coloured = true;
				r = unit(r + unit(o.ax * v + o.offset));
				g = unit(g + unit(o.ay * v + o.offset));
				bl = unit(bl + unit(o.az * v + o.offset));
			}
		}
		rgb[0] = coloured ? (float) r : base[0];
		rgb[1] = coloured ? (float) g : base[1];
		rgb[2] = coloured ? (float) bl : base[2];
		if (!moved) {
			b = 1;
		}
		if (electric) {
			b *= Math.min(power / 12, 1);
		}
		return on ? Math.max(0, b) : 0;
	}

	// --------------------------------------------------------------------------------------------------- gauges
	/** A piece of a gauge: a window of the gauges' sheet, or a number. In gauge pixels, x right and y up. */
	static final class Dial {
		float cx, cy, scale;       // the centre (y down, as in the pack)
		float tx, ty, tw, th;      // the window: its centre in sheet pixels, its size
		String text;               // the variable it prints, null = a window
		int digits, decimals;      // printed at least so wide, padded with zeros
		double factor, offset;
		float px, py, tscale;
		int align;                 // 0 centre, 1 left, 2 right
		int rgb;
		boolean rotateWindow, extendWindow, moveComponent, lightsUp, alwaysLit, overlay;
		Op[] ops;
	}

	static Dial dial(final JsonObject j, final Ids ids) {
		Dial d = new Dial();
		float[] c = vec(j, "center");
		d.cx = c[0];
		d.cy = c[1];
		d.scale = j.has("scale") ? (float) num(j, "scale") : 1;
		if (j.has("tex")) {
			JsonArray t = j.getAsJsonArray("tex");
			d.tx = t.get(0).getAsFloat();
			d.ty = t.get(1).getAsFloat();
			d.tw = t.get(2).getAsFloat();
			d.th = t.get(3).getAsFloat();
		} else {
			JsonObject t = j.getAsJsonObject("text");
			d.text = t.get("var").getAsString();
			String f = t.get("format").getAsString();          // the packs use %0<digits>.<decimals>f only
			int dot = f.indexOf('.');
			if (!f.startsWith("%0") || dot < 3 || !f.endsWith("f")) {
				throw new IllegalArgumentException("gauge format " + f);
			}
			d.digits = Integer.parseInt(f.substring(2, dot));
			d.decimals = Integer.parseInt(f.substring(dot + 1, f.length() - 1));
			d.factor = num(t, "factor");
			d.offset = num(t, "offset");
			float[] p = vec(t, "pos");
			d.px = p[0];
			d.py = p[1];
			d.tscale = t.has("scale") ? (float) num(t, "scale") : 1;
			String a = t.get("align").getAsString();
			d.align = a.equals("left") ? 1 : a.equals("right") ? 2 : 0;
			d.rgb = Integer.parseInt(t.get("color").getAsString().replace("#", ""), 16);
		}
		d.rotateWindow = flag(j, "rotate_window");
		d.extendWindow = flag(j, "extend_window");
		d.moveComponent = flag(j, "move_component");
		d.lightsUp = flag(j, "lights_up");
		d.alwaysLit = flag(j, "always_lit");
		d.overlay = flag(j, "overlay");
		d.ops = ops(j.get("ops"), ids);
		return d;
	}

	/** {@code String.format("%0<digits>.<decimals>f", v)} without a locale. */
	static String number(final double v, final int digits, final int decimals) {
		long unit = 1;
		for (int i = 0; i < decimals; i++) {
			unit *= 10;
		}
		long n = Math.round(Math.abs(v) * unit);
		StringBuilder b = new StringBuilder(Long.toString(n / unit));
		if (decimals > 0) {
			String part = Long.toString(n % unit);
			b.append('.').append("0".repeat(decimals - part.length())).append(part);
		}
		boolean minus = v < 0;
		b.insert(0, "0".repeat(Math.max(0, digits - b.length() - (minus ? 1 : 0))));
		return minus ? "-" + b : b.toString();
	}

	/**
	 * Places a gauge piece: {@code m} (gauge pixels) goes on to its own frame, {@code uv} becomes the four corners' sheet
	 * pixels (top left, bottom left, bottom right, top right). False = hidden.
	 */
	static boolean place(final Dial d, final Vals vals, final Matrix4f m, final float[] uv) {
		boolean gated = false;
		float w = d.tw / 2, h = d.th / 2;
		uv[0] = uv[2] = -w;
		uv[4] = uv[6] = w;
		uv[1] = uv[7] = -h;
		uv[3] = uv[5] = h;
		for (Op o : d.ops) {
			double v = value(o, vals, 0);
			boolean inside = o.min <= v && v <= o.max;
			if (o.type == STOP) {
				gated |= inside;
			} else if (o.type == GO) {
				gated &= !inside;
			} else if (gated) {
				continue;
			} else if (o.type == SHOW) {
				if (!inside) {
					return false;
				}
			} else if (o.type == ROT) {
				double a = -Math.toRadians(amount(o, v, o.az));
				if (d.rotateWindow) {
					float c = (float) Math.cos(a), s = (float) Math.sin(a);
					for (int i = 0; i < 8; i += 2) {
						float x = uv[i] + (float) o.cx, y = uv[i + 1] + (float) o.cy;
						uv[i] = x * c - y * s - (float) o.cx;
						uv[i + 1] = x * s + y * c - (float) o.cy;
					}
				} else {
					float px = (float) (d.cx + o.cx), py = (float) -(d.cy + o.cy);
					m.translate(px, py, 0).rotateZ((float) a).translate(-px, -py, 0);
				}
			} else if (o.type == MOVE) {
				float dx = (float) amount(o, v, o.ax), dy = (float) amount(o, v, o.ay);
				if (d.moveComponent && !d.extendWindow || d.text != null && !d.extendWindow) {
					m.translate(dx, dy, 0);
					continue;
				}
				for (int i = 0; i < 8; i += 2) {       // the window, or only its edge on the axis' side
					if (o.ax != 0 && (!d.extendWindow || (o.ax < 0 ? uv[i] < 0 : uv[i] > 0))) {
						uv[i] += dx;
					}
					if (o.ay != 0 && (!d.extendWindow || (o.ay < 0 ? uv[i + 1] < 0 : uv[i + 1] > 0))) {
						uv[i + 1] += dy;
					}
				}
			}
		}
		if (d.text != null) {
			m.scale(d.scale).translate(d.px, d.py, 0);
		} else {
			m.translate(d.cx, -d.cy, 0).scale(d.scale);
			for (int i = 0; i < 8; i += 2) {
				uv[i] += d.tx;
				uv[i + 1] += d.ty;
			}
		}
		return true;
	}

	private static float unit(final double d) {
		return (float) Math.max(0, Math.min(1, d));
	}
}
