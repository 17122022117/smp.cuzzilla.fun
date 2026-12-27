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
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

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
	private static long lastSave, lastChange;
	/** Saves so far, regions written and the milliseconds spent on them on the game's thread (tests, the write cost). */
	private static int saves, savedRegions;
	private static double saveMs;
	/** The stored records for this key are still streaming in: saving now would overwrite a whole stored region with
	 *  the few chunks read so far (review CMAP-3), so nothing is saved until the cursor is done. */
	private static boolean loading;
	private static boolean hooked;
	private static Object keyLevel;
	private static long keySeed;
	/** When the sweep last read a chunk: it re-reads the whole view forever, so a chunk read in the last 10 s is
	 *  skipped (the 5×5 chunks around you are always read: that's where blocks change). Review CMAP-10. */
	private static final Map<Long, Long> swept = new HashMap<>();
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
		// the key only changes with the level (a new world or dimension is a new level object) or the seed
		String k = key;
		if (mc.level != keyLevel || ClientPacketListener.webSeed != keySeed) {
			keyLevel = mc.level;
			keySeed = ClientPacketListener.webSeed;
			String server = mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "local";
			k = server + "|" + mc.level.dimension().identifier() + "|" + Long.toHexString(keySeed * 0x9E3779B97F4A7C15L >>> 32);
		}
		if (!k.equals(key)) {
			save();
			key = k;
			regions.clear();
			dirty.clear();
			lastKey = Long.MIN_VALUE;
			version++;
			scanned = 0;
			swept.clear();
			loading = true;
			lastSave = System.currentTimeMillis();
			idbLoad(k + "|");
		}
		if (!hooked) {
			hooked = true;
			onHide(SmpWorldMap::save);                                 // a closed tab or F5 keeps the last seconds (CMAP-4)
		}
		drainLoads();
		ceiling = mc.level.dimensionType().hasCeiling();
		long now = System.currentTimeMillis();
		// soon after the last change (you stopped digging, building or walking), every 15 s while it keeps changing
		if (!dirty.isEmpty() && (now - lastSave > 15_000 || now - lastChange > 1_500 && now - lastSave > 5_000)) {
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
				int cx = pcx + i % side - rd, cz = pcz + i / side - rd;
				long ck = rkey(cx, cz);
				Long at = swept.get(ck);
				if (at != null && now - at < 10_000) {
					continue;
				}
				if (scanChunk(mc, cx, cz)) {
					if (swept.size() > 8192) {                           // far travels: forget old stamps
						swept.clear();
					}
					swept.put(ck, now);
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
			lastChange = System.currentTimeMillis();
			version++;
		}
		return true;
	}

	// ------------------------------------------------------------------ storage (IndexedDB, this browser)
	static void save() {
		for (String f = takeFailed(); f != null; f = takeFailed()) {   // a put that failed (quota): try it again later
			if (f.startsWith(key + "|")) {
				String[] xz = f.substring(key.length() + 1).split("\\|");
				try {
					dirty.add(rkey(Integer.parseInt(xz[0]), Integer.parseInt(xz[1])));
				} catch (RuntimeException ignored) {
				}
			}
		}
		if (dirty.isEmpty() || key.isEmpty() || loading) {
			return;
		}
		double t0 = SmpCars.now();
		saves++;
		for (long k : dirty) {
			byte[] r = regions.get(k);
			if (r != null) {
				savedRegions++;
				idbPut(key + "|" + (int) (k >> 32) + "|" + (int) k, Base64.getEncoder().encodeToString(r));
			}
		}
		dirty.clear();
		lastSave = System.currentTimeMillis();
		saveMs += SmpCars.now() - t0;
	}

	private static void drainLoads() {
		for (int n = 0; n < 16; n++) {
			String rec = takeLoaded();
			if (rec == null) {
				return;
			}
			if (rec.equals(key + "|\u0000done")) {
				loading = false;
				continue;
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

	// ------------------------------------------------------------------ forgetting + the storage readout (review CMAP-20)
	/** Forgets the map of this world: around you (the 3×3 regions you stand in, ~384 blocks) or all of it. What is
	 *  loaded around you is read again at once: this clears old or unwanted terrain, it doesn't hide where you are. */
	static int forget(final Minecraft mc, final boolean all) {
		if (key.isEmpty() || mc.player == null) {
			return 0;
		}
		int n = 0;
		if (all) {
			n = regions.size();
			regions.clear();
			dirty.clear();
			idbDeleteRange(key + "|");
		} else {
			int prx = Math.floorDiv(mc.player.getBlockX(), R), prz = Math.floorDiv(mc.player.getBlockZ(), R);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					long k = rkey(prx + dx, prz + dz);
					if (regions.remove(k) != null) {
						n++;
					}
					dirty.remove(k);
					idbDelete(key + "|" + (prx + dx) + "|" + (prz + dz));
				}
			}
		}
		swept.clear();
		lastKey = Long.MIN_VALUE;
		lastRegion = null;
		version++;
		measure();
		return n;
	}

	/** Starts measuring how much the world map takes in this browser (all worlds); read with {@link #storedBytes()}. */
	static void measure() {
		idbMeasure();
	}

	/** Bytes the world map takes in this browser (-1 = not measured yet). */
	static double storedBytes() {
		return measured();
	}

	static String state() {
		return "{\"regions\":" + regions.size() + ",\"scanned\":" + scanned + ",\"dirty\":" + dirty.size() + ",\"ceiling\":" + ceiling
			+ ",\"saves\":" + saves + ",\"savedRegions\":" + savedRegions + ",\"saveMs\":" + saveMs
			+ ",\"loading\":" + loading + ",\"bytes\":" + (long) measured() + "}";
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
		+ "    rq.onsuccess = function () { var db = rq.result; window.__smpMapDb = db;"
		// a newer page wants to upgrade the schema: let it (this tab reopens on its next use)
		+ "      db.onversionchange = function () { db.close(); window.__smpMapDb = null; };"
		+ "      try { if (navigator.storage && navigator.storage.persist) navigator.storage.persist(); } catch (e) {}"
		+ "      then(db); };"
		+ "    rq.onerror = rq.onblocked = function () { then(null); };"
		+ "  } catch (e) { then(null); }"
		+ "};";

	@JSBody(params = {"k", "v"}, script = DB
		+ "var fail = function () { (window.__smpMapFail = window.__smpMapFail || []).push(k); };"
		+ "smpDb(function (db) { if (!db) return; try { var tx = db.transaction('r', 'readwrite');"
		+ "  tx.onerror = tx.onabort = fail; tx.objectStore('r').put(v, k);"
		// a page on its way out isn't asked again whether it's done: without this the last save of an F5 can be undone
		+ "  if (tx.commit) tx.commit(); } catch (e) { fail(); } });")
	private static native void idbPut(String k, String v);

	@JSBody(params = "prefix", script = DB
		+ "window.__smpMapIn = [];"
		+ "var done = function () { window.__smpMapIn.push(prefix + '\\u0000done'); };"   // the end marker (also on errors)
		+ "smpDb(function (db) {"
		+ "  if (!db) { done(); return; }"
		+ "  try {"
		+ "    var c = db.transaction('r').objectStore('r').openCursor(IDBKeyRange.bound(prefix, prefix + '\\uffff'));"
		+ "    c.onsuccess = function () { var r = c.result; if (r) { window.__smpMapIn.push(r.key + '\\t' + r.value); r.continue(); } else done(); };"
		+ "    c.onerror = done;"
		+ "  } catch (e) { done(); }"
		+ "});")
	private static native void idbLoad(String prefix);

	@JSBody(params = "k", script = DB
		+ "smpDb(function (db) { if (!db) return; try { db.transaction('r', 'readwrite').objectStore('r').delete(k); } catch (e) {} });")
	private static native void idbDelete(String k);

	@JSBody(params = "prefix", script = DB
		+ "smpDb(function (db) { if (!db) return; try { db.transaction('r', 'readwrite').objectStore('r')"
		+ "  .delete(IDBKeyRange.bound(prefix, prefix + '\\uffff')); } catch (e) {} });")
	private static native void idbDeleteRange(String prefix);

	// the sum of every stored region's size (keys + base64 values, as UTF-16: what the browser roughly keeps)
	@JSBody(script = DB
		+ "smpDb(function (db) { if (!db) { window.__smpMapBytes = 0; return; } try { var n = 0;"
		+ "  var c = db.transaction('r').objectStore('r').openCursor();"
		+ "  c.onsuccess = function () { var r = c.result; if (r) { n += (r.key.length + r.value.length) * 2; r.continue(); }"
		+ "    else window.__smpMapBytes = n; };"
		+ "  c.onerror = function () { window.__smpMapBytes = n; }; } catch (e) { window.__smpMapBytes = 0; } });")
	private static native void idbMeasure();

	@JSBody(script = "return typeof window.__smpMapBytes === 'number' ? window.__smpMapBytes : -1;")
	private static native double measured();

	@JSBody(script = "var q = window.__smpMapIn; return q && q.length ? q.shift() : null;")
	private static native String takeLoaded();

	@JSBody(script = "var q = window.__smpMapFail; return q && q.length ? q.shift() : null;")
	private static native String takeFailed();

	@JSFunctor
	interface Flush extends JSObject {
		void run();
	}

	@JSBody(params = "f", script = "var go = function () { try { f(); } catch (e) {} };"
		+ "window.addEventListener('pagehide', go);"
		+ "document.addEventListener('visibilitychange', function () { if (document.visibilityState === 'hidden') go(); });")
	private static native void onHide(Flush f);
}
