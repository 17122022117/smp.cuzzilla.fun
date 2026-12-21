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
 * <li>rot/move: amount = value × |axis| + offset, clamped to [min, max] unless both are 0. rot turns around center by
 * the right-hand rule, move goes along the axis. scale: per axis axis × value + offset (an axis of 0 = 1), around
 * center. Ops compose like a matrix stack: the first op is the outermost.</li>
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
		float cx, cy, cz, ax, ay, az, len;
		double offset, min, max;
		boolean clamped;           // min/max given and not both 0
		int[] cycle;               // [ticks off, ticks on, ticks off] (wiki XXX_YYY_ZZZ_cycle)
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
		float[] c = vec(j, "center");
		o.cx = c[0];
		o.cy = c[1];
		o.cz = c[2];
		float[] a = vec(j, "axis");
		o.ax = a[0];
		o.ay = a[1];
		o.az = a[2];
		o.len = (float) Math.sqrt(o.ax * o.ax + o.ay * o.ay + o.az * o.az);
		o.offset = num(j, "offset");
		o.min = num(j, "min");
		o.max = num(j, "max");
		o.clamped = o.min != 0 || o.max != 0;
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
		double v = o.var == null ? o.cnst : vals.get(o, slot);
		if (o.inv) {
			v = v == 0 ? 1 : 0;
		}
		if (o.abs) {
			v = Math.abs(v);
		}
		return o.timed ? vals.clock(slot, o.id).at(o, v > 0, vals.now()) : v;
	}

	private static double clamp(final Op o, final double a) {
		return o.clamped ? Math.min(Math.max(a, o.min), o.max) : a;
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
			} else if (o.type == SCALE) {
				m.translate(o.cx, o.cy, o.cz).scale(o.ax != 0 ? (float) (o.ax * v + o.offset) : 1,
					o.ay != 0 ? (float) (o.ay * v + o.offset) : 1, o.az != 0 ? (float) (o.az * v + o.offset) : 1)
					.translate(-o.cx, -o.cy, -o.cz);
			} else if (o.len != 0) {
				double a = clamp(o, v * o.len + o.offset);
				if (o.type == MOVE) {
					float d = (float) (a / o.len);
					m.translate(o.ax * d, o.ay * d, o.az * d);
				} else if (a != 0) {
					m.translate(o.cx, o.cy, o.cz)
						.rotate((float) Math.toRadians(a % 360), o.ax / o.len, o.ay / o.len, o.az / o.len)
						.translate(-o.cx, -o.cy, -o.cz);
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
		boolean hasSet;
		double set, add, min = Double.NEGATIVE_INFINITY, max = Double.POSITIVE_INFINITY;
		Op[] ops;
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
			m.hasSet = j.has("set");
			m.set = num(j, "set");
			m.add = num(j, "add");
			if (j.has("min")) {
				m.min = num(j, "min");
			}
			if (j.has("max")) {
				m.max = num(j, "max");
			}
			m.ops = ops(j.get("ops"), ids);
		}
		return out;
	}

	/** Where a context's modifier results live. */
	interface Store {
		double current(String var);

		void put(String var, double value);
	}

	/** One tick of a modifier list, in order (each sees the results before it). */
	static void tick(final Mod[] mods, final Vals vals, final int slot, final Store store) {
		for (Mod m : mods) {
			double c = m.hasSet ? m.set : store.current(m.var) + m.add;
			boolean gated = false, active = true;
			for (Op o : m.ops) {
				double v = value(o, vals, slot), x = o.ax, y = o.ay, z = o.az;
				boolean inside = o.min <= v && v <= o.max;
				if (o.type == STOP) {
					gated |= inside;
				} else if (o.type == GO) {
					gated &= !inside;
				} else if (gated) {
					continue;
				} else if (o.type == SHOW) {
					active &= inside;
				} else if (o.type == MOVE) {
					if (x != 0 && y != 0) {
						c *= pow(x * v, y);
					} else if (y != 0 && z != 0) {
						c += pow(y * v, z);
					} else if (z != 0) {
						c = clamp(o, z * v + o.offset);
					} else if (x != 0) {
						c *= clamp(o, x * v + o.offset);
					} else if (y != 0) {
						c += clamp(o, y * v + o.offset);
					}
				} else if (o.type == ROT && o.inverted) {
					c *= (x != 0 ? x * Math.toDegrees(Math.asin(v + o.cx)) : 0) + (y != 0 ? y * Math.toDegrees(Math.acos(v + o.cy)) : 0)
						+ (z != 0 ? z * Math.toDegrees(Math.atan(v + o.cz)) : 0);
				} else if (o.type == ROT) {
					c *= x * Math.sin(Math.toRadians(v + o.cx)) + y * Math.cos(Math.toRadians(v + o.cy))
						+ (z != 0 ? z * Math.tan(Math.toRadians(v + o.cz)) : 0);
				}
			}
			if (active) {
				store.put(m.var, Math.min(Math.max(c, m.min), m.max));
			}
		}
	}

	private static double pow(final double base, final double exp) {
		return base > 0 || exp == Math.rint(exp) ? Math.pow(base, exp) : 0;
	}

	// ---------------------------------------------------------------------------------------------------- lights
	/**
	 * A light's brightness (0 = off; IV's Lights page): it starts at 0; move y adds the value, x multiplies, z sets; with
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
				if (o.az != 0) {
					b = clamp(o, v * o.az + o.offset);
				} else if (o.ax != 0) {
					b *= clamp(o, v * o.ax + o.offset);
				} else if (o.ay != 0) {
					b += clamp(o, v * o.ay + o.offset);
				}
			} else if (o.type == ROT) {
				coloured = true;
				r += o.ax * v + o.offset;
				g += o.ay * v + o.offset;
				bl += o.az * v + o.offset;
			}
		}
		rgb[0] = coloured ? unit(r) : base[0];
		rgb[1] = coloured ? unit(g) : base[1];
		rgb[2] = coloured ? unit(bl) : base[2];
		if (!moved) {
			b = 1;
		}
		if (electric) {
			b *= Math.min(power / 12, 1);
		}
		return on ? Math.max(0, b) : 0;
	}

	private static float unit(final double d) {
		return (float) Math.max(0, Math.min(1, d));
	}
}
