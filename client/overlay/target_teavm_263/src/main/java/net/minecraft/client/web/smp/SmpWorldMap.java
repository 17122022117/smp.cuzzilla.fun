// SMP: the world map's memory (owner 2026-12-10: "a fullscreen map key that shows their waypoints and stuff like
// xaeros"). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.teavm.jso.JSBody;

/**
 * Everything you've seen from above, remembered: while you play, the chunks your client has loaded are read column by
 * column with the minimap's own reader (SmpMinimap.packed: the top block only, never under the surface, never an
 * entity) into 128×128-block regions of vanilla map bytes (colour × 4 + shade; 0 = never seen). The fullscreen map
 * (J, SmpMapScreen) draws from here. Kept in this browser (IndexedDB "smp-worldmap"), per server address + dimension +
 * world (the hashed seed vanilla sends every client: the test plot and the season world share an address), so it
 * survives reloads. Only places you have been: it's your own exploration, like a filled-in vanilla map.
 */
public final class SmpWorldMap {
	static final int R = 128;                                       // region side, blocks (8×8 chunks)
	private static final int PER_FRAME = 2;                         // chunks read per scanning frame (every other frame)
	private static final Map<Long, byte[]> regions = new HashMap<>();
	private static final HashSet<Long> dirty = new HashSet<>();
	private static String key = "";
	private static boolean ceiling;
	private static int tick, cursor, near, scanned;
	private static long lastSave;
	private static long lastKey = Long.MIN_VALUE;
	private static byte[] lastRegion;
	/** Bumps whenever something on the map changed (the screen repaints then). */
	static int version;

	private SmpWorldMap() {
	}

	private static long rkey(final int rx, final int rz) {
		return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
	}

	static boolean ceiling() {
		return ceiling;
	}

	/** The map byte for a column (0 = never seen). */
	static int get(final int x, final int z) {
		long k = rkey(x >> 7, z >> 7);
		byte[] r;
		if (k == lastKey) {
			r = lastRegion;
		} else {
			r = regions.get(k);
			lastKey = k;
			lastRegion = r;
		}
		return r == null ? 0 : r[((z & 127) << 7) | (x & 127)] & 0xFF;
	}

	private static byte[] region(final int rx, final int rz, final boolean create) {
		long k = rkey(rx, rz);
		byte[] r = regions.get(k);
		if (r == null && create) {
			r = new byte[R * R];
			regions.put(k, r);
			lastKey = Long.MIN_VALUE;
		}
		return r;
	}

	/** Every frame with a level (SmpHud.frame): follow server/dimension/world changes, read a few loaded chunks. */
	static void frame(final Minecraft mc) {
		String server = mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "local";
		long seed = ClientPacketListener.webSeed;
		String k = server + "|" + mc.level.dimension().identifier() + "|" + Long.toHexString(seed * 0x9E3779B97F4A7C15L >>> 32);
		if (!k.equals(key)) {
			save();
			key = k;
			regions.clear();
			dirty.clear();
			lastKey = Long.MIN_VALUE;
			version++;
			scanned = 0;
			idbLoad(k + "|");
		}
		drainLoads();
		ceiling = mc.level.dimensionType().hasCeiling();
		long now = System.currentTimeMillis();
		if (!dirty.isEmpty() && now - lastSave > 15000) {
			save();
		}
		if (ceiling || ++tick % 2 != 0) {
			return;
		}
		int pcx = mc.player.getBlockX() >> 4, pcz = mc.player.getBlockZ() >> 4;
		int rd = Math.max(2, Math.min(16, mc.options.getEffectiveRenderDistance()));
		for (int n = 0; n < PER_FRAME; n++) {
			// every other read is close to you (5×5 chunks, what you're changing right now), the rest sweeps the view
			if ((near++ & 1) == 0) {
				int i = (near >> 1) % 25;
				scanChunk(mc, pcx + i % 5 - 2, pcz + i / 5 - 2);
				continue;
			}
			int side = rd * 2 + 1;
			for (int tries = 0; tries < 64; tries++) {                // skip unloaded chunks cheaply
				int i = cursor++ % (side * side);
				if (scanChunk(mc, pcx + i % side - rd, pcz + i / side - rd)) {
					break;
				}
			}
		}
	}

	private static boolean scanChunk(final Minecraft mc, final int cx, final int cz) {
		if (!mc.level.getChunkSource().hasChunk(cx, cz)) {
			return false;
		}
		byte[] r = region(cx >> 3, cz >> 3, true);
		boolean changed = false;
		int x0 = cx << 4, z0 = cz << 4;
		for (int dz = 0; dz < 16; dz++) {
			int z = z0 + dz, row = (z & 127) << 7;
			for (int dx = 0; dx < 16; dx++) {
				int x = x0 + dx;
				byte b = (byte) SmpMinimap.packed(mc, x, z);
				if (b != 0 && r[row | (x & 127)] != b) {             // nothing to show (void) never erases what was seen
					r[row | (x & 127)] = b;
					changed = true;
				}
			}
		}
		scanned++;
		if (changed) {
			dirty.add(rkey(cx >> 3, cz >> 3));
			version++;
		}
		return true;
	}

	// ------------------------------------------------------------------ storage (IndexedDB, this browser)
	static void save() {
		if (dirty.isEmpty() || key.isEmpty()) {
			return;
		}
		for (long k : dirty) {
			byte[] r = regions.get(k);
			if (r != null) {
				idbPut(key + "|" + (int) (k >> 32) + "|" + (int) k, Base64.getEncoder().encodeToString(r));
			}
		}
		dirty.clear();
		lastSave = System.currentTimeMillis();
	}

	private static void drainLoads() {
		for (int n = 0; n < 4; n++) {
			String rec = takeLoaded();
			if (rec == null) {
				return;
			}
			try {
				String[] a = rec.split("\t", 2);
				if (!a[0].startsWith(key + "|")) {
					continue;                                          // a late answer for the world we just left
				}
				String[] xz = a[0].substring(key.length() + 1).split("\\|");
				byte[] stored = Base64.getDecoder().decode(a[1]);
				if (stored.length != R * R) {
					continue;
				}
				byte[] r = region(Integer.parseInt(xz[0]), Integer.parseInt(xz[1]), true);
				for (int i = 0; i < r.length; i++) {
					if (r[i] == 0) {                                    // what this session already read is newer
						r[i] = stored[i];
					}
				}
				version++;
			} catch (Throwable ignored) {
			}
		}
	}

	static String state() {
		return "{\"regions\":" + regions.size() + ",\"scanned\":" + scanned + ",\"dirty\":" + dirty.size() + ",\"ceiling\":" + ceiling + "}";
	}

	/** Tests: the regions held, as "rx,rz". */
	static List<String> regionList() {
		List<String> l = new ArrayList<>();
		for (long k : regions.keySet()) {
			l.add((int) (k >> 32) + "," + (int) k);
		}
		return l;
	}

	private static final String DB = ""
		+ "var smpDb = function (then) {"
		+ "  try {"
		+ "    if (window.__smpMapDb) { then(window.__smpMapDb); return; }"
		+ "    var rq = indexedDB.open('smp-worldmap', 1);"
		+ "    rq.onupgradeneeded = function () { rq.result.createObjectStore('r'); };"
		+ "    rq.onsuccess = function () { window.__smpMapDb = rq.result; then(rq.result); };"
		+ "  } catch (e) {}"
		+ "};";

	@JSBody(params = {"k", "v"}, script = DB
		+ "smpDb(function (db) { try { db.transaction('r', 'readwrite').objectStore('r').put(v, k); } catch (e) {} });")
	private static native void idbPut(String k, String v);

	@JSBody(params = "prefix", script = DB
		+ "window.__smpMapIn = [];"
		+ "smpDb(function (db) {"
		+ "  try {"
		+ "    var c = db.transaction('r').objectStore('r').openCursor(IDBKeyRange.bound(prefix, prefix + '\\uffff'));"
		+ "    c.onsuccess = function () { var r = c.result; if (r) { window.__smpMapIn.push(r.key + '\\t' + r.value); r.continue(); } };"
		+ "  } catch (e) {}"
		+ "});")
	private static native void idbLoad(String prefix);

	@JSBody(script = "var q = window.__smpMapIn; return q && q.length ? q.shift() : null;")
	private static native String takeLoaded();
}
