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
 *   <li>missing or changed curated zips are downloaded and their sha1 verified;</li>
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
		Map<String, String> state = readState();
		purge(SHADER_DIR, SHADERS);
		purge(RESOURCE_DIR, RESOURCES);
		install("shaderpacks", SHADER_DIR, SHADERS, state);
		install("resourcepacks", RESOURCE_DIR, RESOURCES, state);
		writeState(state);
		fixShaderSelection();
	}

	private static void read(final JsonArray list, final Map<String, String> into) {
		if (list == null) {
			return;
		}
		for (JsonElement e : list) {
			JsonObject o = e.getAsJsonObject();
			String file = o.get("file").getAsString();
			String url = o.get("url").getAsString();
			boolean urlOk = url.startsWith("https://cdn.modrinth.com/") || url.startsWith("smp-packs/");
			if (urlOk && file.indexOf('/') < 0 && file.indexOf('\\') < 0 && file.toLowerCase().endsWith(".zip")) {
				into.put(file, o.get("sha1").getAsString().toLowerCase());
				URLS.put(file, url);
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
			if (pack && !allowed.containsKey(n)) {
				SmpLock.deleteTree(f);
				System.out.println("[smp] removed non-curated pack " + dir + "/" + n);
			}
		}
	}

	private static void install(final String kind, final String dir, final Map<String, String> wanted, final Map<String, String> state) {
		for (Map.Entry<String, String> e : wanted.entrySet()) {
			String path = dir + "/" + e.getKey();
			String key = kind + "/" + e.getKey();
			if (new File(path).isFile() && e.getValue().equals(state.get(key))) {
				continue;
			}
			Int8Array bytes = getBytes(URLS.get(e.getKey()));
			if (bytes == null) {
				System.out.println("[smp] could not download " + key);
				continue;
			}
			byte[] data = bytes.copyToJavaArray();
			String sha1 = com.google.common.hash.Hashing.sha1().hashBytes(data).toString();
			if (!sha1.equals(e.getValue())) {
				System.out.println("[smp] checksum mismatch for " + key + ", not installed");
				continue;
			}
			try {
				WebSaves.mkdirs(dir);
				WebSaves.writeFile(path, data);
				state.put(key, e.getValue());
				System.out.println("[smp] installed " + key);
			} catch (Throwable t) {
				System.out.println("[smp] could not store " + key + ": " + t);
			}
		}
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

	@JSBody(params = "path", script = "try { var x = new XMLHttpRequest(); x.open('GET', path, false);"
		+ " x.overrideMimeType('text/plain; charset=x-user-defined'); x.send();"
		+ " if (x.status !== 200) { return null; }"
		+ " var s = x.responseText, a = new Int8Array(s.length);"
		+ " for (var i = 0; i < s.length; i++) { a[i] = s.charCodeAt(i) & 255; }"
		+ " return a; } catch (e) { return null; }")
	private static native Int8Array getBytes(String path);

	@JSBody(params = {"k", "v"}, script = "try { window.localStorage.setItem(k, v); } catch (e) {}")
	private static native void lsSet(String k, String v);
}
