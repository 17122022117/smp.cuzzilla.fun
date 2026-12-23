package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** The car animation core without a browser. "unit": every op, clock, easing, modifier and light rule against values
 *  worked out by hand; "pack <zip> [poses.json]": every car parsed and posed, wheels, doors and lights checked, and the
 *  matrices compared with the reference assembly of tools/cars_pack.py. Ends with OK. */
public final class CarLab {
	static int checks, bad;

	static void near(final String what, final double got, final double want) {
		near(what, got, want, 1e-4);
	}

	static void near(final String what, final double got, final double want, final double tol) {
		checks++;
		if (!(Math.abs(got - want) <= tol)) {
			bad++;
			System.out.println("PROBLEM " + what + ": got " + got + ", want " + want);
		}
	}

	static void is(final String what, final boolean ok) {
		near(what, ok ? 1 : 0, 1);
	}

	/** Fixed values, for the op tests. */
	static final class Fake implements SmpCarAnim.Vals, SmpCarAnim.Store {
		final Map<String, Double> v = new HashMap<>();
		final Map<Integer, SmpCarAnim.Clock> clocks = new HashMap<>();
		double now;

		Fake with(final String k, final double x) {
			v.put(k, x);
			return this;
		}

		@Override public double get(final SmpCarAnim.Op op, final int slot) { return v.getOrDefault(op.var, 0.0); }
		@Override public double now() { return now; }
		@Override public SmpCarAnim.Clock clock(final int slot, final int id) { return clocks.computeIfAbsent(id, k -> new SmpCarAnim.Clock()); }
		@Override public double current(final String var) { return v.getOrDefault(var, 0.0); }
		@Override public void put(final String var, final double x) { v.put(var, x); }
	}

	static SmpCarAnim.Op[] ops(final String json) {
		return SmpCarAnim.ops(JsonParser.parseString(json.replace('\'', '"')), new SmpCarAnim.Ids());
	}

	static void point(final String what, final String json, final Fake f, final float[] in, final double... want) {
		Matrix4f m = new Matrix4f();
		is(what + " visible", SmpCarAnim.apply(ops(json), f, 0, m, false, null));
		Vector3f p = m.transformPosition(new Vector3f(in[0], in[1], in[2]));
		near(what + " x", p.x, want[0]);
		near(what + " y", p.y, want[1]);
		near(what + " z", p.z, want[2]);
	}

	static boolean shown(final String json, final Fake f) {
		return SmpCarAnim.apply(ops(json), f, 0, new Matrix4f(), false, null);
	}

	static double lamp(final String json, final Fake f, final boolean electric, final double power, final float[] rgb) {
		return SmpCarAnim.light(ops(json), f, 0, new float[] {1, 0.5f, 0}, electric, power, rgb);
	}

	static void unit() {
		float[] x = {1, 0, 0}, y = {0, 1, 0}, z = {0, 0, 1};
		double c30 = Math.cos(Math.toRadians(30)), s30 = 0.5;
		// rot: value × |axis| degrees, right-hand rule, around the centre
		point("rot y 90", "[{'op':'rot','var':'a','axis':[0,90,0]}]", new Fake().with("a", 1), z, 1, 0, 0);
		point("rot y -30", "[{'op':'rot','var':'a','axis':[0,-60,0]}]", new Fake().with("a", 0.5), z, -s30, 0, c30);
		point("rot centre", "[{'op':'rot','var':'a','axis':[90,0,0],'center':[0,1,0]}]", new Fake().with("a", 1), z, 0, 0, -1);
		point("rot offset + clamp", "[{'op':'rot','var':'a','axis':[0,0,10],'offset':5,'min':-90,'max':30}]", new Fake().with("a", 9), x, c30, s30, 0);
		point("rot skew axis", "[{'op':'rot','var':'a','axis':[0,3,4]}]", new Fake().with("a", 36), y,          // 180° about (0,.6,.8)
			0, 2 * 0.36 - 1, 2 * 0.48);
		point("rot abs", "[{'op':'rot','var':'a','axis':[0,90,0],'abs':true}]", new Fake().with("a", -1), z, 1, 0, 0);
		point("rot inv", "[{'op':'rot','var':'a','axis':[0,90,0],'inv':true}]", new Fake().with("a", 0), z, 1, 0, 0);
		point("rot inv off", "[{'op':'rot','var':'a','axis':[0,90,0],'inv':true}]", new Fake().with("a", 7), z, 0, 0, 1);
		// move: along the axis, value × |axis| + offset
		point("move", "[{'op':'move','var':'a','axis':[0,3,4],'offset':1}]", new Fake().with("a", 2), new float[3], 0, 6.6, 8.8);
		point("move clamp", "[{'op':'move','var':'a','axis':[0,2,0],'max':3}]", new Fake().with("a", 9), new float[3], 0, 3, 0);
		point("move clamp low", "[{'op':'move','var':'a','axis':[0,2,0],'max':3}]", new Fake().with("a", -9), new float[3], 0, -18, 0);
		point("move low limit alone", "[{'op':'move','var':'a','axis':[0,2,0],'min':-3}]", new Fake().with("a", -9), new float[3], 0, -3, 0);
		// scale: the axis' direction × (value × |axis| + offset), a factor of 0 stays 1
		point("scale limit", "[{'op':'scale','var':'a','axis':[0,2,0],'max':3}]", new Fake().with("a", 9), new float[] {3, 2, 5}, 3, 6, 5);
		point("scale of nothing", "[{'op':'scale','var':'a','axis':[1,1,1]}]", new Fake(), new float[] {3, 2, 5}, 3, 2, 5);
		point("scale", "[{'op':'scale','var':'a','axis':[0,0.5,0],'offset':1,'center':[0,1,0]}]", new Fake().with("a", 2),
			new float[] {3, 2, 5}, 3, 3, 5);
		// order: the first op is the outermost
		point("order", "[{'op':'move','var':'a','axis':[1,0,0]},{'op':'rot','var':'a','axis':[0,90,0]}]", new Fake().with("a", 1), z, 2, 0, 0);
		point("order 2", "[{'op':'rot','var':'a','axis':[0,90,0]},{'op':'move','var':'a','axis':[1,0,0]}]", new Fake().with("a", 1), z, 1, 0, -1);
		point("const", "[{'op':'move','const':2,'axis':[1,0,0]}]", new Fake(), new float[3], 2, 0, 0);
		// show / stop / go
		String show = "[{'op':'show','var':'a','min':1,'max':2}]";
		is("show below", !shown(show, new Fake().with("a", 0.9)));
		is("show in", shown(show, new Fake().with("a", 2)));
		is("show above", !shown(show, new Fake().with("a", 2.1)));
		String gate = "[{'op':'stop','var':'s','min':1,'max':1},{'op':'move','var':'a','axis':[1,0,0]},"
			+ "{'op':'go','var':'g','min':1,'max':1},{'op':'move','var':'a','axis':[0,1,0]}]";
		point("not stopped", gate, new Fake().with("a", 1), new float[3], 1, 1, 0);
		point("stopped", gate, new Fake().with("a", 1).with("s", 1), new float[3], 0, 0, 0);
		point("stopped, then go", gate, new Fake().with("a", 1).with("s", 1).with("g", 1), new float[3], 0, 1, 0);
		is("a stopped show does nothing", shown("[{'op':'stop','const':1,'min':1,'max':1},{'op':'show','const':0,'min':1,'max':1}]", new Fake()));
		// blended visibility
		float[] fade = new float[1];
		String blend = "[{'op':'show','var':'a','min':20,'max':100}]";
		is("blend half", SmpCarAnim.apply(ops(blend), new Fake().with("a", 60), 0, new Matrix4f(), true, fade));
		near("blend half alpha", fade[0], 0.5);
		is("blend over", SmpCarAnim.apply(ops(blend), new Fake().with("a", 200), 0, new Matrix4f(), true, fade));
		near("blend over alpha", fade[0], 1);
		is("blend at min", !SmpCarAnim.apply(ops(blend), new Fake().with("a", 20), 0, new Matrix4f(), true, fade));
		clocks();
		easing();
		modifiers();
		lights();
		gauges();
		// blink: ticks off, on, off; the edges themselves are dark
		SmpCarVars v = new SmpCarVars(empty());
		SmpCarAnim.Op[] o = ops("[{'op':'show','var':'cycle','cycle':[5,5,10],'min':1,'max':1}]");
		StringBuilder on = new StringBuilder();
		for (int t = 0; t < 40; t++) {
			v.advance(t);
			on.append(SmpCarAnim.value(o[0], v, 0) == 1 ? '#' : '.');
		}
		is("blinks " + on, on.toString().equals("......####................####.........."));
	}

	static SmpCarDef empty() {
		SmpCarDef d = new SmpCarDef();
		d.wheels = d.seats = d.slots = new SmpCarDef.Slot[0];
		d.mods = new SmpCarAnim.Mod[0];
		d.initial = new String[0];
		d.slotCount = 1;
		return d;
	}

	static float[] dial(final String json, final Fake f, final Matrix4f m) {
		float[] uv = new float[8];
		is("dial shown", SmpCarAnim.place(SmpCarAnim.dial(JsonParser.parseString(json.replace('\'', '"')).getAsJsonObject(), new SmpCarAnim.Ids()), f, m, uv));
		return uv;
	}

	static void gauges() {
		// a needle: 4 x 128 px, its middle 15 px over the hub; 90 degrees to the right of straight up
		Matrix4f m = new Matrix4f();
		float[] uv = dial("{'center':[0,-15],'scale':1,'tex':[917,192,4,128],'ops':[{'op':'rot','var':'a','axis':[0,0,9],'center':[0,15,0]}]}",
			new Fake().with("a", 10), m);
		Vector3f p = m.transformPosition(new Vector3f(0, 10, 0));
		near("needle clockwise x", p.x, 25);
		near("needle clockwise y", p.y, 0);
		near("window left", uv[0], 915);
		near("window top", uv[1], 128);
		near("window right", uv[4], 919);
		near("window bottom", uv[5], 256);
		uv = dial("{'center':[0,0],'scale':2,'tex':[524,960,40,40],'ops':[{'op':'move','var':'a','axis':[40,0,0],'min':-120,'max':480}]}",
			new Fake().with("a", -1), m.identity());
		near("the window moves", uv[0], 464);
		near("the quad does not", m.transformPosition(new Vector3f()).x, 0);
		uv = dial("{'center':[0,0],'scale':1,'extend_window':true,'tex':[100,100,20,20],'ops':[{'op':'move','var':'a','axis':[0,-1,0]}]}",
			new Fake().with("a", 5), m.identity());
		near("only the top edge moves", uv[1], 85);
		near("the bottom edge stays", uv[3], 110);
		uv = dial("{'center':[0,0],'scale':1,'rotate_window':true,'tex':[100,100,20,20],'ops':[{'op':'rot','var':'a','axis':[0,0,-90]}]}",
			new Fake().with("a", 1), m.identity());
		near("the window turns x", uv[0], 110);
		near("the window turns y", uv[1], 90);
		for (double x : new double[] {0, 7.25, 1234.5, 99999.96, -3.4, 0.04}) {
			String want = String.format(java.util.Locale.ROOT, "%06.1f", x), got = SmpCarAnim.number(x, 6, 1);
			is("number " + want + " = " + got, want.equals(got));
		}
	}

	static double at(final SmpCarAnim.Op[] o, final Fake f, final double now) {
		f.now = now;
		return SmpCarAnim.value(o[0], f, 0);
	}

	static void clocks() {
		SmpCarAnim.Op[] o = ops("[{'op':'move','var':'d','axis':[1,0,0],'dur':10,'fdelay':4,'rdelay':6}]");
		Fake f = new Fake().with("d", 0);
		near("settled", at(o, f, 0), 0);
		f.with("d", 1);
		near("commanded", at(o, f, 100), 0);
		near("in the delay", at(o, f, 103.9), 0);
		near("a quarter", at(o, f, 106.5), 0.25);
		near("done", at(o, f, 114), 1);
		near("stays", at(o, f, 900), 1);
		f.with("d", 0);
		near("back: commanded", at(o, f, 1000), 1);
		near("back: in the delay", at(o, f, 1006), 1);
		near("back: 0.6 left", at(o, f, 1010), 0.6);
		f.with("d", 1);
		near("turned round mid-way", at(o, f, 1010), 0.6);
		near("holds through the delay", at(o, f, 1014), 0.6);
		near("goes on from there", at(o, f, 1016), 0.8);
		// already on when first seen: no movement
		near("starts settled", at(ops("[{'op':'move','var':'d','axis':[1,0,0],'dur':10}]"), new Fake().with("d", 1), 5), 1);
		// skips jump after the delay, and void the other direction's delay
		o = ops("[{'op':'move','var':'d','axis':[1,0,0],'dur':10,'fdelay':4,'rdelay':6,'skip_f':true}]");
		f = new Fake().with("d", 0);
		at(o, f, 0);
		f.with("d", 1);
		near("skip: commanded", at(o, f, 10), 0);
		near("skip: jumps", at(o, f, 14), 1);
		f.with("d", 0);
		at(o, f, 50);
		near("skip: no reverse delay", at(o, f, 55), 0.5);
		// the easing of each direction
		o = ops("[{'op':'move','var':'d','axis':[1,0,0],'dur':10,'ease_f':'easeinquad','ease_r':'easeoutcubic'}]");
		f = new Fake().with("d", 0);
		at(o, f, 0);
		f.with("d", 1);
		at(o, f, 0);
		near("eased forwards", at(o, f, 5), 0.25);
		near("eased end", at(o, f, 10), 1);
		f.with("d", 0);
		at(o, f, 20);
		near("eased back", at(o, f, 25), 1 - 0.875);
	}

	static void easing() {
		String[] names = {"linear", "easeinsine", "easeoutsine", "easeinoutsine", "easeinquad", "easeoutquad", "easeinoutquad",
			"easeincubic", "easeoutcubic", "easeinoutcubic", "easeinquart", "easeoutquart", "easeinoutquart", "easeinquint",
			"easeoutquint", "easeinoutquint", "easeincirc", "easeoutcirc", "easeinoutcirc", "easeinback", "easeoutback",
			"easeinoutback", "easeinelastic", "easeoutelastic", "easeinoutelastic", "easeinbounce", "easeoutbounce", "easeinoutbounce",
			"easeinexpo", "easeoutexpo", "easeinoutexpo"};
		for (int k = 0; k < names.length; k++) {
			int kind = ops("[{'op':'move','var':'a','axis':[1,0,0],'dur':1,'ease_f':'" + names[k] + "'}]")[0].easeF;
			is(names[k] + " parsed", kind == k);
			near(names[k] + " start", SmpCarAnim.ease(kind, 0), 0);
			near(names[k] + " end", SmpCarAnim.ease(kind, 1), 1);
			near(names[k] + " start limit", SmpCarAnim.ease(kind, 1e-7), 0, 2e-3);
			near(names[k] + " end limit", SmpCarAnim.ease(kind, 1 - 1e-7), 1, 2e-3);
			if (k % 3 == 1) {                                       // in and out mirror each other; inout is made of both
				for (double t = 0.05; t < 1; t += 0.05) {
					near(names[k] + " mirrors out", SmpCarAnim.ease(k, t), 1 - SmpCarAnim.ease(k + 1, 1 - t), 1e-9);
					near(names[k + 2] + " symmetric", SmpCarAnim.ease(k + 2, t), 1 - SmpCarAnim.ease(k + 2, 1 - t), 1e-7);   // (circ is vertical at the middle)
				}
			}
		}
		near("easeinback dips", SmpCarAnim.ease(19, 0.5), 2.70158 * 0.125 - 1.70158 * 0.25);
		near("easeoutcubic half", SmpCarAnim.ease(8, 0.5), 0.875);
		near("easeoutbounce half", SmpCarAnim.ease(26, 0.5), 7.5625 * Math.pow(0.5 - 1.5 / 2.75, 2) + 0.75);
		near("easeoutelastic", SmpCarAnim.ease(23, 0.5), Math.pow(2, -5) * Math.sin(4.25 * 2 * Math.PI / 3) + 1);
		near("easeinoutquad", SmpCarAnim.ease(6, 0.25), 0.125);
	}

	static double mod(final String json, final Fake f, final String var) {
		SmpCarAnim.tick(SmpCarAnim.mods(JsonParser.parseString(json.replace('\'', '"')), new SmpCarAnim.Ids()), f, 0, f);
		return f.current(var);
	}

	static void modifiers() {
		near("adds to itself", mod("[{'var':'m','add':1,'ops':[{'op':'move','var':'a','axis':[0,2,0]}]}]", new Fake().with("m", 3).with("a", 5), "m"), 14);
		near("set, x multiplies", mod("[{'var':'m','set':4,'ops':[{'op':'move','var':'a','axis':[0.5,0,0],'offset':1}]}]", new Fake().with("m", 3).with("a", 2), "m"), 8);
		near("z replaces", mod("[{'var':'m','set':4,'ops':[{'op':'move','var':'a','axis':[0,0,3]}]}]", new Fake().with("a", 2), "m"), 6);
		near("xy power", mod("[{'var':'m','set':4,'ops':[{'op':'move','var':'a','axis':[3,2,0]}]}]", new Fake().with("a", 2), "m"), 144);
		near("yz power", mod("[{'var':'m','set':4,'ops':[{'op':'move','var':'a','axis':[0,3,2]}]}]", new Fake().with("a", 2), "m"), 40);
		near("x wins over y and z", mod("[{'var':'m','set':4,'ops':[{'op':'move','var':'a','axis':[3,0,5]}]}]", new Fake().with("a", 2), "m"), 24);
		near("the power is of the limited amount", mod("[{'var':'m','set':4,'ops':[{'op':'move','var':'a','axis':[3,2,0],'max':5}]}]", new Fake().with("a", 2), "m"), 100);
		near("set 0 is no set", mod("[{'var':'m','set':0,'add':1}]", new Fake().with("m", 3), "m"), 4);
		near("a pair of limits: a missing one is 0", mod("[{'var':'m','max':12,'ops':[{'op':'move','const':-5,'axis':[0,1,0]}]}]", new Fake(), "m"), 0);
		near("op: a max alone", mod("[{'var':'m','ops':[{'op':'move','const':-5,'axis':[0,1,0],'max':5}]}]", new Fake(), "m"), -5);
		near("clamped", mod("[{'var':'m','max':12,'min':-12,'ops':[{'op':'move','var':'a','axis':[0,9,0]}]}]", new Fake().with("a", 2), "m"), 12);
		near("op clamp", mod("[{'var':'m','ops':[{'op':'move','var':'a','axis':[0,9,0],'min':0,'max':5}]}]", new Fake().with("a", 2), "m"), 5);
		near("hidden: skipped", mod("[{'var':'m','set':9,'ops':[{'op':'show','var':'a','min':1,'max':1}]}]", new Fake().with("m", 3), "m"), 3);
		near("stop", mod("[{'var':'m','ops':[{'op':'stop','var':'a','min':0,'max':5},{'op':'move','const':1,'axis':[0,1,0]}]}]", new Fake().with("m", 3), "m"), 3);
		near("rot", mod("[{'var':'m','set':4,'ops':[{'op':'rot','var':'a','axis':[1,2,0],'center':[30,60,0]}]}]", new Fake(), "m"), 4 * (0.5 + 1));
		near("in order", mod("[{'var':'m','set':4},{'var':'n','ops':[{'op':'move','var':'m','axis':[0,0,2]}]}]", new Fake(), "n"), 8);
	}

	static void lights() {
		float[] c = new float[3];
		near("no ops: on", lamp("[]", new Fake(), false, 0, c), 1);
		near("base colour", c[1], 0.5);
		String signal = "[{'op':'show','var':'s','min':1,'max':1}]";
		near("only a show: on", lamp(signal, new Fake().with("s", 1), true, 12, c), 1);
		near("only a show: off", lamp(signal, new Fake(), true, 12, c), 0);
		near("weak battery", lamp(signal, new Fake().with("s", 1), true, 3, c), 0.25);
		near("over 12 V", lamp(signal, new Fake().with("s", 1), true, 14, c), 1);
		String tail = "[{'op':'move','var':'m','axis':[0,0.5,0]},{'op':'move','var':'b','axis':[0,0.75,0]}]";
		near("dim", lamp(tail, new Fake().with("m", 1), true, 12, c), 0.5);
		near("braking", lamp(tail, new Fake().with("m", 1).with("b", 1), true, 12, c), 1.25);
		near("x multiplies", lamp("[{'op':'move','const':1,'axis':[0,0.8,0]},{'op':'move','var':'m','axis':[0.5,0,0]}]", new Fake().with("m", 1), false, 0, c), 0.4);
		near("z sets", lamp("[{'op':'move','const':1,'axis':[0,0.8,0]},{'op':'move','var':'m','axis':[0,0,0.3]}]", new Fake().with("m", 1), false, 0, c), 0.3);
		lamp("[{'op':'rot','var':'m','axis':[0.2,1,0]},{'op':'rot','var':'m','axis':[0,1,0.4]}]", new Fake().with("m", 1), false, 0, c);
		near("rot red", c[0], 0.2);
		near("rot green clamps", c[1], 1);
		near("rot blue", c[2], 0.4);
		near("x wins over y", lamp("[{'op':'move','const':1,'axis':[0,0.8,0]},{'op':'move','const':1,'axis':[0.5,0.7,0]}]", new Fake(), false, 0, c), 0.4);
	}

	// ------------------------------------------------------------------------------------------------- the real pack
	static SmpCarDef load(final ZipFile z, final String id) {
		SmpCarDef.Files files = p -> {
			try {
				return z.getInputStream(z.getEntry("assets/smpcars/" + p)).readAllBytes();
			} catch (Exception e) {
				throw new IllegalStateException(p, e);
			}
		};
		byte[] car = files.get("cars/" + id + "/car.json");
		for (String need : SmpCarDef.needs(car)) {
			files.get(need);
		}
		return SmpCarDef.parse(car, files);
	}

	static SmpCarScene.Item item(final SmpCarScene s, final String name) {
		for (SmpCarScene.Item i : s.items) {
			if (i.obj.name.equals(name)) {
				return i;
			}
		}
		return null;
	}

	static void pack(final String zip, final String poses) throws Exception {
		try (ZipFile z = new ZipFile(zip)) {
			JsonObject index = JsonParser.parseString(new String(z.getInputStream(z.getEntry("assets/smpcars/index.json")).readAllBytes())).getAsJsonObject();
			JsonObject ref = poses == null ? null : JsonParser.parseString(java.nio.file.Files.readString(java.nio.file.Path.of(poses))).getAsJsonObject();
			for (var e : index.getAsJsonArray("cars")) {
				String id = e.getAsJsonObject().get("id").getAsString();
				SmpCarDef d = load(z, id);
				SmpCarScene.bounds(d);
				System.out.printf("%s: %d body objects, %d slots, %d wheels, %d seats, %d lights, %d ops, box %.2f x %.2f x %.2f%n", id, d.body.length,
					d.slots.length, d.wheels.length, d.seats.length, d.lights, d.opCount, d.max[0] - d.min[0], d.max[1] - d.min[1], d.max[2] - d.min[2]);
				quads(id, z, d);
				masked(id, z, d);
				StringBuilder struts = new StringBuilder();
				for (SmpCarDef.Obj o : d.body) {
					if (o.strut != null) {
						struts.append(' ').append(o.name).append("->wheel ").append(o.strut.wheel());
					}
				}
				if (struts.length() > 0) {
					System.out.println("  struts:" + struts);
				}
				is(id + " the quad's six springs and shocks follow the suspension", !"quad".equals(id) || struts.toString().split("->").length - 1 == 6);
				behaviour(id, d);
				provided(id, d);
				bars(id, d);
				if (ref != null) {
					compare(id, d, ref.getAsJsonObject(id).getAsJsonArray("poses"));
					states(id, d, ref.getAsJsonObject(id).getAsJsonArray("states"));
					lean(id, d, ref.getAsJsonObject(id).getAsJsonObject("lean"));
				}
			}
		}
	}

	/**
	 * The packs' lean chains on cars_pack's synthetic drive (true inputs, the "delta" rule): every lean variable of the
	 * car and of its part slots, tick by tick, equal to the tool's to the last digit (a relative 1e-12).
	 */
	static void lean(final String id, final SmpCarDef d, final JsonObject ref) {
		for (String run : new String[] {"corner", "stop"}) {
			SmpCarVars v = new SmpCarVars(d);
			v.forced = new HashMap<>();
			JsonArray rows = ref.getAsJsonArray(run);
			int bad = 0;
			for (int k = 0; k < rows.size() && bad < 5; k++) {
				JsonObject r = rows.get(k).getAsJsonObject();
				JsonArray in = r.getAsJsonArray("in");
				v.forced.put("lateral_acceleration", in.get(0).getAsDouble());
				v.forced.put("turn_indicator", in.get(1).getAsDouble());
				v.forced.put("acceleration", in.get(2).getAsDouble());
				v.forced.put("engine_reversed", 0.0);
				v.forced.put("pitch", 0.0);
				v.forced.put("roll", 0.0);
				v.advance(k);
				for (var e : r.entrySet()) {
					if (e.getKey().equals("in")) {
						continue;
					}
					int slot = e.getKey().equals("car") ? 0 : Integer.parseInt(e.getKey());
					for (var x : e.getValue().getAsJsonObject().entrySet()) {
						double want = x.getValue().getAsDouble(), got = slot == 0 ? v.own(x.getKey()) : v.own(x.getKey(), slot);
						if (!(Math.abs(got - want) <= 1e-12 * Math.max(1, Math.abs(want)))) {
							bad++;
							near(id + " lean " + run + " tick " + k + " " + e.getKey() + " " + x.getKey(), got, want, 1e-12 * Math.max(1, Math.abs(want)));
						}
					}
				}
			}
			is(id + " lean " + run + " matches the pack tool", bad == 0);
		}
	}

	/** The quads are exactly the pack's triangles, layer by layer. */
	static void quads(final String id, final ZipFile z, final SmpCarDef d) throws Exception {
		JsonObject j = JsonParser.parseString(new String(z.getInputStream(z.getEntry("assets/smpcars/cars/" + id + "/car.json")).readAllBytes())).getAsJsonObject().getAsJsonObject("mesh");
		byte[] bin = z.getInputStream(z.getEntry("assets/smpcars/" + j.get("bin").getAsString())).readAllBytes();
		int tris = 0, quads = 0;
		for (int i = 0; i < d.body.length; i++) {
			SmpCarDef.Mesh m = d.body[i].mesh;
			if (m == null) {
				continue;
			}
			JsonObject h = j.getAsJsonObject("objects").getAsJsonObject(d.body[i].name);
			if (h == null) {
				continue;                                  // (shares another object's mesh)
			}
			int at = h.get("i").getAsInt(), q = 0;
			JsonArray layers = h.has("layers") ? h.getAsJsonArray("layers") : null;
			for (int k = 0; k < m.layers.length; k++) {
				java.util.TreeMap<String, Integer> want = new java.util.TreeMap<>(), got = new java.util.TreeMap<>();
				int n = layers == null ? h.get("tris").getAsInt() : layers.get(k).getAsInt();
				for (int t = 0; t < n; t++, at += 6) {
					want.merge(turn(bin[at] & 255 | (bin[at + 1] & 255) << 8, bin[at + 2] & 255 | (bin[at + 3] & 255) << 8,
						bin[at + 4] & 255 | (bin[at + 5] & 255) << 8), 1, Integer::sum);
				}
				for (int e = q + m.layers[k]; q < e; q++) {
					got.merge(turn(m.quad[q * 4], m.quad[q * 4 + 1], m.quad[q * 4 + 2]), 1, Integer::sum);
					if (m.quad[q * 4 + 3] != m.quad[q * 4 + 2]) {
						got.merge(turn(m.quad[q * 4 + 2], m.quad[q * 4 + 3], m.quad[q * 4]), 1, Integer::sum);
					}
				}
				is(id + " " + d.body[i].name + " layer " + k + " same triangles", want.equals(got));
				tris += n;
				quads += m.layers[k];
			}
		}
		System.out.println("  body: " + tris + " triangles as " + quads + " quads");
	}

	/** Each masked mesh draws exactly the triangles its mask keeps (§ Pack "Drawn-triangle masks"), layer by layer. */
	static void masked(final String id, final ZipFile z, final SmpCarDef d) throws Exception {
		JsonObject car = JsonParser.parseString(new String(z.getInputStream(z.getEntry("assets/smpcars/cars/" + id + "/car.json")).readAllBytes())).getAsJsonObject();
		JsonObject masks = car.has("masks") ? car.getAsJsonObject("masks") : new JsonObject();
		int entries = 0, hidden = 0;
		for (SmpCarDef.Obj o : d.body) {
			if (o.mesh == null || !masks.has(o.name)) {
				is(id + " " + o.name + " no mask, no masked copies", o.masked == null);
				continue;
			}
			for (var e : masks.getAsJsonArray(o.name)) {
				JsonObject m = e.getAsJsonObject();
				byte[] bits = java.util.Base64.getDecoder().decode(m.get("drawn").getAsString());
				for (var t : m.getAsJsonArray("textures")) {
					SmpCarDef.Mesh got = SmpCarDef.mesh(o, t.getAsString());
					int from = 0, q = 0;
					for (int k = 0; k < o.mesh.triLayers.length; k++) {
						java.util.TreeMap<String, Integer> want = new java.util.TreeMap<>(), have = new java.util.TreeMap<>();
						for (int tr = from; tr < from + o.mesh.triLayers[k]; tr++) {
							if ((bits[tr >> 3] >> (tr & 7) & 1) != 0) {
								want.merge(turn(o.mesh.tri[tr * 3], o.mesh.tri[tr * 3 + 1], o.mesh.tri[tr * 3 + 2]), 1, Integer::sum);
							} else {
								hidden++;
							}
						}
						for (int e2 = q + got.layers[k]; q < e2; q++) {
							have.merge(turn(got.quad[q * 4], got.quad[q * 4 + 1], got.quad[q * 4 + 2]), 1, Integer::sum);
							if (got.quad[q * 4 + 3] != got.quad[q * 4 + 2]) {
								have.merge(turn(got.quad[q * 4 + 2], got.quad[q * 4 + 3], got.quad[q * 4]), 1, Integer::sum);
							}
						}
						is(id + " " + o.name + " in " + t.getAsString() + " layer " + k + " draws its mask", want.equals(have));
						from += o.mesh.triLayers[k];
					}
					is(id + " " + o.name + " shares the vertices", got.pos == o.mesh.pos);
				}
				entries++;
			}
		}
		System.out.println("  masks: " + entries + " body entries, " + hidden + " triangles left out");
	}

		/** A triangle's corners from its smallest on: the same winding always reads the same. */
	static String turn(final int a, final int b, final int c) {
		return a <= b && a <= c ? a + "," + b + "," + c : b <= c && b <= a ? b + "," + c + "," + a : c + "," + a + "," + b;
	}

	/**
	 * What each car's driver holds, pinned: the quad has handlebars (on the grips through the whole steering range), every
	 * other launch car a steering wheel (hands go with the rim up to about 70 degrees). SmpCarScene.BARS tells them by the
	 * steering ratio; a new car or a pack change that flips one fails here, not silently in the riders sheet.
	 */
	static void bars(final String id, final SmpCarDef d) {
		SmpCarVars v = new SmpCarVars(d);
		SmpCarScene s = new SmpCarScene(d);
		v.advance(0);
		s.pose(v);
		SmpCarScene.Wheel w = s.wheel();
		is(id + " has something to steer with", w != null);
		if (w != null) {
			System.out.printf("  steering: %s, radius %.3f, the hands %.3f from the turning centre towards the driver%n", w.bars() ? "handlebars" : "wheel", w.radius(), w.front());
			// the hands hold the wheel itself: each hold point within 0.15 of one of the wheel's own vertices (the packs'
			// rims are boxes; the thunderclap's turning centre is 0.53 from its rim, at the column's foot)
			for (int side = 0; side < 2; side++) {
				Vector3f h = new Vector3f();
				w.hold(side == 0, h);
				float[] q = w.item().obj.mesh.pos;
				double best = 1e9;
				for (int k = 0; k < q.length; k += 3) {
					best = Math.min(best, Math.sqrt((q[k] - h.x) * (q[k] - h.x) + (q[k + 1] - h.y) * (q[k + 1] - h.y) + (q[k + 2] - h.z) * (q[k + 2] - h.z)));
				}
				System.out.printf("    %s hand %.3f from the wheel's nearest vertex%n", side == 0 ? "left" : "right", best);
				is(id + (side == 0 ? " left" : " right") + " hand on the wheel (" + best + ")", best < 0.15);
			}
			is(id + (w.bars() ? " has handlebars" : " has a steering wheel") + ", as pinned", w.bars() == "quad".equals(id));
		}
	}

	/** Handlebars (and what is fixed to them) turn exactly as far as the front wheels are drawn steered. */
	static void bars(final String what, final SmpCarDef d, final SmpCarVars v, final SmpCarScene.Item i) {
		for (SmpCarAnim.Op o : i.obj.ops) {
			if (o.type == SmpCarAnim.ROT && "rudder".equals(o.var)) {
				near(what + " turned as far as the front wheels", SmpCarAnim.amount(o, SmpCarAnim.value(o, v, 0), o.len), v.frontAngle(), 1e-9);
			}
		}
	}

	/**
	 * Something fixed to the handlebars (the quad's levers, after: steering): its own motion on the bars must be the
	 * pack's, the bars themselves turning with the front wheels (bars()). False = not on bars, compare as usual.
	 */
	static boolean onBars(final String at, final String key, final SmpCarDef d, final SmpCarScene s, final SmpCarScene.Item i,
			final Map<String, SmpCarScene.Item> got, final JsonArray items, final double tol) {
		if (d.bars <= 0 || i.part != null || i.obj.after < 0) {
			return false;
		}
		String pk = i.slot + " " + d.body[i.obj.after].name;
		SmpCarScene.Item parent = got.get(pk);
		if (parent == null || !s.steering(parent)) {
			return false;
		}
		Matrix4f want = null, parentRef = null;
		for (var je : items) {
			JsonArray b = je.getAsJsonArray();
			String k2 = b.get(0).getAsInt() + " " + b.get(1).getAsString();
			if (k2.equals(key) || k2.equals(pk)) {
				Matrix4f mm = new Matrix4f();
				for (int r = 0; r < 3; r++) {
					for (int c = 0; c < 4; c++) {
						mm.set(c, r, (float) b.get(2 + r * 4 + c).getAsDouble());
					}
				}
				if (k2.equals(key)) {
					want = mm;
				} else {
					parentRef = mm;
				}
			}
		}
		is(at + key + " its bars in the reference", want != null && parentRef != null);
		if (want != null && parentRef != null) {
			Matrix4f rel = new Matrix4f(parent.m).invert().mul(i.m), relRef = parentRef.invert().mul(want);
			for (int r = 0; r < 3; r++) {
				for (int c = 0; c < 4; c++) {
					near(at + key + " on its bars m" + r + c, rel.get(c, r), relRef.get(c, r), tol);
				}
			}
		}
		return true;
	}

	/** Every variable a car's animations read has a provider (doors are switches). */
	static void provided(final String id, final SmpCarDef d) {
		SmpCarVars v = new SmpCarVars(d);
		SmpCarVars.UNKNOWN.clear();
		SmpCarScene s = new SmpCarScene(d);
		for (int t = 0; t < 60; t++) {
			v.advance(t);
			s.pose(v);
		}
		is(id + " unprovided variables " + SmpCarVars.UNKNOWN, SmpCarVars.UNKNOWN.isEmpty());
	}

	/** What a car must do whatever its pack says: wheels roll forwards, steer to the asked angle and travel. */
	static void behaviour(final String id, final SmpCarDef d) {
		SmpCarVars v = new SmpCarVars(d);
		SmpCarScene s = new SmpCarScene(d);
		v.advance(0);
		s.pose(v);
		Vector3f[] top = new Vector3f[d.wheels.length], hub = new Vector3f[top.length];
		Matrix4f[] rest = new Matrix4f[top.length];
		for (int i = 0; i < top.length; i++) {
			rest[i] = new Matrix4f(wheel(s, d.wheels[i].slot).m);
			hub[i] = rest[i].transformPosition(new Vector3f());
			near(id + " hub height " + i, hub[i].y, d.wheels[i].pos[1]);
			top[i] = rest[i].invert(new Matrix4f()).transformPosition(new Vector3f(hub[i]).add(0, 0.4f, 0));
		}
		for (int i = 0; i < top.length; i++) {
			v.wheelSpin[i] = 10;
			v.wheelTravel[i] = 0.1 * (i + 1);
		}
		s.pose(v);
		for (int i = 0; i < top.length; i++) {
			Vector3f t = wheel(s, d.wheels[i].slot).m.transformPosition(new Vector3f(top[i]));
			is(id + " wheel " + i + " rolls forwards: its top moves to the front (" + (t.z - hub[i].z) + ")", t.z - hub[i].z > 0.05);
			near(id + " wheel " + i + " travel", wheel(s, d.wheels[i].slot).m.transformPosition(new Vector3f()).y, hub[i].y + 0.1 * (i + 1));
			for (SmpCarScene.Item it : s.items) {
				if (it.part == null && it.obj.strut != null && it.obj.strut.wheel() == i) {
					strut(id + " travel " + (0.1 * (i + 1)), s, d, v, it);
				}
			}
			v.wheelSpin[i] = 0;
			v.wheelTravel[i] = 0;
		}
		// steering: the angle asked for, wheel by wheel
		for (double deg : new double[] {-35, 0, 20, 35}) {
			for (int i = 0; i < top.length; i++) {
				v.wheelSteer[i] = deg + i;
			}
			s.pose(v);
			for (int i = 0; i < top.length; i++) {
				if (d.wheels[i].steer != 0) {
					Matrix4f turn = new Matrix4f(wheel(s, d.wheels[i].slot).m).mul(rest[i].invert(new Matrix4f()));
					Vector3f nose = turn.transformDirection(new Vector3f(0, 0, 1));
					near(id + " wheel " + i + " steers " + (deg + i) + " to the right", Math.toDegrees(Math.atan2(-nose.x, nose.z)), deg + i, 1e-2);
				}
			}
		}
		// a flat tyre lets its rim down
		v.wheelFlat[0] = true;
		s.pose(v);
		is(id + " flat", wheel(s, d.wheels[0].slot).m.transformPosition(new Vector3f()).y < hub[0].y - 0.1);
		// the driver sits on the left, ahead of the back axle, below the roof
		Matrix4f seat = new Matrix4f();
		s.seat(0, v, seat);
		Vector3f at = seat.transformPosition(new Vector3f());
		is(id + " driver inside", d.seats[0].driver && at.x >= -0.01 && at.x < d.max[0] && at.z > 0 && at.y < d.max[1]);
	}

	/**
	 * A spring or shock (SmpCarDef.Strut): its lower end on its wheel's hub as the suspension moved it, its upper end
	 * where the body object carries it, and every point between stretched along its axis only (its width kept).
	 */
	static void strut(final String what, final SmpCarScene s, final SmpCarDef d, final SmpCarVars v, final SmpCarScene.Item i) {
		float[][] e = SmpCarDef.Strut.ends(i.obj.mesh);
		Matrix4f tilt = new Matrix4f();
		SmpCarAnim.apply(i.obj.strut.fixed(), v, 0, tilt, false, null);
		Vector3f lo = tilt.transformPosition(new Vector3f(e[0][0], e[0][1], e[0][2]));
		Vector3f hi = tilt.transformPosition(new Vector3f(e[1][0], e[1][1], e[1][2]));
		int w = i.obj.strut.wheel();
		double up = v.wheelTravel[w] - (v.wheelFlat[w] && d.wheels[w].part != null
			? (d.wheels[w].part.height - d.wheels[w].part.flatHeight) * d.wheels[w].scaleY / 2 : 0);
		Matrix4f bodyM = null;
		for (SmpCarScene.Item b : s.items) {
			if (b.part == null && "body".equals(b.obj.name)) {
				bodyM = b.m;
			}
		}
		Vector3f hiWant = bodyM == null ? new Vector3f(hi) : bodyM.transformPosition(new Vector3f(hi));
		Vector3f loGot = i.m.transformPosition(new Vector3f(e[0][0], e[0][1], e[0][2]));
		Vector3f hiGot = i.m.transformPosition(new Vector3f(e[1][0], e[1][1], e[1][2]));
		near(what + " lower end x", loGot.x, lo.x);
		near(what + " lower end y (on the hub)", loGot.y, lo.y + up);
		near(what + " lower end z", loGot.z, lo.z);
		near(what + " upper end x (on the body)", hiGot.x, hiWant.x);
		near(what + " upper end y", hiGot.y, hiWant.y);
		near(what + " upper end z", hiGot.z, hiWant.z);
		// across the axis nothing stretches: a unit step across the rest axis stays a unit step
		Vector3f a = new Vector3f(hi).sub(lo).normalize(), across = new Vector3f(a).cross(0, 0, 1);
		if (across.lengthSquared() < 1e-6f) {
			across.set(a).cross(1, 0, 0);
		}
		across.normalize();
		Matrix4f noTilt = new Matrix4f(i.m).mul(new Matrix4f(tilt).invert());
		near(what + " width kept", noTilt.transformDirection(new Vector3f(across)).length(), 1, 1e-4);
	}

	static SmpCarScene.Item wheel(final SmpCarScene s, final int slot) {
		for (SmpCarScene.Item i : s.items) {
			if (i.slot == slot && i.obj.kind == SmpCarDef.SOLID) {
				return i;
			}
		}
		throw new IllegalStateException("no wheel in slot " + slot);
	}

	/** Whole states from cars_pack.py: the modifiers' results after one tick, every object, light and gauge piece. */
	static void states(final String id, final SmpCarDef d, final JsonArray states) {
		for (var se : states) {
			JsonObject st = se.getAsJsonObject();
			String at = id + " " + st.get("name").getAsString() + " ";
			SmpCarVars v = new SmpCarVars(d);
			v.forced = new HashMap<>();
			for (var x : st.getAsJsonObject("values").entrySet()) {
				if (x.getKey().startsWith("door_")) {
					v.switches.put(x.getKey(), x.getValue().getAsDouble());
				} else {
					v.forced.put(x.getKey(), x.getValue().getAsDouble());
				}
			}
			v.advance(st.get("tick").getAsDouble());          // runs one tick of the modifiers ...
			v.advance(st.get("tick").getAsDouble() + 0.9999999);   // ... which are blended in until the next
			for (var x : st.getAsJsonObject("mods").entrySet()) {
				String[] k = x.getKey().split(" ");
				double want = x.getValue().getAsDouble();
				near(at + "modifier " + x.getKey(), v.get(k[1], Integer.parseInt(k[0])), want, 1e-4 * Math.max(1, Math.abs(want)));
			}
			SmpCarScene s = new SmpCarScene(d);
			s.pose(v);
			Map<String, SmpCarScene.Item> got = new HashMap<>();
			for (SmpCarScene.Item i : s.items) {
				got.put(i.slot + " " + i.obj.name, i);
			}
			JsonArray items = st.getAsJsonArray("items");
			for (var ie : items) {
				JsonArray a = ie.getAsJsonArray();
				String key = a.get(0).getAsInt() + " " + a.get(1).getAsString();
				SmpCarScene.Item i = got.get(key);
				is(at + key + " drawn", i != null);
				if (i != null && i.obj.strut != null && i.part == null) {
					strut(at + key, s, d, v, i);                  // ours follows the real suspension, not the pack's pitch
					continue;
				}
				if (i != null && d.bars > 0 && i.part == null && s.steering(i)) {
					bars(at + key, d, v, i);                      // ours turn with the front wheels, not the pack's ratio
					continue;
				}
				if (i != null && onBars(at, key, d, s, i, got, items, 5e-4)) {
					near(at + key + " alpha", i.obj.blend ? i.alpha : 1, a.get(14).getAsDouble(), 1e-3);
					continue;
				}
				for (int n = 0; i != null && n < 12; n++) {
					near(at + key + " m" + n, i.m.get(n % 4, n / 4), a.get(2 + n).getAsDouble(), 5e-4);
				}
				if (i != null) {
					near(at + key + " alpha", i.obj.blend ? i.alpha : 1, a.get(14).getAsDouble(), 1e-3);
				}
			}
			is(at + "nothing extra drawn: " + got.size() + " / " + items.size(), got.size() == items.size());
			for (var x : st.getAsJsonObject("lights").entrySet()) {
				SmpCarScene.Item i = got.get(x.getKey());
				if (i == null) {
					continue;                                      // a lamp in a hidden object
				}
				JsonArray a = x.getValue().getAsJsonArray();
				near(at + x.getKey() + " brightness", Math.min(1, i.light), a.get(3).getAsDouble(), 1e-3);
				for (int k = 0; k < 3 && i.light > 0; k++) {
					near(at + x.getKey() + " colour " + k, i.rgb[k], a.get(k).getAsDouble(), 2e-3);
				}
			}
			for (SmpCarScene.Item i : s.items) {
				is(at + i.slot + " " + i.obj.name + " dark", i.light <= 0.051 || st.getAsJsonObject("lights").has(i.slot + " " + i.obj.name));
			}
			// the pack's gauges as the tool places them (the reference turns handlebar gauges by the pack's ratio); ours
			// turn with the front wheels, checked after
			double keepBars = d.bars;
			d.bars = 0;
			s.gauges(v);
			d.bars = keepBars;
			for (SmpCarDef.Gauge g : d.bars > 0 ? d.gauges : new SmpCarDef.Gauge[0]) {
				for (SmpCarAnim.Op o : g.ops) {
					if (o.type == SmpCarAnim.ROT && "rudder".equals(o.var)) {
						near(at + "a gauge on the bars turned as far as the front wheels", SmpCarAnim.amount(o, SmpCarAnim.value(o, v, 0), o.len), v.frontAngle(), 1e-9);
					}
				}
			}
			JsonArray want = st.getAsJsonArray("gauges");
			is(at + "gauge pieces " + s.pieces.size() + " / " + want.size(), s.pieces.size() == want.size());
			for (int i = 0; i < Math.min(want.size(), s.pieces.size()); i++) {
				JsonObject w = want.get(i).getAsJsonObject();
				SmpCarScene.Piece p = s.pieces.get(i);
				String key = at + "gauge " + i + " ";
				is(key + "lit", p.lit == w.get("lit").getAsBoolean());
				is(key + "layer", p.layer == w.get("layer").getAsInt());
				is(key + "overlay", p.dial.overlay == w.get("overlay").getAsBoolean());
				for (int n = 0; n < 12; n++) {
					near(key + "m" + n, p.m.get(n % 4, n / 4), w.getAsJsonArray("m").get(n).getAsDouble(), 2e-4);
				}
				if (w.has("text")) {
					is(key + "prints " + p.text + ", want " + w.get("text"), w.get("text").getAsString().equals(p.text));
				} else {
					for (int n = 0; n < 8; n++) {
						near(key + "uv" + n, p.uv[n], w.getAsJsonArray("uv").get(n).getAsDouble(), 0.02);
					}
				}
			}
		}
	}

	/** Reference poses from cars_pack.scene: [{set: {input: value}, items: [[slot, object, 12 matrix numbers]], lights: [...]}]. */
	static void compare(final String id, final SmpCarDef d, final JsonArray poses) {
		for (var pe : poses) {
			JsonObject pose = pe.getAsJsonObject();
			SmpCarVars v = new SmpCarVars(d);
			for (var x : pose.getAsJsonObject("doors").entrySet()) {
				v.switches.put(x.getKey(), x.getValue().getAsDouble());
			}
			v.rudder = pose.get("rudder").getAsDouble();
			v.headlight = v.leftSignal = v.rightSignal = pose.get("lights").getAsBoolean();
			v.ignition = pose.get("lights").getAsBoolean();
			v.brake = v.headlight ? 1 : 0;
			SmpCarScene s = new SmpCarScene(d);
			s.pose(v);                              // before any tick: no modifier has run, as in the reference
			Map<String, SmpCarScene.Item> got = new HashMap<>();
			for (SmpCarScene.Item i : s.items) {
				got.put(i.slot + " " + i.obj.name, i);
			}
			String at = id + " " + pose.get("name").getAsString() + " ";
			int seen = 0;
			for (var ie : pose.getAsJsonArray("items")) {
				JsonArray a = ie.getAsJsonArray();
				String key = a.get(0).getAsInt() + " " + a.get(1).getAsString();
				SmpCarScene.Item i = got.get(key);
				is(at + key + " drawn", i != null);
				if (i == null) {
					continue;
				}
				seen++;
				if (d.bars > 0 && i.part == null && s.steering(i)) {
					bars(at + key, d, v, i);                      // ours turn with the front wheels, not the pack's ratio
					continue;
				}
				if (onBars(at, key, d, s, i, got, pose.getAsJsonArray("items"), 2e-4)) {
					continue;
				}
				for (int r = 0; r < 3; r++) {
					for (int c = 0; c < 4; c++) {
						near(at + key + " m" + r + c, i.m.get(c, r), a.get(2 + r * 4 + c).getAsDouble(), 2e-4);
					}
				}
			}
			is(at + "nothing extra drawn: " + got.size() + " / " + seen, got.size() == seen);
		}
	}

	public static void main(final String[] args) throws Exception {
		if (args[0].equals("unit")) {
			unit();
		} else {
			pack(args[1], args.length > 2 ? args[2] : null);
		}
		System.out.println(checks + " checks, " + bad + " bad");
		System.out.println(bad == 0 ? "OK" : "FAILED");
		System.exit(bad == 0 ? 0 : 1);
	}
}
