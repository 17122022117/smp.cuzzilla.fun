package net.minecraft.client.web.smp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipFile;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.VarArgFunction;

/**
 * The gun lab: every gun's real scripts, animations and timings on the client's own action code (SmpGunActions +
 * SmpGunMachine + SmpLua), in a plain JVM. client/test/test_gunlab.py builds and runs it.
 *
 *   java GunLab pack.zip gun-actions.json diff      each script on SmpLua and on TaCZ's own Lua: same calls, same poses
 *   java GunLab pack.zip gun-actions.json matrix    every pair of actions at many moments: nothing swallowed, nothing stuck,
 *                                                   no jump in the picture
 */
public final class GunLab {
	static ZipFile zip;
	static JsonObject timings, meta;
	static int problems;

	private static final Map<String, String> TEXT = new HashMap<>();
	private static final Map<String, Set<String>> BONES = new HashMap<>();

	static String text(final String name) {
		return TEXT.computeIfAbsent(name, n -> {
			try {
				var e = zip.getEntry("assets/smpguns/" + n);
				return e == null ? null : new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
	}

	static Set<String> bones(final String id) {
		return BONES.computeIfAbsent(id, i -> {
			Set<String> out = new HashSet<>();
			json("geo/" + i + ".json").getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones")
				.forEach(b -> out.add(b.getAsJsonObject().get("name").getAsString()));
			return out;
		});
	}

	static JsonObject json(final String name) {
		JsonReader r = new JsonReader(new StringReader(text(name)));
		r.setLenient(true);
		return JsonParser.parseReader(r).getAsJsonObject();
	}

	static void problem(final String what) {
		problems++;
		if (problems <= 400) {
			System.out.println("PROBLEM " + what);
		}
	}

	/** One gun in hand, the world simulated: 60 frames a second, a server that agrees at once. */
	static final class Sim implements SmpGunActions.Env, SmpGunMachine.View {
		final String id;
		final SmpGunActions a;
		final SmpGunMachine m;
		final SmpGunActions.Keys k = new SmpGunActions.Keys();
		final Map<String, SmpGunAnim> anims;
		final SmpLua.Table params;
		long now = 1_000_000;
		int ammo, cap = 10, reserve = 999, shots, reloads, dry, level, shells, cancels;
		boolean auto, scoped;
		long interval = 200, shotBefore;
		float walk;
		final List<String> sounds = new ArrayList<>();

		Sim(final String id, final boolean luaj, final int ammo, final int level, final boolean scoped, final Map<String, SmpGunAnim> anims) {
			this.id = id;
			this.ammo = ammo;
			this.level = level;
			this.scoped = scoped;
			this.anims = anims;
			JsonObject t = timings.getAsJsonObject(id);
			a = new SmpGunActions(SmpGunNet_timing(t), this, now, false);
			if (a.t.reload.containsKey("feed_0") && cap > 1 && (id.equals("rpg7") || id.equals("m320"))) {
				cap = 1;
			}
			if (id.equals("db_short")) {
				cap = 2;
			}
			this.ammo = Math.min(ammo, cap);
			if (a.t.manual()) {
				interval = 1200;
			}
			JsonObject mt = meta.getAsJsonObject(id);
			params = new SmpLua.Table();
			for (Map.Entry<String, JsonElement> e : mt.getAsJsonObject("params").entrySet()) {
				params.rawSet(e.getKey(), e.getValue().getAsDouble());
			}
			String script = mt.get("script").getAsString();
			SmpLua.Table root = luaj ? Luaj.load(script) : load(script);
			m = new SmpGunMachine(root, anims, bones(id), this);
			m.trace = new ArrayList<>();
			m.start(now * 1_000_000);
		}

		void frame() {
			now += 16;
			if (k.sprinting && !a.maySprint(now, k)) {
				k.sprinting = false;
			}
			a.frame(now, k);
			k.presses = 0;
			walk += k.sprinting ? 0.09f : k.moving ? 0.07f : 0;
			m.update(now * 1_000_000);
		}

		void run(final long ms) {
			for (long end = now + ms; now < end;) {
				frame();
			}
		}

		public int ammo() {
			return ammo;
		}

		public int reserve() {
			return reserve;
		}

		public int cap() {
			return cap;
		}

		public void fed(final int rounds) {
			ammo += rounds;
			reserve -= rounds;
		}

		public long intervalMs() {
			return interval;
		}

		public boolean auto() {
			return auto;
		}

		public boolean worn() {
			return false;
		}

		public int magLevel() {
			return level;
		}

		public boolean scoped() {
			return scoped;
		}

		public void shoot() {
			ammo--;
			shots++;
		}

		public void dryFire() {
			dry++;
		}

		public void reload() {
			reloads++;
		}

		public void cancelReload() {
			cancels++;
		}

		public void trigger(final String input) {
			m.trigger(input);
		}

		public boolean handsFree() {
			return m.handsFree();
		}

		public void sound(final String name) {
			sounds.add(name);
		}

		public void timedSound(final String id) {
			sounds.add(id);
		}

		public boolean bulletInBarrel() {
			return a.hasBarrelRound();
		}

		public int ammoCount() {
			return a.magazine();
		}

		public int maxAmmo() {
			return a.magazineCap();
		}

		public boolean hasAmmoToConsume() {
			return reserve > 0;
		}

		public int fireMode() {
			return a.shownAuto() ? SmpGunMachine.AUTO : SmpGunMachine.SEMI;
		}

		public float aimProgress() {
			return a.aim();
		}

		public boolean aiming() {
			return a.aiming();
		}

		public long shootInterval() {
			return interval;
		}

		public long shootCoolDown() {
			return a.shootCoolDown(now);
		}

		public long lastShot() {
			return a.lastShot();
		}

		public int reloadState() {
			return a.reloadState(now);
		}

		public boolean input(final int which) {
			return which == 0 && (k.moving || k.sprinting);
		}

		public boolean onGround() {
			return true;
		}

		public boolean crouching() {
			return false;
		}

		public boolean canSlide() {
			return false;
		}

		public float walkDist() {
			return walk;
		}

		public String attachment(final String type) {
			return type.equals("SCOPE") && scoped ? "tacz:scope_acog_ta31" : "tacz:empty";
		}

		public SmpLua.Table params() {
			return params;
		}

		public void popShell(final int port) {
			shells++;
		}
	}

	static SmpGunActions.Timing SmpGunNet_timing(final JsonObject t) {
		return SmpGunTiming.parse(t);
	}

	static double seed;

	static double random() {
		seed = (seed * 16807 + 11) % 2147483647;
		return seed / 2147483647;
	}

	static SmpLua.Table load(final String script) {
		SmpLua lua = new SmpLua(n -> text("lua/" + n.replaceFirst("^tacz_", "") + ".lua"));
		SmpGunMachine.constants(lua);
		((SmpLua.Table) lua.globals.raw("math")).rawSet("random", (SmpLua.Fn) a -> new Object[] {rnd(a)});
		return (SmpLua.Table) lua.run(script, text("lua/" + script + ".lua"));
	}

	private static Double rnd(final Object[] a) {
		if (a.length == 0) {
			return random();
		}
		double lo = a.length > 1 ? (Double) a[0] : 1, hi = (Double) a[a.length > 1 ? 1 : 0];
		return lo + Math.floor(random() * (hi - lo + 1));
	}

	/** TaCZ's Lua library behind our Table, so the same machine runs a script on either. */
	static final class Luaj {
		static SmpLua.Table load(final String script) {
			org.luaj.vm2.Globals g = new org.luaj.vm2.Globals();
			g.load(new org.luaj.vm2.lib.BaseLib());
			g.load(new org.luaj.vm2.lib.PackageLib());
			g.load(new org.luaj.vm2.lib.Bit32Lib());
			g.load(new org.luaj.vm2.lib.TableLib());
			g.load(new org.luaj.vm2.lib.StringLib());
			g.load(new org.luaj.vm2.lib.MathLib());
			org.luaj.vm2.LoadState.install(g);
			org.luaj.vm2.compiler.LuaC.install(g);
			SmpLua names = new SmpLua(n -> null);
			SmpGunMachine.constants(names);
			for (Object k : names.globals.keys()) {
				if (((String) k).equals(((String) k).toUpperCase()) && !k.equals("_G")) {
					g.set((String) k, lua(names.globals.raw(k)));
				}
			}
			g.get("math").set("random", new VarArgFunction() {
				@Override
				public Varargs invoke(final Varargs v) {
					Object[] a = new Object[v.narg()];
					for (int i = 0; i < a.length; i++) {
						a[i] = v.arg(i + 1).todouble();
					}
					return LuaValue.valueOf(rnd(a));
				}
			});
			Map<String, LuaValue> loaded = new HashMap<>();
			g.set("require", new VarArgFunction() {
				@Override
				public Varargs invoke(final Varargs v) {
					String n = v.arg1().tojstring().replaceFirst("^tacz_", "");
					if (!loaded.containsKey(n)) {
						loaded.put(n, g.load(text("lua/" + n + ".lua"), n).call());
					}
					return loaded.get(n);
				}
			});
			return (SmpLua.Table) java(g.load(text("lua/" + script + ".lua"), script).call());
		}

		static final class Proxy extends SmpLua.Table {
			final LuaTable t;

			Proxy(final LuaTable t) {
				this.t = t;
			}

			@Override
			Object get(final Object key) {
				return java(t.get(lua(key)));
			}

			@Override
			int length() {
				return t.length();
			}
		}

		static Object java(final LuaValue v) {
			return v.isnil() ? null : v.isboolean() ? (Object) v.toboolean() : v.type() == LuaValue.TNUMBER ? (Object) v.todouble()
				: v.type() == LuaValue.TSTRING ? v.tojstring() : v instanceof LuaTable t ? new Proxy(t)
				: v.isfunction() ? (SmpLua.Fn) a -> {
					LuaValue[] args = new LuaValue[a.length];
					for (int i = 0; i < a.length; i++) {
						args[i] = lua(a[i]);
					}
					Varargs r = v.invoke(LuaValue.varargsOf(args));
					Object[] out = new Object[r.narg()];
					for (int i = 0; i < out.length; i++) {
						out[i] = java(r.arg(i + 1));
					}
					return out;
				} : v;
		}

		static final Map<SmpLua.Host, LuaTable> HOSTS = new java.util.WeakHashMap<>();

		static LuaValue lua(final Object o) {
			if (o == null) {
				return LuaValue.NIL;
			}
			if (o instanceof Boolean b) {
				return LuaValue.valueOf(b);
			}
			if (o instanceof Number n) {
				return LuaValue.valueOf(n.doubleValue());
			}
			if (o instanceof String s) {
				return LuaValue.valueOf(s);
			}
			if (o instanceof Proxy p) {
				return p.t;
			}
			if (o instanceof SmpLua.Table t) {
				LuaTable out = new LuaTable();
				t.keys().forEach(k -> out.set(lua(k), lua(t.raw(k))));
				return out;
			}
			if (o instanceof SmpLua.Host h) {
				return HOSTS.computeIfAbsent(h, x -> {
					LuaTable t = new LuaTable(), mt = new LuaTable();
					mt.set("__index", new VarArgFunction() {
						@Override
						public Varargs invoke(final Varargs v) {
							String method = v.arg(2).tojstring();
							return new VarArgFunction() {
								@Override
								public Varargs invoke(final Varargs c) {
									Object[] a = new Object[Math.max(0, c.narg() - 1)];
									for (int i = 0; i < a.length; i++) {
										a[i] = java(c.arg(i + 2));
									}
									return lua(SmpLua.toLua(h.call(method, a)));
								}
							};
						}
					});
					t.setmetatable(mt);
					return t;
				});
			}
			throw new IllegalArgumentException("to lua: " + o.getClass());
		}
	}

	// ------------------------------------------------------------------ the actions a player can do

	interface Act {
		void start(Sim s);
	}

	static final Map<String, Act> START = new TreeMap<>(), STOP = new TreeMap<>();

	static {
		START.put("shoot", s -> s.k.presses = 1);
		START.put("hold_fire", s -> {
			s.k.presses = 1;
			s.k.fire = true;
		});
		START.put("reload", s -> s.a.reload());
		START.put("inspect", s -> s.a.inspect(s.now));
		START.put("aim", s -> s.k.aim = true);
		START.put("sprint", s -> s.k.sprinting = s.a.maySprint(s.now, s.k));
		START.put("walk", s -> s.k.moving = true);
		START.put("fire_select", s -> {
			s.auto = !s.auto;
			s.a.fireSelect(s.now);
		});
		STOP.put("hold_fire", s -> s.k.fire = false);
		STOP.put("aim", s -> s.k.aim = false);
		STOP.put("sprint", s -> s.k.sprinting = false);
		STOP.put("walk", s -> s.k.moving = false);
	}

	static Map<String, SmpGunAnim> anims(final String id) {
		Map<String, SmpGunAnim> m = new HashMap<>();
		JsonObject d = json("display/" + id + ".json");
		if (d.has("use_default_animation")) {
			m.putAll(SmpGunAnim.parseAll(json("anim/" + d.get("use_default_animation").getAsString() + "_default.json")));
		}
		m.putAll(SmpGunAnim.parseAll(json("anim/" + id + ".json")));
		return m;
	}

	static String pose(final SmpGunMachine m) {
		StringBuilder b = new StringBuilder();
		new TreeMap<>(m.bones).forEach((n, p) -> b.append(n).append(p.x).append(',').append(p.y).append(',').append(p.z).append(',')
			.append(p.sx).append(',').append(p.q));
		return b.append(m.camera).append(m.holdMove).append(m.holdTurn).append(m.extraMag).append(m.hideCrosshair).toString();
	}

	static void diff(final String id) {
		Map<String, SmpGunAnim> anims = anims(id);
		int frames = 0;
		java.util.Random r = new java.util.Random(id.hashCode());
		for (int round = 0; round < 12; round++) {
			int ammo = round % 3 == 0 ? 0 : 1 + r.nextInt(10), level = round % 4;
			boolean scoped = r.nextBoolean();
			seed = round + 1;
			Sim a = new Sim(id, false, ammo, level, scoped, anims);
			double after = seed;
			seed = round + 1;
			Sim b = new Sim(id, true, ammo, level, scoped, anims);
			double sa = after, sb = seed;
			List<String> names = new ArrayList<>(START.keySet());
			for (int i = 0; i < 900; i++) {
				if (r.nextInt(14) == 0) {
					String n = names.get(r.nextInt(names.size()));
					boolean stop = STOP.containsKey(n) && r.nextBoolean();
					(stop ? STOP : START).get(n).start(a);
					(stop ? STOP : START).get(n).start(b);
				}
				seed = sa;
				a.frame();
				sa = seed;
				seed = sb;
				b.frame();
				sb = seed;
				frames++;
				if (!a.m.trace.equals(b.m.trace) || !pose(a.m).equals(pose(b.m))) {
					problem(id + " round " + round + " frame " + i + ": the two Lua engines differ\n  ours " + a.m.trace + "\n  luaj " + b.m.trace);
					return;
				}
			}
		}
		System.out.println(id + ": " + frames + " frames the same on both engines");
	}

	// ------------------------------------------------------------------ matrix

	/** How far the picture moves in a frame: the largest hand / gun bone move (pixels) and turn (degrees). */
	static boolean WHY;

	static double[] jump(final Map<String, float[]> before, final SmpGunMachine m) {
		double move = 0, turn = 0;
		String who = "";
		for (Map.Entry<String, SmpGunMachine.BonePose> e : m.bones.entrySet()) {
			SmpGunMachine.BonePose p = e.getValue();
			float[] o = before.get(e.getKey());
			float[] n = {p.x, p.y, p.z, p.q.x, p.q.y, p.q.z, p.q.w};
			if (o != null && BIG.contains(e.getKey())) {
				double d = Math.sqrt((n[0] - o[0]) * (n[0] - o[0]) + (n[1] - o[1]) * (n[1] - o[1]) + (n[2] - o[2]) * (n[2] - o[2])) * 16;
				double dot = Math.abs(n[3] * o[3] + n[4] * o[4] + n[5] * o[5] + n[6] * o[6]);
				double deg = Math.toDegrees(2 * Math.acos(Math.min(1, dot)));
				if (WHY && (d > 5 || deg > 20)) {
					System.out.printf("  %s %.1f px %.0f deg, last %s%n", e.getKey(), d, deg, m.trace.subList(Math.max(0, m.trace.size() - 4), m.trace.size()));
				}
				move = Math.max(move, d);
				turn = Math.max(turn, Math.toDegrees(2 * Math.acos(Math.min(1, dot))));
			}
			before.put(e.getKey(), n);
		}
		return new double[] {move, turn};
	}

	/** The bones that carry the whole gun and the two hands. */
	static final Set<String> BIG = Set.of("root", "gun", "gun_and_righthand", "righthand_and_gun", "lefthand", "righthand", "lefthand_pos",
		"righthand_pos", "m_hand_left", "m_hand_right", "gun_and_hands");

	/** Putting the gun away in the middle of anything: the script goes along, on both engines, and the gun leaves the view. */
	static void away(final String id, final Map<String, SmpGunAnim> anims) {
		for (String first : START.keySet()) {
			for (long gap : new long[] {16, 250, 900, 1400}) {
				for (float time : new float[] {0.1f, 0.4f}) {
					SmpGunMachine[] m = new SmpGunMachine[2];
					for (int e = 0; e < 2; e++) {
						seed = 1;
						Sim s = new Sim(id, e == 1, 4, 0, false, anims);
						try {
							s.run(1400);
							START.get(first).start(s);
							s.run(gap);
							String before = pose(s.m);
							s.m.putAway(time);
							for (int i = 0; i < (int) (time * 1000 / 16) + 1; i++) {
								s.now += 16;
								s.m.update(s.now * 1_000_000);
							}
							if (before.equals(pose(s.m))) {
								problem(id + ": put away during " + first + " after " + gap + " ms: nothing moves");
							}
						} catch (RuntimeException x) {
							problem(id + ": put away during " + first + " after " + gap + " ms: " + x);
							return;
						}
						m[e] = s.m;
					}
					if (!pose(m[0]).equals(pose(m[1]))) {
						problem(id + ": put away during " + first + ": the two Lua engines differ");
					}
				}
			}
		}
	}

	static void matrix(final String id) {
		Map<String, SmpGunAnim> anims = anims(id);
		away(id, anims);
		// what one frame moves at most while each animation plays by itself: the measure for a "jump"
		double[] calm = {0, 0};
		for (String one : List.of("shoot", "reload", "inspect", "sprint", "draw")) {
			for (int ammo : new int[] {0, 1, 2, 3, 4, 5, 6, 7}) {       // (with every magazine)
				Sim s = new Sim(id, false, ammo & 4, ammo & 3, false, anims);
				Map<String, float[]> last = new HashMap<>();
				if (!one.equals("draw")) {
					s.run(1500);
					jump(last, s.m);
					START.get(one).start(s);
				}
				for (int i = 0; i < 500; i++) {
					s.frame();
					double[] j = jump(last, s.m);
					if (i > 0) {
						calm[0] = Math.max(calm[0], j[0]);
						calm[1] = Math.max(calm[1], j[1]);
					}
				}
			}
		}
		int cases = 0;
		Map<String, double[]> worst = new TreeMap<>();
		for (String first : START.keySet()) {
			for (String second : START.keySet()) {
				for (int ammo : new int[] {0, 1, 4}) {
					for (long gap : new long[] {16, 100, 250, 500, 900, 1400, 2100}) {
						for (int level = 0; level < (gap == 500 ? 4 : 1); level++) {
							cases++;
							one(id, anims, first, second, ammo, gap, level, worst);
						}
					}
				}
			}
		}
		StringBuilder b = new StringBuilder();
		worst.forEach((k, v) -> {
			if (v[0] > calm[0] * 1.5 + 1.5 || v[1] > calm[1] * 1.5 + 12) {
				b.append(String.format("%n    JUMP %s %s: %.1f px %.0f deg", id, k, v[0], v[1]));
			}
		});
		System.out.printf("%s: %d cases, calm %.1f px %.0f deg%s%n", id, cases, calm[0], calm[1], b);
	}

	static void one(final String id, final Map<String, SmpGunAnim> anims, final String first, final String second, final int ammo,
			final long gap, final int level, final Map<String, double[]> worst) {
		String name = id + " ammo " + ammo + " mag" + level + ": " + first + " then " + second + " after " + gap + " ms";
		seed = 1;
		Sim s = new Sim(id, false, ammo, level, false, anims);
		try {
			s.run(1400);
			Map<String, float[]> last = new HashMap<>();
			jump(last, s.m);
			START.get(first).start(s);
			run(s, gap, last, worst, first + " > " + second);
			int shots = s.shots, dry = s.dry, reloads = s.reloads;
			boolean full = s.ammo >= s.cap, wasReloading = s.a.reloading(), hadAmmo = s.ammo > 0;
			START.get(second).start(s);
			run(s, 1500, last, worst, first + " > " + second);
			// (a click more than 0.3 s before the bolt is done is dropped on purpose: no surprise shot a second later)
			boolean early = first.equals("shoot") && s.a.t.manual() && gap < Math.max(s.interval, s.a.t.kick + s.a.t.boltMs) - 300;
			if (second.equals("shoot") && !wasReloading && !early && s.shots == shots && s.dry == dry) {
				problem(name + ": the click did nothing");
			}
			if (second.equals("shoot") && wasReloading && hadAmmo && s.a.t.reload.containsKey("loop") && s.shots == shots) {
				problem(name + ": a shot doesn't cut the shell-by-shell reload");
			}
			if (second.equals("reload") && !full && !wasReloading && s.reloads == reloads && !(first.equals("hold_fire") && s.auto)) {
				problem(name + ": R did nothing");
			}
			STOP.values().forEach(x -> x.start(s));
			for (int i = 0; i < 11 && (i == 0 || s.a.reloading() || s.a.bolting() || s.a.needsBolt && s.ammo > 0); i++) {
				run(s, 1000, last, worst, first + " > " + second);
			}
			// at rest again: nothing plays but the idle, and the gun works
			if (s.a.reloading() || s.a.bolting() || s.a.needsBolt && s.ammo > 0) {
				problem(name + ": still busy 11 s later");
			}
			if (s.reloads > 0 && s.cancels == 0 && s.ammo < s.cap - s.shots) {
				problem(name + ": the reload left " + s.ammo + "/" + s.cap);
			}
			if (s.ammo == 0) {
				s.a.reload();
				for (int i = 0; i < 120 && (i == 0 || s.a.reloading()); i++) {
					s.run(100);
				}
			}
			shots = s.shots;
			s.k.presses = 1;
			s.run(800);
			if (s.shots == shots) {
				problem(name + ": afterwards the gun doesn't fire");
			}
		} catch (RuntimeException e) {
			problem(name + ": " + e);
		}
	}

	static void run(final Sim s, final long ms, final Map<String, float[]> last, final Map<String, double[]> worst, final String key) {
		for (long end = s.now + ms; s.now < end;) {
			s.frame();
			double[] j = jump(last, s.m), w = worst.computeIfAbsent(key, x -> new double[2]);
			w[0] = Math.max(w[0], j[0]);
			w[1] = Math.max(w[1], j[1]);
		}
	}

	public static void main(final String[] a) throws Exception {
		zip = new ZipFile(a[0]);
		timings = JsonParser.parseString(Files.readString(Path.of(a[1]))).getAsJsonObject().getAsJsonObject("guns");
		meta = json("meta.json");
		List<String> ids = a.length > 3 ? List.of(a[3].split(",")) : new ArrayList<>(timings.keySet());
		for (String id : ids) {
			if (a[2].equals("why")) {          // why ids first second ammo gap: every frame that moves a lot
				WHY = true;
				one(id, anims(id), a[4], a[5], Integer.parseInt(a[6]), Long.parseLong(a[7]), 0, new TreeMap<>());
			} else if (a[2].equals("diff")) {
				diff(id);
			} else {
				matrix(id);
			}
		}
		System.out.println(problems == 0 ? "OK" : "FAILED " + problems);
		System.exit(problems == 0 ? 0 : 1);
	}
}
