// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.web.WebSaves;
import org.teavm.jso.JSBody;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Curated shader and resource packs. The site ships {@code smp-packs/manifest.json} plus the zips
 * (client/post_stage.py): pinned Modrinth CDN URLs + sha1 (or our own origin for test packs). At boot, before
 * Minecraft scans its pack folders:
 * <ul>
 *   <li>every zip in /config/shaderpacks and /resourcepacks that is NOT in the manifest is deleted
 *       (undoes anything injected into IndexedDB);</li>
 *   <li>installed curated zips are re-hashed (a swapped file under a curated name is deleted);</li>
 *   <li>missing ones download in the background (fetch, never a frozen page) and are installed by {@link #poll}
 *       once their sha1 checks out; a failed download is retried on the next boot only;</li>
 *   <li>a shader selection naming a non-curated pack is reset to Off.</li>
 * </ul>
 * /downloads (server-pushed resource packs) is left alone.
 */
public final class SmpPacks {
	static final String SHADER_DIR = "/config/shaderpacks";
	static final String RESOURCE_DIR = "/resourcepacks";
	private static final String STATE = "/config/smp-packs.json"; // kind/file -> sha1 we last installed
	private static final String LS_SHADER_SELECTED = "minecraft.shaderpack.selected";

	/** file name -> sha1 */
	private static final Map<String, String> SHADERS = new LinkedHashMap<>();
	private static final Map<String, String> RESOURCES = new LinkedHashMap<>();
	/** file name -> download URL (cdn.modrinth.com, or smp-packs/... on our own origin) */
	private static final Map<String, String> URLS = new HashMap<>();
	private static boolean synced;

	private SmpPacks() {
	}

	public static boolean isShaderAllowed(final String name) {
		return SHADERS.containsKey(name);
	}

	public static boolean isResourcePackAllowed(final String name) {
		return RESOURCES.containsKey(name);
	}

	static void sync() {
		if (synced) {
			return;
		}
		synced = true;
		String text = getText("smp-packs/manifest.json");
		if (text == null) {
			System.out.println("[smp] no pack manifest; all shader/resource packs removed");
		} else {
			try {
				JsonObject m = JsonParser.parseString(text).getAsJsonObject();
				read(m.getAsJsonArray("shaderpacks"), SHADERS);
				read(m.getAsJsonArray("resourcepacks"), RESOURCES);
			} catch (Throwable e) {
				System.out.println("[smp] bad pack manifest: " + e);
			}
		}
		state = readState();
		purge(SHADER_DIR, SHADERS);
		purge(RESOURCE_DIR, RESOURCES);
		install("shaderpacks", SHADER_DIR, SHADERS, state);
		install("resourcepacks", RESOURCE_DIR, RESOURCES, state);
		writeState(state);
		fixShaderSelection();
		writeIcons();
	}

	// ---- the input-badge icons (client/icons, embedded at build time as SmpIconsPack): always present and on ----
	static final String ICONS = "smp-icons.zip";
	static final String ICONS_ID = "file/" + ICONS;
	/** The gun pack (tools/guns_pack.py: TaCZ models, animations, sounds): served from our origin like a test pack,
	 *  always on, never offered in the pack screen's "available" list as something to switch off. */
	static final String GUNS = "smp-guns.zip";
	static final String GUNS_ID = "file/" + GUNS;

	/** Write the embedded icon pack to /resourcepacks when it's missing or not ours (before Minecraft scans packs). */
	static void writeIcons() {
		try {
			byte[] data = java.util.Base64.getDecoder().decode(SmpIconsPack.DATA);
			String path = RESOURCE_DIR + "/" + ICONS;
			byte[] have = WebSaves.readFile(path);
			if (have == null || !sha1(have).equals(SmpIconsPack.SHA1)) {
				WebSaves.writeFile(path, data);
			}
		} catch (Throwable t) {
			System.out.println("[smp] icon pack: " + t);
		}
	}

	/**
	 * Put the icon pack into options.txt's resourcePacks (last = on top; it only adds private-use glyphs) before the
	 * options are read, so it's on from the first frame without a resource reload, and back on every boot even if a
	 * player switched it off.
	 */
	public static void enableIcons(final File optionsFile) {
		sync();   // the manifest decides whether the gun pack is wanted (normally already done by SmpLock.early)
		try {
			String text = net.minecraft.client.OptionsStorage.read(optionsFile);
			if (text == null) {
				return;
			}
			String[] lines = text.split("\n", -1);
			boolean found = false;
			for (int i = 0; i < lines.length; i++) {
				if (!lines[i].startsWith("resourcePacks:")) {
					continue;
				}
				found = true;
				JsonArray arr;
				try {
					arr = JsonParser.parseString(lines[i].substring("resourcePacks:".length())).getAsJsonArray();
				} catch (Throwable bad) {
					arr = new JsonArray();
					arr.add("vanilla");
				}
				JsonArray out = new JsonArray();
				for (JsonElement e : arr) {
					String id = e.getAsString();
					if (!ICONS_ID.equals(id) && !GUNS_ID.equals(id)) {
						out.add(id);
					}
				}
				if (RESOURCES.containsKey(GUNS)) {
					out.add(GUNS_ID);   // guns below the icons (the icon pack only adds glyphs; order doesn't clash)
				}
				out.add(ICONS_ID);
				if (out.equals(arr)) {
					return;
				}
				arr = out;
				lines[i] = "resourcePacks:" + arr;
			}
			String out = String.join("\n", lines);
			if (!found) {
				out = out + (out.endsWith("\n") || out.isEmpty() ? "" : "\n") + "resourcePacks:[\"vanilla\","
					+ (RESOURCES.containsKey(GUNS) ? "\"" + GUNS_ID + "\"," : "") + "\"" + ICONS_ID + "\"]\n";
			}
			net.minecraft.client.OptionsStorage.write(optionsFile, out);
		} catch (Throwable t) {
			System.out.println("[smp] icon pack option: " + t);
		}
	}

	private static void read(final JsonArray list, final Map<String, String> into) {
		if (list == null) {
			return;
		}
		for (JsonElement e : list) {
			try {                   // one malformed entry must not drop the whole list (that would purge every pack)
				JsonObject o = e.getAsJsonObject();
				String file = o.get("file").getAsString();
				String url = o.get("url").getAsString();
				String sha1 = o.get("sha1").getAsString().toLowerCase();
				boolean urlOk = url.startsWith("https://cdn.modrinth.com/") || url.startsWith("smp-packs/");
				if (urlOk && sha1.matches("[0-9a-f]{40}") && file.indexOf('/') < 0 && file.indexOf('\\') < 0
						&& file.toLowerCase().endsWith(".zip")) {
					into.put(file, sha1);
					URLS.put(file, url);
				}
			} catch (Throwable t) {
				System.out.println("[smp] skipped a bad manifest entry: " + t);
			}
		}
	}

	private static void purge(final String dir, final Map<String, String> allowed) {
		File d = new File(dir);
		String[] names = d.list();
		if (names == null) {
			return;
		}
		for (String n : names) {
			File f = new File(d, n);
			// only zips (and any folders) are packs; keep shader option files (<pack>.zip.txt) and selected.txt
			boolean pack = f.isDirectory() || n.toLowerCase().endsWith(".zip");
			if (pack && !allowed.containsKey(n) && !(RESOURCE_DIR.equals(dir) && ICONS.equals(n))) {
				SmpLock.deleteTree(f);
				System.out.println("[smp] removed non-curated pack " + dir + "/" + n);
			}
		}
	}

	/** A download in flight: written by {@link #poll} once the browser has it. */
	private record Pending(String kind, String dir, String file, String sha1) {}
	private static final Map<String, Pending> PENDING = new LinkedHashMap<>();
	/** Installed packs whose bytes still need the background check (one at a time, a few seconds after boot). */
	private static final Map<String, Pending> VERIFY = new LinkedHashMap<>();
	private static String verifying;
	private static long verifyAt;                               // a few seconds after boot: off the busy start
	private static Map<String, String> state;

	private static void install(final String kind, final String dir, final Map<String, String> wanted, final Map<String, String> st) {
		for (Map.Entry<String, String> e : wanted.entrySet()) {
			String path = dir + "/" + e.getKey();
			String key = kind + "/" + e.getKey();
			if (new File(path).isFile() && e.getValue().equals(st.get(key))) {
				// installed before: used right away, its bytes re-checked off the boot path (review COVL-13: hashing
				// ~17 MB in wasm on every page load / server hop). The state file is player-writable, so it's still checked.
				VERIFY.put(key, new Pending(kind, dir, e.getKey(), e.getValue()));
				verifyAt = System.currentTimeMillis() + 5000;
				continue;
			}
			if (new File(path).isFile()) {
				// never trust the state file alone (it's player-writable): the bytes must still be the curated ones
				byte[] have = WebSaves.readFile(path);
				if (have != null && sha1(have).equals(e.getValue())) {
					st.put(key, e.getValue());
					continue;
				}
				SmpLock.deleteTree(new File(path));
				st.remove(key);
				System.out.println("[smp] " + key + " didn't match its checksum: removed, downloading again");
			}
			PENDING.put(key, new Pending(kind, dir, e.getKey(), e.getValue()));
			startFetch(key, URLS.get(e.getKey()));
		}
	}

	private static String sha1(final byte[] data) {
		return com.google.common.hash.Hashing.sha1().hashBytes(data).toString();
	}

	/** Every frame (SmpLock.frame): install the downloads that finished. Cheap when nothing is pending. */
	static void poll() {
		verify();
		if (PENDING.isEmpty()) {
			return;
		}
		for (String key : new java.util.ArrayList<>(PENDING.keySet())) {
			int st = fetchState(key);            // 0 pending, 1 done, -1 failed
			if (st == 0) {
				continue;
			}
			Pending p = PENDING.remove(key);
			Int8Array bytes = st == 1 ? takeFetched(key) : null;
			if (bytes == null) {
				System.out.println("[smp] could not download " + key + " (tried again next time the page loads)");
				continue;
			}
			byte[] data = bytes.copyToJavaArray();
			if (!sha1(data).equals(p.sha1())) {
				System.out.println("[smp] checksum mismatch for " + key + ", not installed");
				continue;
			}
			try {
				WebSaves.mkdirs(p.dir());
				WebSaves.writeFile(p.dir() + "/" + p.file(), data);
				state.put(key, p.sha1());
				writeState(state);
				System.out.println("[smp] installed " + key);
				if (GUNS.equals(p.file())) {
					enableGunsNow();
				}
			} catch (Throwable t) {
				System.out.println("[smp] could not store " + key + ": " + t);
			}
		}
	}

	/** The gun pack arrived after boot (first visit, or a new version): select it and reload resources once. */
	private static void enableGunsNow() {
		try {
			net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
			net.minecraft.server.packs.repository.PackRepository repo = mc.getResourcePackRepository();
			repo.reload();
			java.util.List<String> sel = new java.util.ArrayList<>(repo.getSelectedIds());
			sel.remove(GUNS_ID);
			int icons = sel.indexOf(ICONS_ID);
			sel.add(icons >= 0 ? icons : sel.size(), GUNS_ID);
			repo.setSelected(sel);
			mc.options.resourcePacks.clear();
			mc.options.resourcePacks.addAll(sel);
			mc.options.save();
			mc.reloadResourcePacks().thenRun(SmpGuns::reset);
		} catch (Throwable t) {
			System.out.println("[smp] gun pack: " + t);
		}
	}

	// the background check reads the file in pieces and hashes them a few ms per frame: no copy of the whole pack
	// (it was read into a Java array and copied again for WebCrypto, ~70 MB for the gun pack, 5 s after boot: in the
	// middle of joining, when a phone has the least room)
	private static java.io.InputStream verifyIn;
	private static com.google.common.hash.Hasher verifyHash;
	private static final byte[] VERIFY_BUF = new byte[256 << 10];
	private static final long VERIFY_SLICE_NS = 3_000_000L;     // per frame

	private static void verify() {
		if (VERIFY.isEmpty() || System.currentTimeMillis() < verifyAt) {
			return;
		}
		if (verifying == null) {
			verifying = VERIFY.keySet().iterator().next();
			Pending p = VERIFY.get(verifying);
			try {
				verifyIn = new java.io.FileInputStream(p.dir() + "/" + p.file());
				verifyHash = com.google.common.hash.Hashing.sha1().newHasher();
			} catch (java.io.IOException e) {
				verified("");                                     // gone
			}
			return;
		}
		long until = System.nanoTime() + VERIFY_SLICE_NS;
		try {
			do {
				int n = verifyIn.read(VERIFY_BUF);
				if (n < 0) {
					verified(verifyHash.hash().toString());
					return;
				}
				verifyHash.putBytes(VERIFY_BUF, 0, n);
			} while (System.nanoTime() < until);
		} catch (java.io.IOException e) {
			verified("");
		}
	}

	private static void verified(final String got) {
		if (verifyIn != null) {
			try {
				verifyIn.close();
			} catch (java.io.IOException ignored) {
			}
		}
		verifyIn = null;
		verifyHash = null;
		Pending p = VERIFY.remove(verifying);
		String key = verifying;
		verifying = null;
		if (got.equals(p.sha1())) {
			System.out.println("[smp] checked " + key);
			return;
		}
		SmpLock.deleteTree(new File(p.dir() + "/" + p.file()));
		state.remove(key);
		writeState(state);
		System.out.println("[smp] " + key + " didn't match its checksum: removed, downloading again");
		PENDING.put(key, p);
		startFetch(key, URLS.get(p.file()));
	}

	private static void fixShaderSelection() {
		String sel = SHADER_DIR + "/selected.txt";
		byte[] b = WebSaves.readFile(sel);
		String s = b == null ? "" : new String(b, StandardCharsets.UTF_8).trim();
		if (!s.isEmpty() && !SHADERS.containsKey(s)) {
			try {
				WebSaves.writeFile(sel, new byte[0]);
			} catch (Throwable ignored) {
			}
			lsSet(LS_SHADER_SELECTED, "");
			System.out.println("[smp] shader selection reset (not curated): " + s);
		}
	}

	private static Map<String, String> readState() {
		Map<String, String> state = new HashMap<>();
		byte[] b = WebSaves.readFile(STATE);
		if (b != null) {
			try {
				JsonObject o = JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
				for (String k : o.keySet()) {
					state.put(k, o.get(k).getAsString());
				}
			} catch (Throwable ignored) {
			}
		}
		return state;
	}

	private static void writeState(final Map<String, String> state) {
		JsonObject o = new JsonObject();
		for (Map.Entry<String, String> e : state.entrySet()) {
			boolean shader = e.getKey().startsWith("shaderpacks/");
			String file = e.getKey().substring(e.getKey().indexOf('/') + 1);
			if ((shader ? SHADERS : RESOURCES).containsKey(file)) {
				o.addProperty(e.getKey(), e.getValue());
			}
		}
		try {
			WebSaves.writeFile(STATE, o.toString().getBytes(StandardCharsets.UTF_8));
		} catch (Throwable ignored) {
		}
	}

	@JSBody(params = "path", script = "try { var x = new XMLHttpRequest(); x.open('GET', path, false); x.send();"
		+ " return x.status === 200 ? x.responseText : null; } catch (e) { return null; }")
	private static native String getText(String path);

	// background downloads (no synchronous XHR for megabytes: the page froze at boot): fetch + a 2 min timeout
	@JSBody(params = {"key", "url"}, script = "var m = window.__smpPackDl || (window.__smpPackDl = {});"
		+ " var c = typeof AbortController === 'function' ? new AbortController() : null;"
		+ " var t = setTimeout(function () { if (c) { c.abort(); } }, 120000);"
		+ " m[key] = { s: 0, b: null };"
		+ " fetch(url, c ? { signal: c.signal } : {}).then(function (r) { if (!r.ok) { throw new Error('HTTP ' + r.status); }"
		+ "   return r.arrayBuffer(); })"
		+ " .then(function (b) { clearTimeout(t); m[key] = { s: 1, b: new Int8Array(b) }; })"
		+ " .catch(function () { clearTimeout(t); m[key] = { s: -1, b: null }; });")
	private static native void startFetch(String key, String url);

	@JSBody(params = "key", script = "var m = window.__smpPackDl; return m && m[key] ? m[key].s : -1;")
	private static native int fetchState(String key);

	@JSBody(params = "key", script = "var m = window.__smpPackDl; var e = m && m[key]; if (!e) { return null; }"
		+ " delete m[key]; return e.b;")
	private static native Int8Array takeFetched(String key);

	@JSBody(params = {"k", "v"}, script = "try { window.localStorage.setItem(k, v); } catch (e) {}")
	private static native void lsSet(String k, String v);
}
