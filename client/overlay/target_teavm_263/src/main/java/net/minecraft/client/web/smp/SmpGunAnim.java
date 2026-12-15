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
 * Plus the timed sound_effects (reload clicks, mag out/in) and the animation length. Guns (docs/GUNS-PLAN.md).
 */
final class SmpGunAnim {
	static final int ROT = 0, POS = 1, SCALE = 2;

	static final class Key {
		final float t;
		final float[] pre, post;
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

		float[] sample(final float t) {
			Key[] k = keys;
			if (k.length == 1 || t <= k[0].t) {
				return k[0].pre;
			}
			if (t >= k[k.length - 1].t) {
				return k[k.length - 1].post;
			}
			int i = 0;
			while (i < k.length - 2 && t >= k[i + 1].t) {
				i++;
			}
			Key a = k[i], b = k[i + 1];
			float span = b.t - a.t;
			float f = span <= 0 ? 1 : (t - a.t) / span;
			float[] out = new float[3];
			if (a.smooth || b.smooth) {
				float[] p0 = i > 0 ? k[i - 1].post : a.post;
				float[] p3 = i + 2 < k.length ? k[i + 2].pre : b.pre;
				for (int c = 0; c < 3; c++) {
					out[c] = catmull(p0[c], a.post[c], b.pre[c], p3[c], f);
				}
			} else {
				for (int c = 0; c < 3; c++) {
					out[c] = a.post[c] + (b.pre[c] - a.post[c]) * f;
				}
			}
			return out;
		}
	}

	static float catmull(final float p0, final float p1, final float p2, final float p3, final float t) {
		float t2 = t * t, t3 = t2 * t;
		return 0.5f * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
	}

	final String name;
	final float length;
	final boolean loop;
	final List<Channel> channels = new ArrayList<>();
	/** time (s) → sound id ("smpguns:<dir>/<name>") */
	final TreeMap<Float, String> sounds = new TreeMap<>();

	private SmpGunAnim(final String name, final float length, final boolean loop) {
		this.name = name;
		this.length = length;
		this.loop = loop;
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
		float length = o.has("animation_length") ? o.get("animation_length").getAsFloat() : 0;
		// Only the movement tracks cycle. TaCZ files mark some actions "loop": true too (kar98, rhino357 and fn_fal's
		// draw), but its state machine plays draw / shoot / reload / inspect once; honouring the flag replayed the draw
		// forever (owner 2026-12-14: "gun just keeps re-equipping").
		boolean loop = name.equals("idle") || name.startsWith("walk") || name.equals("run");
		SmpGunAnim a = new SmpGunAnim(name, length, loop);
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
					a.sounds.put(Float.parseFloat(s.getKey()), e.startsWith("tacz:") ? e.replace("tacz:", "smpguns:") : e);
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
			a.channels.add(new Channel(bone, kind, keys.toArray(new Key[0])));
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

	/** Pose the model's bones with this animation at time t (seconds). A channel replaces what earlier layers set for
	 *  that bone (blended by weight: 1 = fully this animation), so a base pose (static_idle) goes first, then the
	 *  action (draw, shoot, reload ...) on top: TaCZ's tracks work the same way. */
	void apply(final SmpGunModel m, final float t, final float weight) {
		float time = loop && length > 0 ? t % length : Math.min(t, length > 0 ? length : t);
		for (Channel c : channels) {
			SmpGunModel.Bone b = m.bones.get(c.bone);
			if (b == null) {
				continue;
			}
			float[] v = c.sample(time);
			switch (c.kind) {
				case ROT -> {
					b.ex += (v[0] - b.ex) * weight;
					b.ey += (v[1] - b.ey) * weight;
					b.ez += (v[2] - b.ez) * weight;
				}
				case POS -> {
					b.ox += (v[0] - b.ox) * weight;
					b.oy += (v[1] - b.oy) * weight;
					b.oz += (v[2] - b.oz) * weight;
				}
				default -> {
					b.sx += (v[0] - b.sx) * weight;
					b.sy += (v[1] - b.sy) * weight;
					b.sz += (v[2] - b.sz) * weight;
				}
			}
		}
	}

	boolean done(final float t) {
		return !loop && t >= length;
	}
}
