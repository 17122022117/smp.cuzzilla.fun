// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * The cars' sounds, as the pack defines them (car.json "sounds" of the car and of each part; the format is Immersive
 * Vehicles', read from its public wiki, Pack-Making-JSON-Sounds and its older revisions):
 *
 * <ul>
 * <li>a sound is on while all of its {@code active} conditions hold. A looping one plays as long as that; any other
 * plays once each time the conditions come true (one of its files at random).</li>
 * <li>volume and pitch are 1 unless the sound has {@code volume} / {@code pitch} entries; then they are the sum of the
 * entries: a {@code move} is linear (axis × value + offset), a {@code rot} is a parabola (axis.x × (axis.y × value −
 * axis.z)² + offset): that is how the engine's loops cross-fade by revs, each a band. Volume ends between 0 and 1.</li>
 * <li>by distance the volume goes from minDistanceVolume through middleDistanceVolume to maxDistanceVolume (all left
 * out: full at the car, silent at 64 blocks); beyond maxDistance nothing plays.</li>
 * <li>{@code isInterior}: only for someone riding this car in first person; {@code isExterior}: for everyone else.</li>
 * </ul>
 *
 * The variables are the renderer's ({@link SmpCarVars}: revs, throttle, slip, ground under each wheel...), so the engine
 * note follows the same numbers the tachometer shows.
 *
 * Played through the browser's audio directly (not the game's sound engine: a loop's pitch and volume change every
 * frame, glided over a few milliseconds, and the game's engine steps them per tick). Left and right by where the sound
 * is; no doppler. Volume: the game's Master × Friendly Creatures sliders (vanilla puts minecarts and boats there).
 * Files come one by one when first needed (the whole set is 28 MB, and one car's is 250 MB once decoded: only what
 * was used lately is kept) and nothing waits for them: a loop starts when its file arrives, a single sound still plays
 * if its file arrives within half a second.
 */
final class SmpCarSound {
	private static final String ROOT = "smp-cars/assets/smpcars/";
	private static final double HEAR = 128;         // no car is heard further than this (the loudest sound's reach)

	/** One sound of the pack. */
	private static final class Def {
		String[] files;
		SmpCarAnim.Op[] active, volume, pitch;
		boolean looping, interior, exterior, force;
		float[] pos;                               // in the owner's frame; null = its origin
		double minD, midD, maxD, minV, midV, maxV;
		String part;                               // the part it belongs to; null = the car
	}

	/** A car model's sounds. */
	private static final class Set {
		Def[] defs;
		int ops;                                   // how many timed ops (clock ids)
	}

	/** One sound on one car (a part's sound once per slot that carries the part). */
	private static final class Voice {
		Def def;
		int slot;                                  // 0 = the car
		boolean was, known;
		int loop;                                  // the playing loop's handle, 0 = none
		String file;                               // the loop's file
		double until;                              // a one-shot of this voice plays until then (page ms)
	}

	/** A car's sounds as they are playing. */
	static final class Playing implements SmpCarAnim.Vals {
		private Voice[] voices;
		private SmpCarVars vars;
		private SmpCarAnim.Clock[][] clocks;
		private Set set;

		@Override
		public double get(final SmpCarAnim.Op op, final int slot) {
			return vars.get(op, slot);
		}

		@Override
		public double now() {
			return vars.now();
		}

		@Override
		public SmpCarAnim.Clock clock(final int slot, final int id) {
			SmpCarAnim.Clock[] c = clocks[slot];
			if (c == null) {
				c = clocks[slot] = new SmpCarAnim.Clock[set.ops];
			}
			if (c[id] == null) {
				c[id] = new SmpCarAnim.Clock();
			}
			return c[id];
		}
	}

	private static final Map<String, Set> SETS = new HashMap<>();          // by car model; a null value = on its way
	private static int nextHandle = 1;
	/** For the tests: loops playing now, one-shots started so far, files asked for, and the loudest engine loop. */
	static int loops, shots, asked;

	/** For the tests: the pack's gear-lever sounds started so far, a late file's too (shot counts both). */
	@JSBody(script = "var A = window.__smpCarAudio; return A && A.shifts || 0;")
	static native int shifts();

	/** The file decoded ahead (nothing when it is here or on its way). */
	@JSBody(params = "url", script = A + " A.get(url, null);")
	private static native void fetch(String url);
	static String loudest = "";
	static double loudestGain, loudestRate;

	private SmpCarSound() {
	}

	// ------------------------------------------------------------------------------------------------ the definitions

	private static Set set(final String model) {
		if (SETS.containsKey(model)) {
			return SETS.get(model);
		}
		SETS.put(model, null);
		fetch(ROOT + "cars/" + model + "/car.json", bytes -> {
			if (bytes == null) {
				System.out.println("[smp] cars: no sounds for " + model);
				return;
			}
			try {
				SETS.put(model, parse(new String(bytes.copyToJavaArray(), StandardCharsets.UTF_8)));
			} catch (Throwable t) {
				System.out.println("[smp] cars: sounds of " + model + ": " + t);
			}
		});
		return null;
	}

	private static Set parse(final String text) {
		JsonObject car = JsonParser.parseString(text).getAsJsonObject();
		SmpCarAnim.Ids ids = new SmpCarAnim.Ids();
		List<Def> out = new ArrayList<>();
		add(car.get("sounds"), null, ids, out);
		JsonObject parts = car.getAsJsonObject("parts");
		if (parts != null) {
			for (Map.Entry<String, JsonElement> e : parts.entrySet()) {
				add(e.getValue().getAsJsonObject().get("sounds"), e.getKey(), ids, out);
			}
		}
		Set s = new Set();
		s.defs = out.toArray(new Def[0]);
		s.ops = ids.next;
		return s;
	}

	private static void add(final JsonElement list, final String part, final SmpCarAnim.Ids ids, final List<Def> out) {
		if (list == null || !list.isJsonArray()) {
			return;
		}
		for (JsonElement e : list.getAsJsonArray()) {
			JsonObject j = e.getAsJsonObject();
			JsonArray files = j.getAsJsonArray("sounds");
			if (files == null || files.size() == 0) {
				continue;
			}
			Def d = new Def();
			d.part = part;
			d.files = new String[files.size()];
			for (int i = 0; i < d.files.length; i++) {
				d.files[i] = files.get(i).getAsString();
			}
			d.active = SmpCarAnim.ops(j.get("active"), ids);
			d.volume = SmpCarAnim.ops(j.get("volume"), ids);
			d.pitch = SmpCarAnim.ops(j.get("pitch"), ids);
			d.looping = SmpCarAnim.flag(j, "looping");
			d.interior = SmpCarAnim.flag(j, "isInterior");
			d.exterior = SmpCarAnim.flag(j, "isExterior");
			d.force = SmpCarAnim.flag(j, "forceSound");
			d.pos = j.has("pos") ? SmpCarAnim.vec(j, "pos") : null;
			d.minD = SmpCarAnim.num(j, "minDistance");
			d.midD = SmpCarAnim.num(j, "middleDistance");
			d.maxD = SmpCarAnim.num(j, "maxDistance");
			d.minV = SmpCarAnim.num(j, "minDistanceVolume");
			d.midV = SmpCarAnim.num(j, "middleDistanceVolume");
			d.maxV = SmpCarAnim.num(j, "maxDistanceVolume");
			if (d.maxD <= 0 && d.minD <= 0) {            // left out: full at the car, silent at 64 blocks
				d.maxD = 64;
				d.minV = 1;
				d.maxV = 0;
				d.midD = 0;
			}
			out.add(d);
		}
	}

	// ------------------------------------------------------------------------------------------------ the rules

	/** All of the conditions hold (a "stop" skips what follows it until a "go", as in every op list of the pack). */
	static boolean active(final SmpCarAnim.Op[] ops, final SmpCarAnim.Vals vals, final int slot) {
		boolean gated = false, on = true;
		for (SmpCarAnim.Op o : ops) {
			double v = SmpCarAnim.value(o, vals, slot);
			boolean inside = o.min <= v && v <= o.max;
			if (o.type == SmpCarAnim.STOP) {
				gated |= inside;
			} else if (o.type == SmpCarAnim.GO) {
				gated &= !inside;
			} else if (!gated && o.type == SmpCarAnim.SHOW) {
				on &= inside;
			}
		}
		return on;
	}

	/** A volume or a pitch: 1 with no entries, else their sum (linear and parabolic). */
	static double amount(final SmpCarAnim.Op[] ops, final SmpCarAnim.Vals vals, final int slot) {
		if (ops.length == 0) {
			return 1;
		}
		boolean gated = false;
		double sum = 0;
		for (SmpCarAnim.Op o : ops) {
			double v = SmpCarAnim.value(o, vals, slot);
			boolean inside = o.min <= v && v <= o.max;
			if (o.type == SmpCarAnim.STOP) {
				gated |= inside;
			} else if (o.type == SmpCarAnim.GO) {
				gated &= !inside;
			} else if (gated) {
				continue;
			} else if (o.type == SmpCarAnim.MOVE) {
				sum += SmpCarAnim.amount(o, v, o.ay != 0 ? o.ay : o.az != 0 ? o.az : o.ax);
			} else if (o.type == SmpCarAnim.ROT) {
				double k = o.ay * v - o.az, a = o.ax * k * k + o.offset;
				sum += o.min != 0 && a < o.min ? o.min : o.max != 0 && a > o.max ? o.max : a;
			}
		}
		return sum;
	}

	/** The pack's volume by distance. Negative: out of hearing. */
	static double byDistance(final Def d, final double dist) {
		if (dist > d.maxD) {
			return -1;
		}
		if (dist <= d.minD) {
			return d.minV;
		}
		if (d.midD > d.minD && d.midD < d.maxD) {
			return dist < d.midD ? d.minV + (d.midV - d.minV) * (dist - d.minD) / (d.midD - d.minD)
				: d.midV + (d.maxV - d.midV) * (dist - d.midD) / (d.maxD - d.midD);
		}
		return d.minV + (d.maxV - d.minV) * (dist - d.minD) / (d.maxD - d.minD);
	}

	// ------------------------------------------------------------------------------------------------ every frame

	private static final Vector3f P = new Vector3f();

	/**
	 * One car's sounds for this frame. {@code state}: what {@link #frame} returned for this car last time (null at
	 * first, and after {@link #stop}); {@code inside}: this client's player rides it and looks through their own eyes.
	 */
	static Playing frame(final Playing state, final SmpCars.Car car, final String model, final boolean inside) {
		SmpCarVars vars = car.vars();
		SmpCarDef def = car.def();
		Minecraft mc = Minecraft.getInstance();
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 eye = cam.position();
		double far = Math.sqrt((car.x - eye.x) * (car.x - eye.x) + (car.y - eye.y) * (car.y - eye.y) + (car.z - eye.z) * (car.z - eye.z));
		Set set = vars == null || def == null || far > HEAR ? null : set(model);
		if (set == null) {
			stop(state);
			return far > HEAR ? null : state;
		}
		Playing p = state;
		if (p == null || p.set != set || p.vars != vars) {
			stop(state);
			p = new Playing();
			p.set = set;
			p.vars = vars;
			p.clocks = new SmpCarAnim.Clock[def.slotCount + 1][];
			List<Voice> voices = new ArrayList<>();
			for (Def d : set.defs) {
				if (d.part == null) {
					voices.add(voice(d, 0));
					continue;
				}
				for (SmpCarDef.Slot s : def.slots) {
					if (s.part != null && d.part.equals(s.part.key)) {
						voices.add(voice(d, s.slot));
					}
				}
			}
			p.voices = voices.toArray(new Voice[0]);
			// its one-shots fetched now, while it comes into hearing: a one-shot whose file is late by more than half
			// a second is dropped (shot), and the first lever click or door of a session was (e2e 2026-12-23: the shift
			// into reverse gave no sound, the one back into first did)
			for (Voice v : p.voices) {
				if (!v.def.looping) {
					for (String f : v.def.files) {
						fetch(ROOT + "sounds/" + f + ".ogg");
					}
				}
			}
		}
		float volume = mc.options.getFinalSoundSourceVolume(SoundSource.NEUTRAL);
		Vector3fc left = cam.leftVector();
		double now = SmpCars.now();
		double best = 0;
		for (Voice v : p.voices) {
			Def d = v.def;
			boolean on = active(d.active, p, v.slot) && (inside ? !d.exterior : !d.interior);
			double gain = 0, rate = 1, pan = 0;
			if (on) {
				// where it is: the car's origin, or its place in the car (a part's sound at the part)
				P.set(0, 0, 0);
				if (d.pos != null) {
					P.set(d.pos[0], d.pos[1], d.pos[2]);
				}
				if (v.slot != 0) {
					SmpCarDef.Slot s = slotOf(def, v.slot);
					if (s != null && s.pos != null) {
						P.add(s.pos[0], s.pos[1], s.pos[2]);
					}
				}
				car.rot.transform(P);
				double dx = car.x + P.x - eye.x, dy = car.y + P.y - eye.y, dz = car.z + P.z - eye.z;
				double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
				double g = byDistance(d, dist);
				if (g > 0) {
					gain = Math.max(0, Math.min(1, amount(d.volume, p, v.slot))) * Math.min(1, g) * volume;
					rate = Math.max(0.05, Math.min(4, amount(d.pitch, p, v.slot)));
					// to the left or the right; a sound at arm's length is in the middle
					pan = dist < 1e-3 ? 0 : -(dx * left.x() + dy * left.y() + dz * left.z()) / dist * Math.min(1, dist / 3);
				}
			}
			if (d.looping) {
				if (gain > 0.0005) {
					if (v.loop == 0) {
						v.file = d.files[(int) (Math.random() * d.files.length) % d.files.length];
						v.loop = nextHandle++;
						loops++;
					}
					asked += loop(v.loop, ROOT + "sounds/" + v.file + ".ogg", gain, rate, pan);
					if (gain > best && d.part != null && d.active.length > 0 && "engine_powered".equals(d.active[0].var)) {
						best = gain;
						loudest = v.file;
						loudestGain = gain;
						loudestRate = rate;
					}
				} else if (v.loop != 0) {
					end(v.loop);
					v.loop = 0;
					loops--;
				}
			} else if (on && (!v.was || d.force) && v.known && gain > 0.0005 && (d.force || now >= v.until)) {
				String file = d.files[(int) (Math.random() * d.files.length) % d.files.length];
				double seconds = shot(ROOT + "sounds/" + file + ".ogg", gain, rate, pan);
				if (seconds < 0) {
					asked++;
				} else {
					shots++;
					v.until = now + seconds * 1000 / rate;
				}
			}
			v.was = on;
			v.known = true;                              // (what is already on when a car comes into hearing isn't an event)
		}
		if (best == 0) {
			loudest = "";
			loudestGain = 0;
		}
		return p;
	}

	static int crashes;                              // for the tests
	static String lastCrash = "";

	/**
	 * A crash of this car's body (into a wall, another car, a hard landing on its belly), {@code strength} = how fast
	 * the two met in m/s. The packs give a car no body-crash sound of its own (the mod plays its built-in one), so this
	 * is the hardest thing they do have: the wheels' impact sounds, by how hard (light, medium, hard, something broke),
	 * at the car, louder for a harder hit, heard as far as the pack says those sounds carry.
	 */
	static void crash(final SmpCars.Car car, final String model, final double strength, final boolean inside) {
		Set set = set(model);
		if (set == null || strength <= 0) {
			return;
		}
		String want = strength < 4 ? "wheelimpact_low" : strength < 8 ? "wheelimpact_medium" : strength < 13 ? "wheelimpact_hard" : "gearimpact_break";
		Def best = null;
		for (Def d : set.defs) {
			if (d.looping || (inside ? d.exterior : d.interior)) {
				continue;
			}
			String f = d.files[0].substring(d.files[0].lastIndexOf('/') + 1);
			if (f.startsWith(want) && (best == null || inside && d.interior)) {
				best = d;
			}
		}
		if (best == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 eye = cam.position();
		double dx = car.x - eye.x, dy = car.y - eye.y, dz = car.z - eye.z;
		double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
		// a body hit carries further than a wheel's thump: twice the pack's reach for that sound
		double g = byDistance(best, dist / 2);
		double gain = Math.min(1, 0.35 + strength / 16) * Math.min(1, g) * mc.options.getFinalSoundSourceVolume(SoundSource.NEUTRAL);
		if (gain <= 0.0005) {
			return;
		}
		Vector3fc left = cam.leftVector();
		double pan = dist < 1e-3 ? 0 : -(dx * left.x() + dy * left.y() + dz * left.z()) / dist * Math.min(1, dist / 3);
		String file = best.files[(int) (Math.random() * best.files.length) % best.files.length];
		crashes++;
		lastCrash = file;
		if (shot(ROOT + "sounds/" + file + ".ogg", gain, 0.9 + Math.random() * 0.2, pan) < 0) {
			asked++;
		} else {
			shots++;
		}
	}

	private static Voice voice(final Def d, final int slot) {
		Voice v = new Voice();
		v.def = d;
		v.slot = slot;
		return v;
	}

	private static SmpCarDef.Slot slotOf(final SmpCarDef def, final int n) {
		for (SmpCarDef.Slot s : def.slots) {
			if (s.slot == n) {
				return s;
			}
		}
		return null;
	}

	/** The car is gone (or out of hearing): its loops end. */
	static void stop(final Playing p) {
		if (p == null || p.voices == null) {
			return;
		}
		for (Voice v : p.voices) {
			if (v.loop != 0) {
				end(v.loop);
				v.loop = 0;
				loops--;
			}
		}
	}

	/** For the tests: how loud the wind is now. */
	static double windGain;

	/** The wind round the car (0 to 1, SmpCarWake.windAt): soft noise that opens up with speed, a little more of it inside the car. */
	static void wind(final double k, final boolean inside) {
		double g = k * (inside ? 0.11 : 0.08) * Minecraft.getInstance().options.getFinalSoundSourceVolume(SoundSource.NEUTRAL);
		if (g < 0.0005) {
			g = 0;
		}
		if (g > 0 || windGain > 0) {
			rush(g, 260 + 900 * k);
		}
		windGain = g;
	}

	/** For the tests: how often a gear was refused out loud. */
	static int grinds;
	private static boolean refused;

	/** Our own car's gearbox: a change down it refuses (the engine would turn over its limiter) grinds, once a refusal. */
	static void gearbox(final boolean refusing) {
		if (refusing && !refused) {
			double g = 0.16 * Minecraft.getInstance().options.getFinalSoundSourceVolume(SoundSource.NEUTRAL);
			if (g > 0) {
				grind(g);
			}
			grinds++;
		}
		refused = refusing;
	}

	/** Leaving the world: everything quiet. */
	static void silence() {
		endAll();
		loops = 0;
		windGain = 0;
	}

	// ------------------------------------------------------------------------------------------------ the browser's audio

	@JSFunctor
	interface Got extends JSObject {
		void done(Int8Array bytes);
	}

	@JSBody(params = {"url", "cb"}, script = "fetch(url, { credentials: 'same-origin' }).then(function (r) {"
		+ " if (!r.ok) { throw new Error('HTTP ' + r.status); } return r.arrayBuffer(); })"
		+ ".then(function (b) { cb(new Int8Array(b)); }, function () { cb(null); });")
	private static native void fetch(String url, Got cb);

	// window.__smpCarAudio: {ctx, out, buf: url -> AudioBuffer | 'wait' | 'bad', used: url -> ms, bytes, loops: handle -> {src, gain, pan, url}}
	private static final String A = "var A = window.__smpCarAudio; if (!A) { var C = window.AudioContext || window.webkitAudioContext;"
		+ " A = window.__smpCarAudio = { ctx: new C(), buf: {}, used: {}, bytes: 0, loops: {}, started: 0 };"
		+ " A.out = A.ctx.createGain(); A.out.connect(A.ctx.destination);"
		// get(url, then): the decoded file, or 0 when it was asked for just now, or null while it is on its way (or unplayable);
		// then(buffer) runs when a file that wasn't here arrives
		+ " A.wait = {}; A.get = function (url, then) { var b = A.buf[url];"
		+ "  if (b && b !== 'wait' && b !== 'bad') { A.used[url] = performance.now(); return b; }"
		+ "  if (b === 'wait' && then) { A.wait[url].push(then); }"
		+ "  if (!b) { A.buf[url] = 'wait'; A.wait[url] = then ? [then] : [];"
		+ "   fetch(url, { credentials: 'same-origin' }).then(function (r) { if (!r.ok) { throw new Error(r.status); }"
		+ "   return r.arrayBuffer(); }).then(function (d) { return new Promise(function (ok, no) { A.ctx.decodeAudioData(d, ok, no); }); })"
		+ "   .then(function (ab) { A.buf[url] = ab; A.used[url] = performance.now(); A.bytes += ab.length * ab.numberOfChannels * 4; A.trim();"
		+ "    var w = A.wait[url] || []; delete A.wait[url]; w.forEach(function (f) { f(ab); }); },"
		+ "    function () { A.buf[url] = 'bad'; delete A.wait[url]; }); return 0; } return null; };"
		// decoded sound kept: 96 MB at most, the longest unused goes first (never one that is playing)
		+ " A.trim = function () { if (A.bytes <= 96 * 1048576) { return; } var busy = {}; for (var h in A.loops) { busy[A.loops[h].url] = 1; }"
		+ "  var urls = Object.keys(A.used).filter(function (u) { return !busy[u] && A.buf[u] && A.buf[u].length; })"
		+ "   .sort(function (a, b) { return A.used[a] - A.used[b]; });"
		+ "  for (var i = 0; i < urls.length && A.bytes > 96 * 1048576; i++) { var ab = A.buf[urls[i]];"
		+ "   A.bytes -= ab.length * ab.numberOfChannels * 4; delete A.buf[urls[i]]; delete A.used[urls[i]]; } };"
		+ " A.node = function (buffer, gain, rate, pan, loop) { var s = A.ctx.createBufferSource(); s.buffer = buffer; s.loop = loop;"
		+ "  s.playbackRate.value = rate; var g = A.ctx.createGain(); g.gain.value = loop ? 0 : gain; var p = A.ctx.createStereoPanner ?"
		+ "  A.ctx.createStereoPanner() : null; if (p) { p.pan.value = pan; s.connect(g); g.connect(p); p.connect(A.out); }"
		+ "  else { s.connect(g); g.connect(A.out); } return { src: s, gain: g, pan: p }; }; }"
		+ " if (A.ctx.state === 'suspended') { A.ctx.resume(); }";

	/** A loop goes on with these values (started if it isn't playing). 1 = its file was asked for just now. */
	@JSBody(params = {"handle", "url", "gain", "rate", "pan"}, script = A
		+ " var L = A.loops[handle]; var t = A.ctx.currentTime;"
		+ " if (!L) { var b = A.get(url); if (!b) { return b === 0 ? 1 : 0; } L = A.loops[handle] = A.node(b, gain, rate, pan, true); L.url = url;"
		// each loop from a random place in its file: two cars of a kind don't sound as one
		+ "  L.src.start(0, Math.random() * b.duration); A.started++; }"
		+ " L.gain.gain.setTargetAtTime(gain, t, 0.03); L.src.playbackRate.setTargetAtTime(rate, t, 0.03);"
		+ " if (L.pan) { L.pan.pan.setTargetAtTime(pan, t, 0.05); } return 0;")
	private static native int loop(int handle, String url, double gain, double rate, double pan);

	@JSBody(params = {"handle"}, script = "var A = window.__smpCarAudio; var L = A && A.loops[handle]; if (!L) { return; }"
		+ " delete A.loops[handle]; var t = A.ctx.currentTime; L.gain.gain.setTargetAtTime(0, t, 0.02);"
		+ " try { L.src.stop(t + 0.15); } catch (e) { }")
	private static native void end(int handle);

	@JSBody(script = "var A = window.__smpCarAudio; if (!A) { return; } for (var h in A.loops) { try { A.loops[h].src.stop(); } catch (e) { } }"
		+ " A.loops = {};")
	private static native void endAll();

	/** The wind's loop: two seconds of noise through a low-pass, no file. */
	@JSBody(params = {"gain", "cut"}, script = A
		+ " var L = A.loops.wind, t = A.ctx.currentTime; if (!L) { if (gain <= 0) { return; }"
		+ "  var n = A.ctx.sampleRate * 2, b = A.ctx.createBuffer(1, n, A.ctx.sampleRate), d = b.getChannelData(0);"
		+ "  for (var i = 0; i < n; i++) { d[i] = Math.random() * 2 - 1; }"
		+ "  var s = A.ctx.createBufferSource(), f = A.ctx.createBiquadFilter(), g = A.ctx.createGain(); s.buffer = b; s.loop = true;"
		+ "  f.type = 'lowpass'; f.frequency.value = cut; g.gain.value = 0; s.connect(f); f.connect(g); g.connect(A.out); s.start();"
		+ "  L = A.loops.wind = { src: s, gain: g, pan: null, cut: f, url: '' }; }"
		+ " L.gain.gain.setTargetAtTime(gain, t, 0.12); L.cut.frequency.setTargetAtTime(cut, t, 0.12);")
	private static native void rush(double gain, double cut);

	/** Teeth that don't mesh: a fifth of a second of a rough 95 Hz buzz with noise in it, no file. */
	@JSBody(params = "gain", script = A
		+ " var r = A.ctx.sampleRate, n = Math.floor(r * 0.2), b = A.ctx.createBuffer(1, n, r), d = b.getChannelData(0);"
		+ " for (var i = 0; i < n; i++) { var p = (i / r * 95) % 1; d[i] = ((p < 0.35 ? 1 : -0.4) * 0.6 + (Math.random() * 2 - 1) * 0.4) * Math.min(1, i / (r * 0.01), (n - i) / (r * 0.06)); }"
		+ " var s = A.ctx.createBufferSource(), f = A.ctx.createBiquadFilter(), g = A.ctx.createGain(); s.buffer = b;"
		+ " f.type = 'bandpass'; f.frequency.value = 900; f.Q.value = 0.6; g.gain.value = gain; s.connect(f); f.connect(g); g.connect(A.out); s.start();")
	private static native void grind(double gain);

	/** Plays a file once. Its length in seconds, or -1 when the file isn't here yet (asked for now) or can't be played. */
	@JSBody(params = {"url", "gain", "rate", "pan"}, script = A
		// (a file that arrives within half a second still plays: the first door slam of a session is late, not missing)
		+ " var s = url.indexOf('gearshift') >= 0;"
		+ " var t0 = performance.now(); var b = A.get(url, function (ab) { if (performance.now() - t0 < 500) {"
		+ "  var m = A.node(ab, gain, rate, pan, false); m.src.start(); A.started++; if (s) { A.shifts = (A.shifts || 0) + 1; } } });"
		+ " if (!b) { return -1; } var n = A.node(b, gain, rate, pan, false); n.src.start(); A.started++;"
		+ " if (s) { A.shifts = (A.shifts || 0) + 1; } return b.duration;")
	private static native double shot(String url, double gain, double rate, double pan);
}
