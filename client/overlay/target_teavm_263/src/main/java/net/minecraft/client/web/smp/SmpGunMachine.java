// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * TaCZ's animation engine (AnimationController, ObjectAnimationRunner, DiscreteTrackArray, AnimationStateMachine,
 * GunAnimationStateContext), ported behaviour for behaviour, running each gun's own Lua script (SmpLua). The script
 * decides what plays on which track; tracks are applied in order, "blending" ones add on top; every change of animation
 * on a track fades over the time the script asks for. docs/GUNS-PLAN.md § Actions.
 *
 * Plain Java (JOML only): client/test/gunlab runs it in a normal JVM for every gun and every pair of actions.
 */
final class SmpGunMachine implements SmpLua.Host {
	static final int HOLD = 0, STOP = 1, LOOP = 2;                 // ObjectAnimation.PlayType

	/** TaCZ ReloadState.StateType. */
	static final int NOT_RELOADING = 0, EMPTY_FEEDING = 1, EMPTY_FINISHING = 2, TACTICAL_FEEDING = 3, TACTICAL_FINISHING = 4;
	/** TaCZ FireMode. */
	static final int AUTO = 0, SEMI = 1, BURST = 2;

	/** What the scripts ask about the player and the gun (GunAnimationStateContext's getters). */
	interface View {
		boolean bulletInBarrel();

		int ammoCount();

		int maxAmmo();

		boolean hasAmmoToConsume();

		int magLevel();

		int fireMode();

		float aimProgress();

		boolean aiming();

		long shootInterval();

		long shootCoolDown();

		long lastShot();

		int reloadState();

		/** up, down, left, right, jumping */
		boolean input(int which);

		boolean onGround();

		boolean crouching();

		boolean canSlide();

		float walkDist();

		/** "SCOPE", "STOCK", ... -> TaCZ id, "tacz:empty" without one */
		String attachment(String type);

		SmpLua.Table params();

		void popShell(int port);

		/** A sound the running animation carries (mag out, mag in, bolt ...). */
		void timedSound(String id);
	}

	// ------------------------------------------------------------------ the pose the tracks write

	static final class BonePose {
		float x, y, z, sx = 1, sy = 1, sz = 1;
		final Quaternionf q = new Quaternionf();

		void reset() {
			x = y = z = 0;
			sx = sy = sz = 1;
			q.identity();
		}
	}

	private static final int BONE = 0, CAMERA = 1, CONSTRAINT = 2, EXTRA_MAG = 3;

	final Map<String, BonePose> bones = new HashMap<>();
	final Quaternionf camera = new Quaternionf();
	/** How much of the animation's movement stays while aiming, per axis (degrees / pixels: TaCZ ConstraintObject). */
	final Vector3f holdMove = new Vector3f(), holdTurn = new Vector3f();
	private final boolean hasConstraint;
	boolean extraMag;                       // the reload's second magazine is out
	boolean hideCrosshair;

	private void clean() {
		for (BonePose b : bones.values()) {
			b.reset();
		}
		camera.identity();
		holdMove.set(0);
		holdTurn.set(0);
		extraMag = false;
	}

	private void write(final RunChannel c, float[] v, final boolean blend) {
		if (c.target == null) {
			return;
		}
		BonePose b = c.target;
		if (c.what == EXTRA_MAG) {
			extraMag = true;
		}
		switch (c.src.kind) {
			case SmpGunAnim.ROT -> {
				if (v.length == 4) {
					v = euler(v);
				}
				if (c.what == CAMERA) {
					Quaternionf q = quat(v[0], v[1], -v[2], new Quaternionf());
					if (blend) {
						addTurn(camera, q);
					} else {
						camera.set(q);
					}
				} else if (c.what == CONSTRAINT) {
					float x = deg(v[0]), y = deg(v[1]), z = deg(v[2]);
					if (blend) {
						holdTurn.set(Math.max(holdTurn.x, x), Math.max(holdTurn.y, y), Math.max(holdTurn.z, z));
					} else {
						holdTurn.set(x, y, z);
					}
				} else {
					if (blend) {
						float[] e = euler(new float[] {b.q.x, b.q.y, b.q.z, b.q.w});
						v[0] += e[0];
						v[1] += e[1];
						v[2] += e[2];
					}
					quat(v[0], v[1], v[2], b.q);
				}
			}
			case SmpGunAnim.POS -> {
				if (c.what == CONSTRAINT) {
					float x = Math.abs(v[0] * 16), y = Math.abs(v[1] * 16), z = Math.abs(v[2] * 16);
					if (blend) {
						holdMove.set(Math.max(holdMove.x, x), Math.max(holdMove.y, y), Math.max(holdMove.z, z));
					} else {
						holdMove.set(x, y, z);
					}
				} else if (blend) {
					b.x += v[0];
					b.y += v[1];
					b.z += v[2];
				} else {
					b.x = v[0];
					b.y = v[1];
					b.z = v[2];
				}
			}
			default -> {
				if (blend) {
					b.sx *= v[0];
					b.sy *= v[1];
					b.sz *= v[2];
				} else {
					b.sx = v[0];
					b.sy = v[1];
					b.sz = v[2];
				}
			}
		}
	}

	/** What a fade out of nothing (or back to nothing) starts from: what the tracks below show, or for an adding track
	 *  no change. (TaCZ fades to the model's rest pose and then lets go: a small jump, as the idle track moves it.) */
	private float[] below(final RunChannel c, final boolean blend) {
		BonePose b = c.target;
		boolean none = blend || b == null || c.what == CAMERA || c.what == CONSTRAINT;
		return switch (c.src.kind) {
			case SmpGunAnim.ROT -> none ? new float[] {0, 0, 0, 1} : new float[] {b.q.x, b.q.y, b.q.z, b.q.w};
			case SmpGunAnim.SCALE -> none ? new float[] {1, 1, 1} : new float[] {b.sx, b.sy, b.sz};
			default -> none ? new float[3] : new float[] {b.x, b.y, b.z};
		};
	}

	private static float deg(final float rad) {
		return (float) Math.abs(Math.toDegrees(rad));
	}

	/** MathUtil.toQuaternion(pitch, yaw, roll) = Rz · Ry · Rx. */
	private static Quaternionf quat(final float x, final float y, final float z, final Quaternionf to) {
		return to.rotationZYX(z, y, x);
	}

	private static float[] quat(final float[] e) {
		Quaternionf q = quat(e[0], e[1], e[2], new Quaternionf());
		return new float[] {q.x, q.y, q.z, q.w};
	}

	static float[] euler(final float[] q) {
		double x = Math.atan2(2 * (q[3] * q[0] + q[1] * q[2]), 1 - 2 * (q[0] * q[0] + q[1] * q[1]));
		double s = 2 * (q[3] * q[1] - q[2] * q[0]);
		double y = Math.abs(s) >= 1 ? Math.copySign(Math.PI / 2, s) : Math.asin(s);
		double z = Math.atan2(2 * (q[3] * q[2] + q[1] * q[0]), 1 - 2 * (q[1] * q[1] + q[2] * q[2]));
		return new float[] {(float) x, (float) y, (float) z};
	}

	/** MathUtil.blendQuaternion: the two turns' axis-angles added. */
	private static void addTurn(final Quaternionf to, final Quaternionf more) {
		Vector3f a = log(to).add(log(more));
		float angle = a.length();
		if (angle < 1e-6f) {
			to.identity();
		} else {
			to.rotationAxis(angle, a.x / angle, a.y / angle, a.z / angle);
		}
	}

	private static Vector3f log(final Quaternionf q) {
		double sin = Math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z);
		double angle = 2 * Math.atan2(sin, q.w);
		return sin < 1e-7 ? new Vector3f() : new Vector3f(q.x, q.y, q.z).mul((float) (angle / sin));
	}

	// ------------------------------------------------------------------ one animation playing on a track

	private static final class RunChannel {
		final SmpGunAnim.Channel src;
		final BonePose target;              // null: the model has no such bone
		final int what;
		boolean transitioning;              // a fade into this animation writes it, not the animation itself

		RunChannel(final SmpGunAnim.Channel src, final BonePose target, final int what) {
			this.src = src;
			this.target = target;
			this.what = what;
		}

		float[] at(final long ns) {
			return src.sample(ns / 1e9f);
		}
	}

	private static final SmpGunAnim REST = SmpGunAnim.empty();

	private final class Runner {
		final SmpGunAnim anim;
		final int play;
		final List<RunChannel> channels = new ArrayList<>();
		boolean running, pausing, fading;
		boolean leaving;            // stopped half-way by its script: only the fade back to rest is left
		long last, progress, fadeNs, fadeAt;
		Runner to;
		List<float[]> valueFrom, valueRecover;
		List<RunChannel> into, recover;

		Runner(final SmpGunAnim anim, final int play) {
			this.anim = anim;
			this.play = play;
			for (SmpGunAnim.Channel c : anim.channels) {
				BonePose b = bones.get(c.bone);
				int what = c.kind == SmpGunAnim.ROT && c.bone.equals("camera") ? CAMERA
					: c.kind != SmpGunAnim.SCALE && hasConstraint && c.bone.equals("constraint") ? CONSTRAINT
					: c.bone.equals("additional_magazine") ? EXTRA_MAG : BONE;
				channels.add(new RunChannel(c, b, what));
			}
		}

		long end() {
			return (long) (anim.length * 1e9);
		}

		void run() {
			if (!running) {
				running = true;
				last = now;
			}
			pausing = false;
		}

		void pause() {
			running = false;
			pausing = true;
		}

		void hold() {
			progress = end() + 1;
			running = false;
		}

		void stop() {
			progress = end() + 2;
			running = false;
		}

		boolean holding() {
			return progress == end() + 1;
		}

		boolean stopped() {
			return leaving || progress == end() + 2;
		}

		/**
		 * A script stops an animation half-way (a shot or aiming during an inspect). TaCZ lets the gun jump back to rest
		 * in one frame; ours gets there in 0.15 s. To the script it is stopped at once either way.
		 */
		void leave() {
			if (leaving || progress >= end() || anim.channels.isEmpty() || play == LOOP) {
				stop();
				return;
			}
			Runner rest = new Runner(REST, STOP);
			rest.progress = rest.end() + 2;
			transition(rest, 150_000_000L);
			leaving = true;
		}

		private float[] value(final RunChannel c, final long at) {
			float[] v = c.at(at);
			return c.src.kind == SmpGunAnim.ROT ? quat(v) : v;
		}

		void transition(final Runner next, final long ns) {
			if (to != null && !fading) {
				fadeNs = ns;
				fadeAt = 0;
				fading = true;
				return;
			}
			// where each channel is now (null: nothing of ours shows, so from what is below)
			Map<RunChannel, float[]> shown = new java.util.LinkedHashMap<>();
			if (to == null) {
				for (RunChannel c : channels) {
					shown.put(c, stopped() ? null : value(c, progress));
				}
				running = false;
			} else {                                    // already fading: go on from where the fade is now
				float x = fadeAt / (float) fadeNs, k = leaving ? x * x * (3 - 2 * x) : ease(x);
				for (int i = 0; i < into.size(); i++) {
					RunChannel t = into.get(i);
					float[] f = valueFrom.get(i);
					shown.put(t, mix(t.src.kind, f != null ? f : value(t, to.progress), value(t, to.progress), k));
					t.transitioning = false;
				}
				for (int i = 0; i < recover.size(); i++) {
					RunChannel c = recover.get(i);
					if (valueRecover.get(i) != null) {
						shown.put(c, mix(c.src.kind, valueRecover.get(i), below(c, false), k));
					}
				}
			}
			to = next;
			valueFrom = new ArrayList<>();
			valueRecover = new ArrayList<>();
			into = new ArrayList<>();
			recover = new ArrayList<>();
			java.util.Set<RunChannel> taken = new java.util.HashSet<>();
			for (RunChannel t : next.channels) {
				float[] f = null;
				for (Map.Entry<RunChannel, float[]> e : shown.entrySet()) {
					if (e.getKey().src.kind == t.src.kind && e.getKey().src.bone.equals(t.src.bone)) {
						f = e.getValue();
						taken.add(e.getKey());
					}
				}
				into.add(t);
				valueFrom.add(f);
				t.transitioning = true;
			}
			for (Map.Entry<RunChannel, float[]> e : shown.entrySet()) {
				if (!taken.contains(e.getKey()) && e.getValue() != null) {
					recover.add(e.getKey());
					valueRecover.add(e.getValue());
				}
			}
			fadeNs = ns;
			fadeAt = 0;
			fading = true;
		}

		private void advance(final long dt) {
			if (running) {
				progress += dt;
			}
			if (progress / 1e9 > anim.length) {
				switch (play) {
					case HOLD -> hold();
					case STOP -> stop();
					default -> progress = anim.length == 0 ? 0 : progress % end();
				}
			}
		}

		void update(final boolean blend) {
			long before = progress, dt = Math.max(0, now - last);
			last = now;
			advance(dt);
			if (fading) {
				fadeAt += dt;
				if (fadeAt >= fadeNs) {
					fading = false;
					for (RunChannel c : into) {
						c.transitioning = false;
					}
					into = recover = null;
					valueFrom = valueRecover = null;
				} else {
					float x = fadeAt / (float) fadeNs;
					fade(leaving ? x * x * (3 - 2 * x) : ease(x), blend);
				}
				return;
			}
			for (RunChannel c : channels) {
				if (!c.transitioning) {
					write(c, c.at(progress), blend);
				}
			}
			sounds(before / 1e9, progress / 1e9);
		}

		private void fade(final float k, final boolean blend) {
			for (int i = 0; i < into.size(); i++) {
				RunChannel c = into.get(i);
				float[] f = valueFrom.get(i);
				write(c, mix(c.src.kind, f != null ? f : below(c, blend), value(c, to.progress), k), blend);
			}
			for (int i = 0; i < recover.size(); i++) {
				RunChannel c = recover.get(i);
				write(c, mix(c.src.kind, valueRecover.get(i), below(c, blend), k), blend);
			}
		}

		/** ObjectAnimationSoundChannel.playSound: everything in [from, to], a loop's wrap included. */
		private void sounds(final double from, double to) {
			if (anim.sounds.isEmpty() || from == to) {
				return;
			}
			double end = anim.sounds.lastKey();
			if (from > to && from <= end) {
				sounds(0, to);
				to = end;
			}
			if (from <= to) {
				for (String id : anim.sounds.subMap((float) from, from == 0, (float) to, true).values()) {
					view.timedSound(id);
				}
			}
		}
	}

	private static float ease(final float x) {
		return (float) (1 - Math.pow(1 - x, 4));               // (TaCZ calls it easeOutCubic)
	}

	private static float[] mix(final int kind, final float[] a, final float[] b, final float k) {
		if (kind == SmpGunAnim.ROT) {
			Quaternionf q = new Quaternionf(a[0], a[1], a[2], a[3]).slerp(new Quaternionf(b[0], b[1], b[2], b[3]), k);
			return new float[] {q.x, q.y, q.z, q.w};
		}
		return new float[] {a[0] * (1 - k) + b[0] * k, a[1] * (1 - k) + b[1] * k, a[2] * (1 - k) + b[2] * k};
	}

	// ------------------------------------------------------------------ tracks (AnimationController, DiscreteTrackArray)

	private final Map<String, SmpGunAnim> anims;
	private final List<Runner> runners = new ArrayList<>();
	private final List<Boolean> blending = new ArrayList<>();
	private final List<List<Integer>> lines = new ArrayList<>();
	private int tracks;
	private long now;

	private Runner runner(final int track) {
		return track >= 0 && track < runners.size() ? runners.get(track) : null;
	}

	private void play(final String name, final int track, final boolean blend, final int type, final float fade) {
		if (track < 0) {
			return;
		}
		SmpGunAnim a = anims.get(name);
		while (runners.size() <= track) {
			runners.add(null);
			blending.add(false);
		}
		if (a != null) {
			if (trace != null) {
				trace.add(track + ":" + name);
			}
			Runner r = new Runner(a, type);
			r.run();
			Runner old = runners.get(track);
			if (fade > 0 && old != null) {
				old.transition(r, (long) (fade * 1e9));
			} else {
				runners.set(track, r);
			}
		}
		blending.set(track, blend);
	}

	private void updateTrack(final int track) {
		Runner r = runner(track);
		if (r == null) {
			return;
		}
		boolean blend = blending.get(track);
		if (r.running || r.holding() || r.pausing || r.fading) {
			r.update(blend);
		}
		if (r.to != null) {
			r.to.update(blend);
			if (!r.fading) {
				runners.set(track, r.to);
			}
		}
	}

	// ------------------------------------------------------------------ the state machine

	private record State(SmpLua.Table table) {
	}

	private final SmpLua.Table script;
	private final View view;
	private List<State> states;
	private float putAwayS, walkAnchor;
	private boolean failed;
	/** Tests: "track:animation" for everything started. */
	List<String> trace;

	SmpGunMachine(final SmpLua.Table script, final Map<String, SmpGunAnim> anims, final Iterable<String> boneNames, final View view) {
		this.script = script;
		this.anims = anims;
		this.view = view;
		for (String b : boneNames) {
			bones.put(b, new BonePose());
		}
		hasConstraint = bones.containsKey("constraint");
	}

	/** The constants TaCZ gives every script (LuaAnimationConstant, LuaGunAnimationConstant). */
	static void constants(final SmpLua lua) {
		Map<String, Object> c = new HashMap<>();
		c.put("PLAY_ONCE_HOLD", HOLD);
		c.put("PLAY_ONCE_STOP", STOP);
		c.put("LOOP", LOOP);
		c.put("NOT_RELOADING", NOT_RELOADING);
		c.put("EMPTY_RELOAD_FEEDING", EMPTY_FEEDING);
		c.put("EMPTY_RELOAD_FINISHING", EMPTY_FINISHING);
		c.put("TACTICAL_RELOAD_FEEDING", TACTICAL_FEEDING);
		c.put("TACTICAL_RELOAD_FINISHING", TACTICAL_FINISHING);
		c.put("AUTO", AUTO);
		c.put("SEMI", SEMI);
		c.put("BURST", BURST);
		c.put("UNKNOWN", 3);
		for (String in : new String[] {"draw", "put_away", "fire_select", "inspect", "inspect_break_out", "bayonet_muzzle",
				"bayonet_stock", "bayonet_push", "reload", "cancel_reload", "shoot", "walk", "run", "idle"}) {
			c.put("INPUT_" + in.toUpperCase(java.util.Locale.ROOT), in);
		}
		c.put("INPUT_BOLT", "blot");                           // (TaCZ's own spelling)
		c.forEach((k, v) -> lua.globals.rawSet(k, SmpLua.toLua(v)));
	}

	private Object call(final SmpLua.Table in, final String fn, final Object... args) {
		Object f = in.get(fn);
		return f == null ? null : SmpLua.first(SmpLua.invoke(f, args, fn));
	}

	private void guarded(final Runnable r) {
		if (failed) {
			return;
		}
		try {
			r.run();
		} catch (RuntimeException e) {
			failed = true;                         // the gun still draws and fires; say it once
			System.out.println("[smp] gun script: " + e);
			if (trace != null) {
				throw e;
			}
		}
	}

	void start(final long nowNs) {
		now = nowNs;
		guarded(() -> {
			call(script, "initialize", script, this);
			states = new ArrayList<>();
			if (call(script, "states", script) instanceof SmpLua.Table list) {
				for (int i = 1; i <= list.length(); i++) {
					State s = new State((SmpLua.Table) list.get((double) i));
					states.add(s);
					call(s.table, "entry", script, this);
				}
			}
		});
		trigger("draw");
	}

	void trigger(final String input) {
		if (states == null) {
			return;
		}
		guarded(() -> {
			for (int i = 0; states != null && i < states.size(); i++) {
				State s = states.get(i);
				if (call(s.table, "transition", script, this, input) instanceof SmpLua.Table next) {
					call(s.table, "exit", script, this);
					State n = new State(next);
					states.set(i, n);
					call(n.table, "entry", script, this);
				}
			}
		});
	}

	/** The gun goes away over `seconds`: the script picks the animation, then no more decisions; the tracks play on. */
	void putAway(final float seconds) {
		if (states == null) {
			return;
		}
		putAwayS = seconds;
		trigger("put_away");
		guarded(() -> {
			for (State s : states) {
				call(s.table, "exit", script, this);
			}
			call(script, "exit", script, this);
		});
		states = null;
	}

	/** Once per frame: the states decide, then every track writes its part of the pose. */
	void update(final long nowNs) {
		now = nowNs;
		clean();
		if (states != null) {
			guarded(() -> {
				for (int i = 0; states != null && i < states.size(); i++) {
					call(states.get(i).table, "update", script, this);
				}
			});
		}
		for (List<Integer> line : lines) {
			for (int i = 0; i < line.size(); i++) {
				updateTrack(line.get(i));
			}
		}
	}

	/** Nothing is playing on the script's main track (a reload's last movement, an inspect, the draw). */
	boolean handsFree() {
		if (!(script.get("STATIC_TRACK_LINE") instanceof Double line) || !(script.get("MAIN_TRACK") instanceof Double main)) {
			return true;
		}
		Runner r = runner(track(line.intValue(), main.intValue()));
		Runner top = r != null && r.to != null ? r.to : r;
		return top == null || !(r.leaving && r.fading) && (top.stopped() || top.play == LOOP);
	}

	private int track(final int line, final int index) {
		return line < lines.size() && index < lines.get(line).size() ? lines.get(line).get(index) : -1;
	}

	private int newTrack(final int line) {
		lines.get(line).add(tracks);
		return tracks++;
	}

	private static int i(final Object[] a, final int n) {
		return n >= a.length || a[n] == null ? 0 : (int) SmpLua.number(a[n]);   // (luaj hands a Java method nil as 0: some scripts rely on it)
	}

	private static boolean b(final Object[] a, final int n) {
		return n < a.length && SmpLua.truthy(a[n]);
	}

	/** GunAnimationStateContext: what a script can do and ask. */
	@Override
	public Object call(final String method, final Object[] a) {
		switch (method) {
			case "runAnimation" -> {
				play((String) a[0], i(a, 1), b(a, 2), i(a, 3), (float) SmpLua.number(a[4]));
				return null;
			}
			case "stopAnimation", "holdAnimation", "pauseAnimation", "resumeAnimation" -> {
				Runner r = runner(i(a, 0));
				if (r != null) {
					switch (method) {
						case "stopAnimation" -> r.leave();
						case "holdAnimation" -> r.hold();
						case "pauseAnimation" -> r.pause();
						default -> r.run();
					}
				}
				return null;
			}
			case "setAnimationProgress", "adjustAnimationProgress" -> {
				boolean set = method.startsWith("set");
				Runner r = runner(i(a, 0));
				if (r == null) {
					return null;
				}
				if (!(r.running || set && r.pausing)) {
					r = r.to;
				}
				if (r != null) {
					long ns = (long) ((b(a, 2) ? r.anim.length : 1) * SmpLua.number(a[1]) * 1e9);
					r.progress = set ? ns : r.progress + ns;
				}
				return null;
			}
			case "isHolding", "isStopped", "isPause" -> {
				Runner r = runner(i(a, 0));
				if (r == null) {
					return method.equals("isStopped");
				}
				r = r.to != null ? r.to : r;
				return switch (method) {
					case "isHolding" -> r.holding();
					case "isStopped" -> r.stopped();
					default -> !r.pausing;                       // (as TaCZ has it)
				};
			}
			case "hasAnimationPrototype" -> {
				return anims.containsKey((String) a[0]);
			}
			case "getTrack" -> {
				return track(i(a, 0), i(a, 1));
			}
			case "getAsSingletonTrack" -> {
				int t = track(i(a, 0), 0);
				return t < 0 ? newTrack(i(a, 0)) : t;
			}
			case "assignNewTrack" -> {
				return newTrack(i(a, 0));
			}
			case "findIdleTrack" -> {
				for (int t : lines.get(i(a, 0))) {
					Runner r = runner(t);
					if (r == null || r.stopped() || b(a, 1) && r.holding()) {
						return t;
					}
				}
				return newTrack(i(a, 0));
			}
			case "ensureTrackLineSize" -> {
				while (lines.size() < i(a, 0)) {
					lines.add(new ArrayList<>());
				}
				return null;
			}
			case "ensureTracksAmount" -> {
				while (lines.get(i(a, 0)).size() < i(a, 1)) {
					newTrack(i(a, 0));
				}
				return null;
			}
			case "addTrackLine" -> {
				lines.add(new ArrayList<>());
				return lines.size() - 1;
			}
			case "getTrackLineSize" -> {
				return lines.size();
			}
			case "trigger" -> {
				trigger((String) a[0]);
				return null;
			}
			case "shouldHideCrossHair" -> {
				return hideCrosshair;
			}
			case "setShouldHideCrossHair" -> {
				hideCrosshair = b(a, 0);
				return null;
			}
			case "getPutAwayTime" -> {
				return putAwayS;
			}
			case "getCurrentTimestamp", "getRealSystemTimestamp" -> {
				return now / 1000000;
			}
			case "hasBulletInBarrel" -> {
				return view.bulletInBarrel();
			}
			case "getAmmoCount" -> {
				return view.ammoCount();
			}
			case "getMaxAmmoCount" -> {
				return view.maxAmmo();
			}
			case "hasAmmoToConsume" -> {
				return view.hasAmmoToConsume();
			}
			case "getMagExtentLevel" -> {
				return view.magLevel();
			}
			case "getFireMode" -> {
				return view.fireMode();
			}
			case "getAimingProgress" -> {
				return view.aimProgress();
			}
			case "isAiming" -> {
				return view.aiming();
			}
			case "getShootInterval" -> {
				return view.shootInterval();
			}
			case "getShootCoolDown" -> {
				return view.shootCoolDown();
			}
			case "getLastShootTimestamp" -> {
				return view.lastShot();
			}
			case "getReloadStateType" -> {
				return view.reloadState();
			}
			case "isInputUp" -> {
				return view.input(0);
			}
			case "isInputDown" -> {
				return view.input(1);
			}
			case "isInputLeft" -> {
				return view.input(2);
			}
			case "isInputRight" -> {
				return view.input(3);
			}
			case "isInputJumping" -> {
				return view.input(4);
			}
			case "isOnGround" -> {
				return view.onGround();
			}
			case "isCrouching" -> {
				return view.crouching();
			}
			case "shouldSlide" -> {
				return view.crouching() && view.canSlide();
			}
			case "anchorWalkDist" -> {
				walkAnchor = view.walkDist();
				return null;
			}
			case "getWalkDist" -> {
				return view.walkDist() - walkAnchor;
			}
			case "popShellFrom" -> {
				view.popShell(i(a, 0));
				return null;
			}
			case "getStateMachineParams" -> {
				return view.params();
			}
			case "getAttachment" -> {
				return view.attachment((String) a[0]);
			}
			// no gun of ours crawls, overheats or charges up, and the fire rate is the server's
			case "isCrawl", "isOverHeat", "isCharging" -> {
				return false;
			}
			case "getHeatProgress", "getChargeProgress", "getMaxCharge", "getChargeThreshold" -> {
				return 0;
			}
			case "adjustClientShootInterval" -> {
				return null;
			}
			default -> throw new SmpLua.LuaError("context:" + method + " is not known");
		}
	}
}
