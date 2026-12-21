package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Bedrock animations (TaCZ gun pack, format 1.8.0): per bone rotation / position / scale channels, keyframes either a
 * constant, a vector, or {pre, post, lerp_mode}; linear or catmull-rom between keyframes; no Molang in the roster.
 * Plus the timed sound_effects (reload clicks, mag out/in). What plays when: SmpGunMachine. Guns (docs/GUNS-PLAN.md).
 */
final class SmpGunAnim {
	static final int ROT = 0, POS = 1, SCALE = 2;

	static final class Key {
		final float t;
		final float[] pre, post;      // the same array unless the file gives both
		final boolean smooth;

		Key(final float t, final float[] pre, final float[] post, final boolean smooth) {
			this.t = t;
			this.pre = pre;
			this.post = post;
			this.smooth = smooth;
		}
	}

	static final class Channel {
		final String bone;
		final int kind;
		final Key[] keys;

		Channel(final String bone, final int kind, final Key[] keys) {
			this.bone = bone;
			this.kind = kind;
			this.keys = keys;
		}

		float end() {
			return keys[keys.length - 1].t;
		}

		/** TaCZ ObjectAnimationChannel.getResult + CustomInterpolator, to the letter (which side of a keyframe counts
		 *  where, and its spline). A fresh array: the caller may change it. */
		float[] sample(final float time) {
			Key[] k = keys;
			int last = k.length - 1;
			int from = 0;
			while (from < last && k[from + 1].t <= time) {
				from++;
			}
			int to = Math.min(last, from + 1);
			float f = time <= k[0].t ? 0 : time >= k[last].t ? 1 : (time - k[from].t) / (k[from + 1].t - k[from].t);
			boolean smooth = k[from].smooth || k[to].smooth;
			if (last == 0 || from == to && !smooth) {
				return (f > 0 ? k[to].post : k[to].pre).clone();
			}
			float[] out = new float[3];
			if (smooth) {
				float[] p0 = k[Math.max(0, from - 1)].post, p1 = k[from].pre, p2 = k[to].pre, p3 = k[Math.min(last, to + 1)].pre;
				for (int c = 0; c < 3; c++) {
					out[c] = spline(p0[c], p1[c], p2[c], p3[c], f);
				}
			} else {
				for (int c = 0; c < 3; c++) {
					out[c] = k[from].post[c] * (1 - f) + k[to].pre[c] * f;
				}
			}
			return out;
		}
	}

	/** TaCZ MathUtil.splineCurve. */
	private static float spline(final float y0, final float y1, final float y2, final float y3, final float t) {
		float v0 = (y2 - y0) * 0.5f, v1 = (y3 - y1) * 0.5f, t2 = t * t, t3 = t * t2;
		return (2 * t3 - 3 * t2 + 1) * y1 + (-2 * t3 + 3 * t2) * y2 + (t3 - 2 * t2 + t) * v0 + (t3 - t2) * v1;
	}

	final String name;
	/** TaCZ: the last keyframe or sound, not the file's animation_length. */
	float length;
	final List<Channel> channels = new ArrayList<>();
	/** time (s) → sound id ("smpguns:<dir>/<name>") */
	final TreeMap<Float, String> sounds = new TreeMap<>();

	static SmpGunAnim empty() {
		return new SmpGunAnim("");
	}

	private SmpGunAnim(final String name) {
		this.name = name;
	}

	static Map<String, SmpGunAnim> parseAll(final JsonObject root) {
		Map<String, SmpGunAnim> out = new HashMap<>();
		JsonObject anims = root.getAsJsonObject("animations");
		for (Map.Entry<String, JsonElement> e : anims.entrySet()) {
			try {
				out.put(e.getKey(), parse(e.getKey(), e.getValue().getAsJsonObject()));
			} catch (Throwable t) {
				System.out.println("[smp] gun anim " + e.getKey() + ": " + t);
			}
		}
		return out;
	}

	static SmpGunAnim parse(final String name, final JsonObject o) {
		SmpGunAnim a = new SmpGunAnim(name);
		if (o.has("bones")) {
			for (Map.Entry<String, JsonElement> b : o.getAsJsonObject("bones").entrySet()) {
				JsonObject ch = b.getValue().getAsJsonObject();
				channel(a, b.getKey(), ch, "rotation", ROT);
				channel(a, b.getKey(), ch, "position", POS);
				channel(a, b.getKey(), ch, "scale", SCALE);
			}
		}
		if (o.has("sound_effects")) {
			for (Map.Entry<String, JsonElement> s : o.getAsJsonObject("sound_effects").entrySet()) {
				JsonElement v = s.getValue();
				JsonObject fx = v.isJsonArray() ? v.getAsJsonArray().get(0).getAsJsonObject() : v.getAsJsonObject();
				// bare names ("aa12_reload_fast_magout") have no file in TaCZ's release: kept as written, SmpGuns plays the
				// pack's alias for them (meta.json sound_alias, tools/guns_pack.py) or nothing
				if (fx.has("effect")) {
					String e = fx.get("effect").getAsString();
					float at = Float.parseFloat(s.getKey());
					a.length = Math.max(a.length, at);
					a.sounds.put(at, e.startsWith("tacz:") ? e.replace("tacz:", "smpguns:") : e);
				}
			}
		}
		return a;
	}

	private static void channel(final SmpGunAnim a, final String bone, final JsonObject ch, final String key, final int kind) {
		if (!ch.has(key)) {
			return;
		}
		JsonElement v = ch.get(key);
		List<Key> keys = new ArrayList<>();
		if (v.isJsonObject() && !isPrePost(v.getAsJsonObject())) {
			TreeMap<Float, JsonElement> sorted = new TreeMap<>();
			for (Map.Entry<String, JsonElement> k : v.getAsJsonObject().entrySet()) {
				sorted.put(Float.parseFloat(k.getKey()), k.getValue());
			}
			for (Map.Entry<Float, JsonElement> k : sorted.entrySet()) {
				keys.add(key(k.getKey(), k.getValue(), kind));
			}
		} else {
			keys.add(key(0, v, kind));
		}
		if (!keys.isEmpty()) {
			Channel c = new Channel(bone, kind, keys.toArray(new Key[0]));
			a.channels.add(c);
			a.length = Math.max(a.length, c.end());
		}
	}

	private static boolean isPrePost(final JsonObject o) {
		return o.has("pre") || o.has("post") || o.has("lerp_mode");
	}

	private static Key key(final float t, final JsonElement v, final int kind) {
		if (v.isJsonObject()) {
			JsonObject o = v.getAsJsonObject();
			float[] post = o.has("post") ? vec(o.get("post"), kind) : null;
			float[] pre = o.has("pre") ? vec(o.get("pre"), kind) : null;
			if (post == null) {
				post = pre != null ? pre : vec(null, kind);
			}
			if (pre == null) {
				pre = post;
			}
			boolean smooth = o.has("lerp_mode") && "catmullrom".equals(o.get("lerp_mode").getAsString());
			return new Key(t, pre, post, smooth);
		}
		float[] x = vec(v, kind);
		return new Key(t, x, x, false);
	}

	/** TaCZ's conversion (Animations.writeBedrock*, Model*Listener): rotation in radians as written (it becomes the
	 *  bone's additional rotation), position /16 with y negated (y-down model space), scale as is. */
	private static float[] vec(final JsonElement v, final int kind) {
		float[] r;
		if (v == null) {
			r = kind == SCALE ? new float[] {1, 1, 1} : new float[3];
		} else if (v.isJsonArray()) {
			JsonArray a = v.getAsJsonArray();
			r = new float[] {num(a.get(0)), num(a.get(1)), num(a.get(2))};
		} else {
			float s = num(v);
			r = new float[] {s, s, s};
		}
		if (kind == ROT) {
			return new float[] {(float) Math.toRadians(r[0]), (float) Math.toRadians(r[1]), (float) Math.toRadians(r[2])};
		}
		if (kind == POS) {
			return new float[] {r[0] / 16f, -r[1] / 16f, r[2] / 16f};
		}
		return r;
	}

	private static float num(final JsonElement e) {
		try {
			return e.getAsFloat();
		} catch (Throwable t) {
			return 0; // a Molang string: none in the roster
		}
	}
}
