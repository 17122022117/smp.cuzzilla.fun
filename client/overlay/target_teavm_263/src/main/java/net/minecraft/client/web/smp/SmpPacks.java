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
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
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
	private static final Map<String, Long> SIZES = new HashMap<>();   // manifest sizes: download progress, one buffer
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
	 *  always on (see "forced packs"). */
	static final String GUNS = "smp-guns.zip";
	static final String GUNS_ID = "file/" + GUNS;

	// ---- forced packs (owner 2026-12-28): the two above can't be switched off, moved or covered by another pack ----
	// FolderRepositorySource makes them required + fixed, PackRepository keeps them on top, the pack screen doesn't list
	// them. leftOut: resources didn't load even with nothing but ours on, so one of ours is broken; until the page loads
	// again the game runs without them.
	private static boolean leftOut;

	public static boolean isForced(final String file) {
		return ICONS.equals(file) || GUNS.equals(file);
	}

	public static boolean leftOut(final String file) {
		return leftOut && isForced(file);
	}

	/** Minecraft.webDropPacks. True once: ours are off now, load the resources again. */
	static boolean leaveOut() {
		if (leftOut) {
			return false;
		}
		leftOut = true;
		System.out.println("[smp] resources didn't load with our own packs: going on without them until the page loads again");
		net.minecraft.client.Minecraft.getInstance().getResourcePackRepository().reload();
		return true;
	}

	/** Write the embedded icon pack to /resourcepacks when it's missing or not ours (before Minecraft scans packs). */
	static void writeIcons() {
		try {
			byte[] data = java.util.Base64.getDecoder().decode(SmpIconsPack.data());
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
	 * options are read. They'd be on without it (forced packs); written down, the list in options.txt is the one the
	 * repository has, so nothing looks changed, and a client from before that still starts with them.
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
					if (o.has("size")) {
						SIZES.put(file, o.get("size").getAsLong());
					}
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
	/** Packs this browser had before (an older version, or a copy that no longer checks out): an update, not a first visit. */
	private static final java.util.Set<String> HAD = new java.util.HashSet<>();
	/** Downloads tried again in this session (a failed or corrupt one gets RETRIES more goes, RETRY_MS apart). */
	private static final Map<String, Integer> TRIES = new HashMap<>();
	static final int RETRIES = 2;
	static final int RETRY_MS = 20_000;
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
			if (st.containsKey(key)) {
				HAD.add(key);
			}
			if (new File(path).isFile()) {
				HAD.add(key);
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
			fetch(key, e.getKey());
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
			if (fetchState(key) != 0 && take(key) && key.endsWith("/" + GUNS)) {
				enableGunsNow();
			}
		}
	}

	/** A finished download (fetchState != 0): checked and stored. True when it's installed now. */
	private static boolean take(final String key) {
		int st = fetchState(key);                // 0 pending, 1 done, -1 failed
		Pending p = PENDING.remove(key);
		Int8Array bytes = st == 1 ? takeFetched(key) : null;
		if (p == null) {
			return false;
		}
		if (bytes == null) {
			System.out.println("[smp] could not download " + key + retryNote(key, p));
			return false;
		}
		byte[] data = bytes.copyToJavaArray();
		bytes = null;
		if (!sha1(data).equals(p.sha1())) {
			data = null;
			System.out.println("[smp] checksum mismatch for " + key + ", not installed" + retryNote(key, p));
			return false;
		}
		try {
			WebSaves.mkdirs(p.dir());
			WebSaves.writeFile(p.dir() + "/" + p.file(), data);
			state.put(key, p.sha1());
			writeState(state);
			System.out.println("[smp] installed " + key);
			return true;
		} catch (Throwable t) {
			System.out.println("[smp] could not store " + key + ": " + t);
			return false;
		}
	}

	/**
	 * A download that failed or arrived broken is tried again in this session (a blip on a phone's connection used to
	 * leave the player without gun models until they thought of reloading the page): RETRIES more goes, RETRY_MS apart;
	 * {@link #poll} installs it when it comes. After that, the next page load tries again as before.
	 */
	private static String retryNote(final String key, final Pending p) {
		int n = TRIES.getOrDefault(key, 0);
		if (n >= RETRIES) {
			return " (tried again next time the page loads)";
		}
		TRIES.put(key, n + 1);
		later(() -> {
			if (!PENDING.containsKey(key) && !new File(p.dir() + "/" + p.file()).isFile()) {
				PENDING.put(key, p);
				fetch(key, p.file());
			}
		}, RETRY_MS);
		return " (trying again in " + RETRY_MS / 1000 + " s)";
	}

	// ---- first visit (owner 2026-12-21): the game starts once the gun pack is here, so resources load once ----
	// Without it the world loaded without guns, the pack arrived ~half a minute later and every resource loaded again
	// (~1 GB at the peak on a first visit, a phone's limit). The boot screen stays up meanwhile and says what it's doing.
	// A failed download goes on at once; a slow one at most WAIT_MAX_MS (60 s, the boot screen gives up at 90), or after
	// WAIT_STALL_MS with no bytes: then the game starts without guns and the pack comes in later, as before.
	static final int WAIT_MAX_MS = 60_000;
	static final int WAIT_STALL_MS = 15_000;
	private static long waitStart;
	private static long waitLastBytesAt;
	private static int waitLastBytes = -1;

	@JSFunctor
	private interface Tick extends JSObject {
		void run();
	}

	/** WebMain: WebSaves.restore(() -> beforeBoot(() -> boot(canvas))). Calls boot once, now or when the pack is in. */
	public static void beforeBoot(final Runnable boot) {
		String key = "resourcepacks/" + GUNS;
		try {
			SmpLock.early();                     // the pack sync (idempotent; boot() calls it again)
		} catch (Throwable t) {
			System.out.println("[smp] packs before boot: " + t);
		}
		if (!PENDING.containsKey(key)) {
			boot.run();                          // stored already (every visit after the first) or not wanted
			return;
		}
		waitStart = waitLastBytesAt = System.currentTimeMillis();
		Long size = SIZES.get(GUNS);
		showWait(0, size != null ? size.intValue() : 0);
		later(new Tick() {
			@Override
			public void run() {
				waitTick(key, boot, this);
			}
		}, 100);
	}

	private static void waitTick(final String key, final Runnable boot, final Tick self) {
		long now = System.currentTimeMillis();
		int st = fetchState(key);
		int got = fetchGot(key);
		if (got != waitLastBytes) {
			waitLastBytes = got;
			waitLastBytesAt = now;
		}
		Long size = SIZES.get(GUNS);
		int total = size != null ? size.intValue() : 0;
		boolean ready = false;
		String why = null;
		if (st != 0) {
			ready = take(key);
			why = ready ? null : "the download failed";
		} else if (now - waitStart > WAIT_MAX_MS) {
			why = "still downloading after " + WAIT_MAX_MS / 1000 + " s";
		} else if (now - waitLastBytesAt > WAIT_STALL_MS) {
			why = "no data for " + WAIT_STALL_MS / 1000 + " s";
		}
		if (st == 0 && why == null) {
			showWait(got, total);
			later(self, 100);
			return;
		}
		if (ready) {
			System.out.println("[smp] gun pack ready before the game started (" + (now - waitStart) + " ms): one resource load");
			stage("guns ready · starting", 100);
		} else {
			// the pack keeps downloading in the background, or is tried again (retryNote); poll installs it and reloads
			// once, as on a server hop
			System.out.println("[smp] starting without the gun pack: " + why + " (it loads in the world when it arrives)");
			stage("starting · the guns arrive in a moment", 100);
		}
		boot.run();
	}

	private static void showWait(final int got, final int total) {
		boolean update = HAD.contains("resourcepacks/" + GUNS);
		stage(fmtStage(update ? "updating the guns…" : "downloading the guns…", got, total, update ? "one time" : "first visit only"),
			total > 0 ? Math.min(100, 100.0 * got / total) : -1);
	}

	static String fmtStage(final String what, final int got, final int total, final String note) {
		String mb = String.valueOf(Math.round(got / 1048576.0));
		return what + " " + mb + (total > 0 ? " / " + Math.round(total / 1048576.0) : "") + " MB · " + note;
	}

	/** The gun pack arrived after boot (first visit, or a new version): select it and reload resources once. */
	private static void enableGunsNow() {
		if (leftOut) {
			return;
		}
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
		fetch(key, p.file());
	}

	private static void fetch(final String key, final String file) {
		Long size = SIZES.get(file);
		startFetch(key, URLS.get(file), size != null && size > 0 && size < (1L << 30) ? size.intValue() : 0);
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

	// background downloads (no synchronous XHR for megabytes: the page froze at boot): fetch, given up after 2 min without
	// an answer or 30 s without a byte once it streams (a fixed 2 min for the whole file threw the 35 MB gun pack away on
	// every visit below ~2.4 Mbit/s: a phone on a weak signal never got the guns). Read as a
	// stream into one buffer of the manifest's size (progress for the boot screen, no second copy); without a size or a
	// readable body, the whole response at once as before. A size mismatch fails the checksum, so it's never installed.
	@JSBody(params = {"key", "url", "size"}, script = "var m = window.__smpPackDl || (window.__smpPackDl = {});"
		+ " var c = typeof AbortController === 'function' ? new AbortController() : null;"
		+ " var t = 0, arm = function (ms) { clearTimeout(t); t = setTimeout(function () { if (c) { c.abort(); } }, ms); };"
		+ " arm(120000);"
		+ " var e = m[key] = { s: 0, b: null, got: 0 };"
		+ " var fail = function () { clearTimeout(t); m[key] = { s: -1, b: null, got: e.got }; };"
		+ " fetch(url, c ? { signal: c.signal } : {}).then(function (r) { if (!r.ok) { throw new Error('HTTP ' + r.status); }"
		+ "   if (!size || !r.body || typeof r.body.getReader !== 'function') {"
		+ "     return r.arrayBuffer().then(function (b) { clearTimeout(t); m[key] = { s: 1, b: new Int8Array(b), got: b.byteLength }; }); }"
		+ "   var buf = new Int8Array(size), rd = r.body.getReader(), over = false;"
		+ "   var pump = function () { return rd.read().then(function (x) {"
		+ "     if (x.done) { clearTimeout(t); m[key] = { s: 1, b: over ? new Int8Array(0) : buf.subarray(0, e.got), got: e.got }; return; }"
		+ "     var v = x.value; arm(30000); if (e.got + v.byteLength > size) { over = true; } else { buf.set(v, e.got); }"
		+ "     e.got += v.byteLength; return pump(); }); };"
		+ "   return pump(); })"
		+ " .catch(fail);")
	private static native void startFetch(String key, String url, int size);

	@JSBody(params = "key", script = "var m = window.__smpPackDl; return m && m[key] ? (m[key].got | 0) : 0;")
	private static native int fetchGot(String key);

	@JSBody(params = {"f", "ms"}, script = "setTimeout(f, ms);")
	private static native void later(Tick f, int ms);

	// the boot screen (minecraft-web-shell.js): its bar only grows, so the gun pack's own progress sets the width itself
	@JSBody(params = {"text", "pct"}, script = "try { var sh = window.MinecraftWeb; if (sh && sh.bootStage) { sh.bootStage(text, null); }"
		+ " var f = document.getElementById('fill'); if (f && pct >= 0) { f.style.width = pct + '%'; }"
		+ " var b = document.getElementById('boot'); if (b && pct >= 0) { b.setAttribute('aria-valuenow', String(Math.round(pct))); } } catch (e) {}")
	private static native void stage(String text, double pct);

	@JSBody(params = "key", script = "var m = window.__smpPackDl; return m && m[key] ? m[key].s : -1;")
	private static native int fetchState(String key);

	@JSBody(params = "key", script = "var m = window.__smpPackDl; var e = m && m[key]; if (!e) { return null; }"
		+ " delete m[key]; return e.b;")
	private static native Int8Array takeFetched(String key);

	@JSBody(params = {"k", "v"}, script = "try { window.localStorage.setItem(k, v); } catch (e) {}")
	private static native void lsSet(String k, String v);
}
