// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * The private car pack (Immersive Vehicles' official packs, with the authors' permission for this server only), staged
 * behind the login as single files under /game/smp-cars/ (client/post_stage.py). Once somebody is in the world, the part
 * every car needs (car.json, geometry, parts, each car's first paint: about 1.6 MB) comes in the background, a few files at
 * a time; any other paint only when a car wears it. Nothing here blocks a frame: one file is parsed or decoded per frame.
 */
final class SmpCarPack {
	private static final String ROOT = "smp-cars/assets/smpcars/";
	private static final int AT_ONCE = 4, TRIES = 5;

	private static final ArrayDeque<String> want = new ArrayDeque<>();
	private static final Set<String> asked = new HashSet<>();
	private static final Map<String, Integer> tries = new HashMap<>();
	private static final Map<String, byte[]> files = new HashMap<>();     // here, not used yet
	private static final Map<String, Identifier> textures = new HashMap<>();
	private static final Map<String, SmpCarDef> defs = new LinkedHashMap<>();   // null = known, not loaded yet
	private static final Map<String, List<String>> needs = new HashMap<>();
	private static int loading;
	private static boolean started, missing;
	private static Identifier white;

	private SmpCarPack() {
	}

	/** Has this site cars at all? (the credits line) */
	static boolean present() {
		return !defs.isEmpty();
	}

	/** Every car's id, once the index is here. */
	static Set<String> ids() {
		return defs.keySet();
	}

	/** The car's definition, or null while it is still on its way (or doesn't exist). */
	static SmpCarDef def(final String id) {
		return defs.get(id);
	}

	/** A pack texture, or null while it is on its way (which this call starts). */
	static Identifier texture(final String path) {
		Identifier t = textures.get(path);
		if (t == null) {
			ask(path, true);
		}
		return t;
	}

	/** A plain white texture: lamps' light, flares, beams. */
	static Identifier white() {
		if (white == null) {
			NativeImage img = new NativeImage(4, 4, false);
			for (int i = 0; i < 16; i++) {
				img.setPixel(i & 3, i >> 2, -1);
			}
			white = register("white", img);
		}
		return white;
	}

	private static Identifier register(final String name, final NativeImage img) {
		Identifier id = Identifier.fromNamespaceAndPath("smp", "cars/" + name);
		Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "smp car " + name, img));
		return id;
	}

	private static void ask(final String path, final boolean first) {
		if (missing || !asked.add(path)) {
			return;
		}
		if (first) {
			want.addFirst(path);
		} else {
			want.addLast(path);
		}
	}

	/** Every frame, in a world. */
	static void frame() {
		if (missing) {
			return;
		}
		if (!started) {
			started = true;
			ask("index.json", true);
		}
		while (loading < AT_ONCE && !want.isEmpty()) {
			String path = want.poll();
			loading++;
			fetch(ROOT + path, bytes -> got(path, bytes));
		}
		work();
	}

	private static void got(final String path, final Int8Array bytes) {
		loading--;
		if (bytes != null) {
			files.put(path, bytes.copyToJavaArray());
			return;
		}
		int n = tries.merge(path, 1, Integer::sum);
		if (n >= TRIES) {
			if (path.equals("index.json")) {
				missing = true;                    // this site was built without the car pack
			}
			System.out.println("[smp] cars: no " + path);
			return;
		}
		again(() -> want.addLast(path), 2000 * n);
	}

	/** One piece of work: the index, a car's file list, a car, or a picture. */
	private static void work() {
		if (defs.isEmpty()) {
			byte[] index = files.remove("index.json");
			if (index != null) {
				JsonArray cars = JsonParser.parseString(SmpCarDef.text(index)).getAsJsonObject().getAsJsonArray("cars");
				for (int i = 0; i < cars.size(); i++) {
					JsonObject c = cars.get(i).getAsJsonObject();
					defs.put(c.get("id").getAsString(), null);
					ask(c.get("car").getAsString(), false);
					ask(c.getAsJsonArray("variants").get(0).getAsJsonObject().getAsJsonArray("textures").get(0).getAsString(), false);
				}
			}
			return;
		}
		boolean waiting = false;
		for (Map.Entry<String, SmpCarDef> e : defs.entrySet()) {
			if (e.getValue() != null) {
				continue;
			}
			waiting = true;
			String id = e.getKey(), car = "cars/" + id + "/car.json";
			List<String> need = needs.get(id);
			byte[] json = files.get(car);
			if (json == null) {
				continue;
			}
			if (need == null) {
				need = SmpCarDef.needs(json);
				needs.put(id, need);
				for (String n : need) {
					ask(n, false);
				}
				return;
			}
			boolean all = true;
			for (String n : need) {
				all &= n.endsWith(".png") || files.containsKey(n);
			}
			if (all) {
				try {
					SmpCarDef d = SmpCarDef.parse(json, files::get);
					SmpCarScene.bounds(d);
					e.setValue(d);
				} catch (Throwable t) {
					System.out.println("[smp] cars: " + id + ": " + t);
					e.setValue(BROKEN);
				}
				files.remove(car);
				return;
			}
		}
		if (!waiting) {
			files.keySet().removeIf(f -> f.endsWith(".bin"));     // every car is parsed: the geometry's bytes can go
		}
		for (Map.Entry<String, byte[]> e : files.entrySet()) {
			if (e.getKey().endsWith(".png")) {
				String path = e.getKey();
				byte[] png = files.remove(path);
				try {
					textures.put(path, register(path.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_"), NativeImage.read(png)));
				} catch (Throwable t) {
					System.out.println("[smp] cars: " + path + ": " + t);
				}
				return;
			}
		}
	}

	/** A car whose files don't parse: never drawn. */
	static final SmpCarDef BROKEN = new SmpCarDef();

	/** For the lab: what is here. */
	static String state() {
		int n = 0;
		for (SmpCarDef d : defs.values()) {
			n += d != null && d != BROKEN ? 1 : 0;
		}
		return "\"cars\":" + defs.size() + ",\"ready\":" + n + ",\"textures\":" + textures.size() + ",\"loading\":" + (loading + want.size() + files.size());
	}

	@JSFunctor
	interface Got extends JSObject {
		void done(Int8Array bytes);
	}

	@JSFunctor
	interface Later extends JSObject {
		void run();
	}

	@JSBody(params = {"url", "cb"}, script = "fetch(url, { credentials: 'same-origin' }).then(function (r) {"
		+ " if (!r.ok) { throw new Error('HTTP ' + r.status); } return r.arrayBuffer(); })"
		+ ".then(function (b) { cb(new Int8Array(b)); }, function () { cb(null); });")
	private static native void fetch(String url, Got cb);

	@JSBody(params = {"f", "ms"}, script = "setTimeout(f, ms);")
	private static native void again(Later f, int ms);
}
