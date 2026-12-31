// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.web.WebRemoteSkins;
import net.minecraft.client.web.WebSaves;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Player skins for the SMP. Each browser keeps its own library of skin PNGs (/config/smp-skins, persisted to
 * IndexedDB); "Wear" uploads the chosen one to the gateway (POST /skin), and every client loads every player's skin
 * from our own origin (/skins/&lt;offline uuid&gt;.png), see the WebRemoteSkins hooks in client/apply_smp.py.
 */
public final class SmpSkins {
	static final String DIR = "/config/smp-skins";
	private static final String INDEX = DIR + "/index.txt"; // lines: file \t model
	private static String lastIndex;

	private SmpSkins() {
	}

	/** Replaces the "Online..." button in Options. */
	public static LayoutElement optionsButton(final Screen parent) {
		return Button.builder(Component.literal("Skins..."), b -> Minecraft.getInstance().gui.setScreen(new SmpSkinScreen(parent)))
			.width(150).build();
	}

	// ------------------------------------------------------------------ remote skins (all players)

	/** Where every client loads a player's skin from: our own origin (CSP allows only that). */
	public static String url(final String rawUuid) {
		return "/skins/" + rawUuid + ".png";
	}

	/** "slim" or "classic" for a player, as uploaded. */
	public static String model(final String rawUuid) {
		// cached per player until the skin index changes (it was a synchronous request for every skin load)
		String m = MODELS.get(rawUuid);
		if (m == null) {
			String json = getText("/skins/" + rawUuid + ".json");
			m = json != null && json.contains("\"slim\"") ? "slim" : "classic";
			if (json != null) {
				MODELS.put(rawUuid, m);
			}
		}
		return m;
	}

	private static final java.util.Map<String, String> MODELS = new java.util.HashMap<>();

	/** Poll the skin index; when anyone's skin changed, drop cached skins so they reload. */
	static void startPolling() {
		poll(text -> {
			if (text == null) {
				return;
			}
			if (lastIndex != null && !lastIndex.equals(text)) {
				MODELS.clear();
				WebRemoteSkins.clear();
			}
			lastIndex = text;
		});
	}

	// ------------------------------------------------------------------ local library

	public static final class Entry {
		private final String file;
		private final String model;

		Entry(final String file, final String model) {
			this.file = file;
			this.model = model;
		}

		public String file() {
			return this.file;
		}

		public String model() {
			return this.model;
		}
	}

	static List<Entry> list() {
		Map<String, String> models = readIndex();
		List<Entry> out = new ArrayList<>();
		String[] names = new File(DIR).list();
		if (names != null) {
			java.util.Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
			for (String n : names) {
				if (n.toLowerCase().endsWith(".png")) {
					out.add(new Entry(n, models.getOrDefault(n, "classic")));
				}
			}
		}
		return out;
	}

	/** Add a PNG to the library. Returns a problem sentence, or null. */
	static String add(final String filename, final byte[] png) {
		String problem = validate(png);
		if (problem != null) {
			return problem;
		}
		String name = sanitize(filename);
		try {
			WebSaves.mkdirs(DIR);
			WebSaves.writeFile(DIR + "/" + name, png);
			Map<String, String> models = readIndex();
			models.putIfAbsent(name, "classic");
			writeIndex(models);
		} catch (Throwable e) {
			return "the browser refused to store it";
		}
		return null;
	}

	/**
	 * Owner 12-24: the library lives only in this browser (IndexedDB), so a cookie / site-data reset or a new device lost
	 * it while the skin they wear stayed on the server. The skin this player wears, from /skins/&lt;own uuid&gt;.png (and
	 * its model), when no entry of the library has the same pixels (the gateway re-encodes every upload: the bytes differ,
	 * the picture doesn't): added as an entry. {@code done} gets the worn entry's file (found or added), or null when they
	 * wear none (the default skin: no entry) or it can't be read.
	 */
	static void recoverWorn(final java.util.function.Consumer<String> done) {
		var player = Minecraft.getInstance().player;
		if (player == null) {
			done.accept(null);
			return;
		}
		String uuid = player.getUUID().toString().replace("-", "");
		fetchWorn("/skins/" + uuid + ".png", "/skins/" + uuid + ".json", (bytes, json) -> {
			try {
				done.accept(bytes == null ? null : adopt(bytes.copyToJavaArray(), json != null && json.contains("\"slim\"") ? "slim" : "classic"));
			} catch (Throwable e) {
				System.out.println("[smp] skins: the worn skin couldn't be added to the library: " + e);
				done.accept(null);
			}
		});
	}

	/** The library entry with the same picture as {@code png}, else a new entry "worn skin" holding it. */
	static String adopt(final byte[] png, final String model) {
		return keep("worn_skin", png, model);
	}

	/** The same with a name for a new entry; it never goes over another skin of that name. Null = it couldn't be stored. */
	static String keep(final String title, final byte[] png, final String model) {
		if (validate(png) != null) {
			return null;
		}
		int[] want = pixels(png);
		if (want == null) {
			return null;
		}
		for (Entry e : list()) {
			int[] have = pixels(read(e.file()));
			if (have != null && java.util.Arrays.equals(have, want)) {
				return e.file();
			}
		}
		String base = sanitize(title), name = base;
		for (int n = 2; new File(DIR + "/" + name).exists(); n++) {
			name = base.replace(".png", "_" + n + ".png");
		}
		if (add(name, png) != null) {
			return null;
		}
		setModel(name, model);
		return name;
	}

	/** A skin's pixels (width, height, then ARGB per pixel), or null when it doesn't decode. */
	private static int[] pixels(final byte[] png) {
		if (png == null) {
			return null;
		}
		try (com.mojang.blaze3d.platform.NativeImage im = com.mojang.blaze3d.platform.NativeImage.read(png)) {
			int w = im.getWidth(), h = im.getHeight();
			int[] out = new int[2 + w * h];
			out[0] = w;
			out[1] = h;
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					int c = im.getPixel(x, y);
					out[2 + y * w + x] = (c >>> 24) == 0 ? 0 : c;   // fully transparent pixels compare equal whatever their colour
				}
			}
			return out;
		} catch (Throwable e) {
			return null;
		}
	}

	static void remove(final String file) {
		SmpLock.deleteTree(new File(DIR + "/" + file));
		Map<String, String> models = readIndex();
		models.remove(file);
		writeIndex(models);
	}

	/** Every library change is written through at once (as SmpCrashRecover does): never left to the 2 s save timer. */
	private static void durable() {
		try {
			WebSaves.flush();
		} catch (Throwable ignored) {
		}
	}

	static void setModel(final String file, final String model) {
		Map<String, String> models = readIndex();
		models.put(file, model);
		writeIndex(models);
	}

	static byte[] read(final String file) {
		return WebSaves.readFile(DIR + "/" + file);
	}

	/** Same rules as the gateway: a PNG, 64x64 or 64x32, at most 64 KB. */
	static String validate(final byte[] d) {
		if (d == null || d.length < 33) {
			return "not a PNG file";
		}
		if (d.length > 64 * 1024) {
			return "too large (max 64 KB)";
		}
		byte[] sig = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
		for (int i = 0; i < 8; i++) {
			if (d[i] != sig[i]) {
				return "not a PNG file";
			}
		}
		int w = ((d[16] & 255) << 24) | ((d[17] & 255) << 16) | ((d[18] & 255) << 8) | (d[19] & 255);
		int h = ((d[20] & 255) << 24) | ((d[21] & 255) << 16) | ((d[22] & 255) << 8) | (d[23] & 255);
		if (w != 64 || (h != 64 && h != 32)) {
			return "skins must be 64x64 or 64x32 pixels (this one is " + w + "x" + h + ")";
		}
		return null;
	}

	/** The name a picked file gets in the library (the list and the messages show the same one). */
	static String sanitize(final String filename) {
		StringBuilder out = new StringBuilder();
		String base = filename.toLowerCase().endsWith(".png") ? filename.substring(0, filename.length() - 4) : filename;
		for (int i = 0; i < base.length() && out.length() < 40; i++) {
			char c = base.charAt(i);
			out.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == ' ' ? c : '_');
		}
		String name = out.toString().trim();
		return (name.isEmpty() ? "skin" : name) + ".png";
	}

	private static Map<String, String> readIndex() {
		Map<String, String> m = new LinkedHashMap<>();
		byte[] b = WebSaves.readFile(INDEX);
		if (b != null) {
			for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
				int tab = line.indexOf('\t');
				if (tab > 0) {
					m.put(line.substring(0, tab), line.substring(tab + 1).trim());
				}
			}
		}
		return m;
	}

	private static void writeIndex(final Map<String, String> models) {
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<String, String> e : models.entrySet()) {
			sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
		}
		try {
			WebSaves.mkdirs(DIR);
			WebSaves.writeFile(INDEX, sb.toString().getBytes(StandardCharsets.UTF_8));
		} catch (Throwable ignored) {
		}
		durable();                                  // (the index is the last write of every change: add, remove, model)
	}

	// ------------------------------------------------------------------ JS bridges

	@JSFunctor
	interface TextCallback extends JSObject {
		void done(String text);
	}

	@JSFunctor
	interface FileCallback extends JSObject {
		void picked(String name, Int8Array bytes);
	}

	@JSFunctor
	interface StatusCallback extends JSObject {
		void done(int status, String text);
	}

	/** The one file picker this client allows: PNG only, marked so smp-guard.js leaves it alone. */
	@JSBody(params = "cb", script = "var i = document.createElement('input'); i.type = 'file';"
		+ " i.accept = '.png,image/png'; i.setAttribute('data-smp-skin', '1'); i.style.display = 'none';"
		+ " i.onchange = function () { var f = i.files && i.files[0]; i.remove(); if (!f) { return; }"
		+ "   if (f.size > 65536) { cb(f.name, null); return; }"
		+ "   f.arrayBuffer().then(function (ab) { cb(f.name, new Int8Array(ab)); }, function () { cb(f.name, null); }); };"
		+ " document.body.appendChild(i); i.click();")
	static native void pickPng(FileCallback cb);

	@JSBody(params = {"bytes", "model", "cb"}, script = "fetch('/skin', { method: 'POST', credentials: 'same-origin',"
		+ " headers: { 'Content-Type': 'image/png', 'X-Skin-Model': model }, body: bytes })"
		+ ".then(function (r) { return r.text().then(function (t) { cb(r.status, t); }); }, function () { cb(0, ''); });")
	static native void upload(Int8Array bytes, String model, StatusCallback cb);

	@JSBody(params = "cb", script = "fetch('/skin', { method: 'DELETE', credentials: 'same-origin' })"
		+ ".then(function (r) { cb(r.status, ''); }, function () { cb(0, ''); });")
	static native void removeRemote(StatusCallback cb);

	/** For the tests (local pages only, like SmpCarDebug): window.__smpSkins = {"worn": file|null, "files": [...]}. */
	static void probe(final String worn) {
		if (!SmpCarDebug.HERE) {
			return;
		}
		StringBuilder sb = new StringBuilder("{\"worn\":").append(worn == null ? "null" : "\"" + worn + "\"").append(",\"files\":[");
		List<Entry> l = list();
		for (int i = 0; i < l.size(); i++) {
			sb.append(i > 0 ? "," : "").append('"').append(l.get(i).file()).append('"');
		}
		setProbe(sb.append("]}").toString());
	}

	@JSBody(params = "s", script = "window.__smpSkins = s;")
	private static native void setProbe(String s);

	@JSFunctor
	interface WornCallback extends JSObject {
		void done(Int8Array png, String json);
	}

	/** The worn skin's PNG (null: none, 404) and its model json, fetched fresh (no cache). */
	@JSBody(params = {"png", "json", "cb"}, script = "fetch(png, { cache: 'no-store', credentials: 'same-origin' })"
		+ ".then(function (r) { return r.ok ? r.arrayBuffer() : null; })"
		+ ".then(function (ab) { if (!ab) { cb(null, null); return; }"
		+ "   fetch(json, { cache: 'no-store', credentials: 'same-origin' }).then(function (r) { return r.ok ? r.text() : null; })"
		+ "   .then(function (t) { cb(new Int8Array(ab), t); }, function () { cb(new Int8Array(ab), null); }); },"
		+ " function () { cb(null, null); });")
	private static native void fetchWorn(String png, String json, WornCallback cb);

	@JSBody(params = "cb", script = "var tick = function () { fetch('/skins/index.json', { cache: 'no-store' })"
		+ ".then(function (r) { return r.ok ? r.text() : null; }).then(function (t) { cb(t); }, function () {}); };"
		+ " tick(); setInterval(tick, 60000);")
	private static native void poll(TextCallback cb);

	@JSBody(params = "path", script = "try { var x = new XMLHttpRequest(); x.open('GET', path, false); x.send();"
		+ " return x.status === 200 ? x.responseText : null; } catch (e) { return null; }")
	private static native String getText(String path);
}
