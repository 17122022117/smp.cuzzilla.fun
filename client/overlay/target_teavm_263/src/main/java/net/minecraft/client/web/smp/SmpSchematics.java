// SMP: schematics, a Litematica-style building guide (owner 2026-12-10, mod-style pack). Part of the smp overlay.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.storage.TagValueInput;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Options › SMP Settings › Schematics… ({@link SmpSchematicScreen}): your .litematic files (kept by the gateway,
 * schematics.py), added with the browser's file picker and shown in 3D ({@link SmpSchemView}).
 * "Place here" anchors one at the block you look at; nudge, rotate, mirror, all layers or one at a time. The
 * blocks still to build show as small ghost blocks (client-only block displays: never sent to the server); a wrong block
 * in a spot gets a red glass shell (depth-tested, never through walls); a right one makes its ghost disappear. The screen lists the materials: needed, carried, missing.
 * The owner allowed exactly this (guide + layers + materials), so nothing here places, breaks or pastes anything.
 * <p>
 * Tests (and the screen) drive it with commands: window.__smpSchemCmd = "load <id>" | "select <id>" | "place" | "nudge dx dy dz" |
 * "rotate" | "mirror" | "layer <n|all>" | "hide" | "show" | "remove" | "list"; the state is window.__smpSchematic (JSON).
 */
public final class SmpSchematics {
	private static final int RADIUS = 24;          // ghosts within this many blocks of the player
	private static final int MAX_GHOSTS = 2048;
	private static final int MAX_SIDE = 256, MAX_POS = 1 << 20;   // same limits as the gateway (schematics.py)
	private static final long MAX_CELLS = 128L * 128 * 128;
	private static final int BUDGET = 12_000;      // cells looked at per frame (counts + ghosts): no frame-time spikes
	private static final int SPAWN_CAP = 64;       // ghosts added per frame (a first sync used to add 2048 at once)
	private static final float GHOST_SCALE = 0.6F;
	private static final float WRONG_SCALE = 1.02F;   // just outside the wrong block, so its faces show (and only those)
	private static final java.util.Set<String> LOOSE = java.util.Set.of("waterlogged", "powered", "distance", "persistent",
		"triggered", "power", "moisture", "age", "stage", "note", "instrument", "occupied", "has_book", "lit", "level");   // level: flowing water/lava, cauldrons, composters (COVL-14)

	/** One schematic of ours, as listed by /schematics/mine.json. {@code own}: we added the file ourselves (else it is {@code by} somebody). */
	public record Entry(String id, String name, int sx, int sy, int sz, int blocks, boolean shared, boolean own, String by) {}

	/** A loaded schematic: one box (all regions merged), block states by index. */
	static final class Schem {
		final String name;
		final int sx, sy, sz;
		final List<BlockState> palette = new ArrayList<>();
		/** Blocks in the file that this version doesn't have (their names, the first few of them) and how many kinds: left out. */
		final java.util.Set<String> unknown = new java.util.LinkedHashSet<>();
		final short[] cells;    // palette index per (y * sz + z) * sx + x, 0 = nothing (at most 4 regions of 4096 states: fits)

		Schem(final String name, final int sx, final int sy, final int sz) {
			this.name = name;
			this.sx = sx;
			this.sy = sy;
			this.sz = sz;
			this.cells = new short[sx * sy * sz];
			this.palette.add(null);
		}
	}

	/** GameRenderer's list of picture renderers takes this one along (apply_smp.py). */
	public static net.minecraft.client.gui.render.pip.PictureInPictureRenderer<?> previewRenderer() { return new SmpSchemView.Pip(); }

	static List<Entry> list = List.of();
	/** Bumps on every list answer: the screen redraws even when the count didn't change (review COVL-10). */
	static int listGen;
	static String status = "";
	static Schem schem;
	static BlockPos origin;
	static int rot;                  // quarter turns clockwise
	static boolean mirror;
	static int layer = -1;           // -1 = all, else a y index from the schematic's bottom
	static boolean hidden;
	static boolean layerMaterials;
	/** Materials: only what is still to place (review COVL-15). */
	static boolean missingOnly;
	/** The closest block still missing (last full count pass), null = none. */
	static BlockPos nearest;
	private static long countNear = Long.MIN_VALUE;
	private static double countNearD = Double.MAX_VALUE;
	/** The footprint outline shown while the ghosts are hidden: 12 thin edges (review COVL-15). */
	private static final List<Display.BlockDisplay> outline = new ArrayList<>();
	private static String outlineKey;
	private static final float EDGE = 0.06F;
	private static String pendingList;
	/** The loaded schematic's upload id (for remembering its placement). */
	static String loadedId;
	/** The guide on its way (a command, or the remembered placement). */
	private static Load guideLoad;
	/** What the screen shows: the picked entry, its file on the way, and the schematic itself once it's here. */
	static String selected;
	private static Load viewLoad;
	static Schem viewed;
	static String viewError = "";
	/** An entry to pick when the next list arrives (a new upload). */
	private static String pickNext;
	static boolean statusBad;
	private static boolean sharingNow;
	private static JSObject upJob, delJob, saveJob, shareJob, shareFile;
	private static String delId;
	/** A remembered placement waiting for its file to download (review COVL-15). */
	private static JsonObject restoring;
	/** The world key the remembered placement was last looked up for. */
	private static String restoredFor;
	private static ClientLevel ghostLevel;
	private static final Map<Long, Display.BlockDisplay> ghosts = new HashMap<>();
	private static final Map<Long, Long> ghostKind = new HashMap<>();   // pos -> state id << 1 | wrong
	private static int nextId = -1_500_000;
	private static int ticks, missing, wrong;
	/** the dimension the schematic was placed in: no ghosts anywhere else (the Nether, the End, the limbo) */
	static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> originDim;
	// the two passes, a slice per frame: material counts over the whole box, ghosts over the box near the player
	private static int countAt, countMissing, countWrong;
	private static final Map<Item, int[]> counting = new LinkedHashMap<>();
	private static int[] ghostBox;                 // local x0,x1,y0,y1,z0,z1 for this ghost pass, null = none running
	private static int ghostAt;
	private static final Map<Long, long[]> wantNext = new HashMap<>();
	private static Map<Long, long[]> want = new HashMap<>();
	static final Map<Item, int[]> materials = new LinkedHashMap<>();    // item -> {needed, carried, still to place}

	private SmpSchematics() {
	}

	// ------------------------------------------------------------------ network
	static void say(final String text, final boolean bad) {
		status = text;
		statusBad = bad;
	}

	static void refreshList() {
		if (pendingList != null) {
			return;
		}
		pendingList = "list";
		startFetch(pendingList, "/schematics/mine.json", true);
	}

	/** The list hasn't answered yet (the screen says so instead of "none yet"). */
	static boolean listing() { return pendingList != null; }

	static Entry entry(final String id) {
		for (Entry e : list) {
			if (e.id().equals(id)) {
				return e;
			}
		}
		return null;
	}

	/** Load as the building guide. */
	static void load(final Entry e) {
		restoring = null;
		guideLoad = new Load(e.id(), e.name());
		say("loading " + e.name() + "…", false);
	}

	/** Pick a list entry: its blocks come for the preview; the placed guide stays as it is. Null = none. */
	static void select(final String id) {
		if (java.util.Objects.equals(id, selected) && (viewed != null || viewLoad != null)) {
			return;
		}
		selected = id;
		dropLoad();
		viewed = null;
		viewError = "";
		Entry e = id == null ? null : entry(id);
		if (e == null) {
			selected = null;
		} else if (id.equals(loadedId) && schem != null) {
			viewed = schem;                                // the guide itself: the same object, nothing twice in memory
		} else {
			viewLoad = new Load(e.id(), e.name());
		}
	}

	/** The list comes again, and this one is picked once it is there (it was just added on the Browse screen). */
	static void showNext(final String id) {
		pickNext = id;
		pendingList = null;
		refreshList();
	}

	/** How many of one block a build has -> the items it takes (a door is one, a double slab two, flowing water none). */
	static void need(final BlockState s, final int times, final Map<Item, int[]> into) {
		Map<Item, int[]> one = new HashMap<>();
		count(s, one, true);
		one.forEach((item, n) -> into.computeIfAbsent(item, k -> new int[3])[0] += n[0] * times);
	}

	/** The screen closed: the shown schematic's memory goes (the guide's own stays); the pick is remembered. */
	static void unview() {
		dropLoad();
		viewed = null;
	}

	private static void dropLoad() {
		if (viewLoad != null) {
			forget(viewLoad.key);
			viewLoad = null;
		}
	}

	/** How far the picked file is, for the preview: 0..1. */
	static float viewPart() { return viewLoad == null ? 1 : viewLoad.part(); }

	/** "Place here" on the picked one: it becomes the guide, its corner at the block you look at. */
	static void placeSelected() {
		if (viewed == null || selected == null) {
			return;
		}
		if (viewed != schem) {
			adopt(viewed, selected);
		}
		command("place-look");
	}

	private static void adopt(final Schem s, final String id) {
		clearGhosts();
		schem = s;
		loadedId = id;
		origin = null;
		rot = 0;
		mirror = false;
		layer = -1;
		hidden = false;
	}

	private static void poll() {
		if (pendingList != null && fetchState(pendingList) != 0) {
			String text = fetchState(pendingList) == 1 ? takeText(pendingList) : null;
			pendingList = null;
			if (text == null) {
				listGen++;
				say("couldn't load your schematics · try again in a moment", true);
			} else {
				try {                                    // a list we can't read says so (review COVL-11), never just a log line
					List<Entry> out = new ArrayList<>();
					for (JsonElement el : JsonParser.parseString(text).getAsJsonArray()) {
						JsonObject o = el.getAsJsonObject();
						JsonArray s = o.getAsJsonArray("size");
						out.add(new Entry(o.get("id").getAsString(), o.get("name").getAsString(), s.get(0).getAsInt(), s.get(1).getAsInt(),
							s.get(2).getAsInt(), o.get("blocks").getAsInt(), o.has("shared") && o.get("shared").getAsBoolean(),
							!o.has("own") || o.get("own").getAsBoolean(), o.has("by") ? o.get("by").getAsString() : ""));
					}
					list = out;
					listGen++;
					if (pickNext != null && entry(pickNext) != null) {
						select(pickNext);
					} else if (selected != null && entry(selected) == null) {
						select(null);
					}
					pickNext = null;
				} catch (RuntimeException ex) {
					listGen++;
					say("couldn't read the list of your schematics", true);
				}
			}
		}
		long until = System.nanoTime() + SLICE_NS;
		if (viewLoad != null && viewLoad.step(until)) {
			Load l = viewLoad;
			viewLoad = null;
			viewed = l.out;
			viewError = l.error;
		}
		if (guideLoad != null && guideLoad.step(until)) {
			Load l = guideLoad;
			JsonObject back = restoring;
			guideLoad = null;
			restoring = null;
			if (l.out == null) {
				say(back != null ? "couldn't bring back " + l.name + ": " + l.error : l.error, true);
				return;
			}
			adopt(l.out, l.id);
			say(schem.name + " loaded: look at (or stand on) where its corner goes and press Place here", false);
			if (back != null) {                          // back where it was before the reload / server hop
				try {
					JsonArray o = back.getAsJsonArray("o");
					origin = new BlockPos(o.get(0).getAsInt(), o.get(1).getAsInt(), o.get(2).getAsInt());
					originDim = Minecraft.getInstance().level != null ? Minecraft.getInstance().level.dimension() : null;
					rot = Math.floorMod(back.get("r").getAsInt(), 4);
					mirror = back.get("m").getAsBoolean();
					layer = Math.max(-1, Math.min(schem.sy - 1, back.get("l").getAsInt()));
					say(schem.name + " is back where you left it", false);
				} catch (RuntimeException ex) {
					origin = null;
				}
				restart();
			}
		}
		pollJobs();
	}

	// ------------------------------------------------------------------ upload, delete, save as file
	/** "Add file...": the browser's picker; the upload runs on if the screen closes. */
	static void addFile() {
		if (!uploading()) {
			upJob = pickFile(SmpGallery.ios() || SmpHeavy.lowMemory());
		}
	}

	/** A file is on its way (not: the picker is open). */
	static boolean uploading() { return upJob != null && "send".equals(jobPhase(upJob)); }

	static boolean busy() { return uploading() || delJob != null || saveJob != null || sharingNow; }

	/** For the friends to see and copy, or not any more (gateway browse_schem.py). */
	static void share(final Entry e, final boolean yes) {
		if (sharingNow) {
			return;
		}
		sharingNow = true;
		say(yes ? "sharing " + e.name() + "…" : "taking " + e.name() + " back…", false);
		SmpBrowseScreen.ask("POST", "/browse/schem/share/" + e.id(), "{\"share\":" + yes + "}", (code, answer) -> {
			sharingNow = false;
			if (code == 200) {
				say(yes ? e.name() + " is shared: your friends find it under Browse" : e.name() + " is private again", false);
			} else {
				say((yes ? "not shared: " : "STILL SHARED, try again: ") + reason(code, answer), true);
			}
			pendingList = null;
			refreshList();
		});
	}

	static void delete(final Entry e) {
		if (delJob == null) {
			delId = e.id();
			delJob = startDelete(e.id());
			say("deleting " + e.name() + "…", false);
		}
	}

	/** The picked one as a .litematic for Litematica in normal Minecraft (a download; the share sheet on iPhone / iPad). */
	static void save(final Entry e) {
		if (saveJob == null) {
			shareFile = null;
			shareJob = null;
			saveJob = startSave(e.id(), e.name(), SmpGallery.ios());
			say("getting " + e.name() + "…", false);
		}
	}

	private static void pollJobs() {
		if (upJob != null) {
			String phase = jobPhase(upJob), name = jobName(upJob);
			if (phase.equals("send")) {
				int pct = jobPct(upJob);
				say(pct < 100 ? "uploading " + name + "… " + pct + "%" : "checking " + name + "…", false);
			} else if (phase.equals("refused")) {        // never sent: the reason is ours
				say(SmpGallery.text(upJob), true);
				upJob = null;
			} else if (phase.equals("done")) {
				int code = SmpGallery.status(upJob);
				JsonObject answer = json(SmpGallery.text(upJob));
				upJob = null;
				if (code == 200 && answer != null && answer.has("id")) {      // (an old gateway answers with a page: not a success)
					pickNext = answer.get("id").getAsString();
					say("added " + name, false);
					pendingList = null;
					refreshList();
				} else {
					say("can't add " + name + ": " + reason(code, answer), true);
				}
			}
		}
		if (delJob != null && SmpGallery.finished(delJob)) {
			int code = SmpGallery.status(delJob);
			JsonObject answer = json(SmpGallery.text(delJob));
			delJob = null;
			if (code == 200 || code == 404) {              // (404: another tab was faster)
				say("deleted", false);
				if (delId.equals(loadedId)) {
					run("remove");
					restart();
					remember(Minecraft.getInstance());
					say("deleted, and its guide is gone too", false);
				}
				if (delId.equals(selected)) {
					select(null);
				}
				pendingList = null;
				refreshList();
			} else {
				say("couldn't delete it: " + reason(code, answer), true);
			}
		}
		if (saveJob != null && SmpGallery.finished(saveJob)) {
			int code = SmpGallery.status(saveJob);
			if (code != 200) {
				say("couldn't save it: " + reason(code, json(SmpGallery.text(saveJob))), true);
			} else if (SmpGallery.ios()) {                 // a download would leave the page there and drop the connection
				shareFile = saveJob;
				shareJob = SmpGallery.share(shareFile);
			} else {
				say("saved " + SmpGallery.text(saveJob) + " · put it in Litematica's schematics folder", false);
			}
			saveJob = null;
		}
		if (shareFile != null) {
			String r = SmpGallery.lateShare(shareFile);
			if (r.isEmpty() && shareJob != null && SmpGallery.finished(shareJob)) {
				r = SmpGallery.result(shareJob);
				shareJob = null;
			}
			switch (r) {
				case "", "busy" -> {
				}
				case "denied" -> say("tap once more to open the share sheet", false);
				case "saved" -> say("done", false);
				case "cancel" -> say("", false);
				default -> say("this browser can't save files here · do it on a computer", true);
			}
			if (!r.isEmpty() && !r.equals("denied") && !r.equals("busy")) {
				shareFile = null;
			}
		}
	}

	private static JsonObject json(final String text) {
		try {
			return JsonParser.parseString(text).getAsJsonObject();
		} catch (RuntimeException ex) {
			return null;
		}
	}

	private static String reason(final int code, final JsonObject answer) {
		if (answer != null && answer.has("error")) {
			return answer.get("error").getAsString();
		}
		return code == 0 ? "no answer from smp.cuzzilla.fun (offline?)" : code == 413 ? "the file is too big (at most 4 MB)"
			: "smp.cuzzilla.fun can't do that right now (" + code + ")";
	}

	// ------------------------------------------------------------------ loading (Litematica), a slice per frame
	private static final long SLICE_NS = 4_000_000;

	/** One file: fetched, then read into a {@link Schem} a few ms per frame (128³ in one go was a visible freeze). */
	static final class Load {
		final String id, name;
		private final String key;
		private static int serial;
		Schem out;
		String error = "";
		private Schem building;
		private CompoundTag regions;
		private List<String> names;
		private final int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		private final Map<BlockState, Integer> index = new HashMap<>();
		private int region = -1, at, vol, bits, sx, sz, ox, oy, oz;
		private int[] map;
		private long[] words;
		private long cellsDone, cellsAll = 1;

		Load(final String id, final String name) {
			this(id, name, "/schematics/file/" + id + ".nbt");
		}

		/** From another address of ours (the Browse screen's files). */
		Load(final String id, final String name, final String url) {
			this.id = id;
			this.name = name;
			this.key = "file-" + id + "-" + ++serial;
			startFetch(this.key, url, false);
		}

		/** Not wanted any more. */
		void drop() { forget(this.key); }

		float part() { return this.building == null ? 0 : (float) this.cellsDone / this.cellsAll; }

		/** Works until the deadline; true when finished: out, or error. */
		boolean step(final long until) {
			try {
				if (this.building == null) {
					int state = fetchState(this.key);
					if (state == 0) {
						return false;
					}
					Int8Array b = state == 1 ? takeBytes(this.key) : null;
					if (b == null) {
						this.error = "couldn't download it";
						return true;
					}
					this.open(b.copyToJavaArray());
					return false;
				}
				while (true) {
					if (this.at >= this.vol) {
						if (!this.next()) {
							this.out = this.building;
							return true;
						}
					}
					this.cells(Math.min(this.vol, this.at + 8192));
					if (System.nanoTime() > until) {
						return false;
					}
				}
			} catch (Exception ex) {
				this.error = "couldn't read it: " + ex.getMessage();
				return true;
			}
		}

		private void open(final byte[] data) throws Exception {
			NbtAccounter limit = NbtAccounter.create(64L * 1024 * 1024);
			boolean packed = data.length > 2 && data[0] == 0x1f && (data[1] & 0xFF) == 0x8b;
			CompoundTag root = packed ? NbtIo.readCompressed(new ByteArrayInputStream(data), limit)
				: NbtIo.read(new DataInputStream(new ByteArrayInputStream(data)), limit);
			this.regions = root.getCompoundOrEmpty("Regions");
			for (String k : this.regions.keySet()) {
				CompoundTag r = this.regions.getCompoundOrEmpty(k);
				int[] p = xyz(r.getCompoundOrEmpty("Position")), s = xyz(r.getCompoundOrEmpty("Size"));
				for (int a = 0; a < 3; a++) {
					// long math: positions near ±2^31 must not wrap (the gateway caps them too; this is the client's own guard)
					if (Math.abs((long) p[a]) > MAX_POS || Math.abs((long) s[a]) > MAX_SIDE) {
						throw new IllegalArgumentException("too big");
					}
					int a0 = s[a] > 0 ? p[a] : p[a] + s[a] + 1, a1 = s[a] > 0 ? p[a] + s[a] - 1 : p[a];
					this.lo[a] = Math.min(this.lo[a], a0);
					this.hi[a] = Math.max(this.hi[a], a1);
				}
			}
			if (this.lo[0] == Integer.MAX_VALUE) {
				throw new IllegalArgumentException("no regions");
			}
			long boxCells = 1;                      // the merged box is what gets allocated: check it before
			for (int a = 0; a < 3; a++) {
				long side = (long) this.hi[a] - this.lo[a] + 1;
				if (side > MAX_SIDE) {
					throw new IllegalArgumentException("too big");
				}
				boxCells *= side;
			}
			if (boxCells > MAX_CELLS) {
				throw new IllegalArgumentException("too big");
			}
			this.names = new ArrayList<>(this.regions.keySet());
			this.cellsAll = 0;
			for (String k : this.names) {
				int[] s = xyz(this.regions.getCompoundOrEmpty(k).getCompoundOrEmpty("Size"));
				this.cellsAll += Math.abs((long) s[0] * s[1] * s[2]);
			}
			this.cellsAll = Math.max(1, this.cellsAll);
			this.building = new Schem(this.name, this.hi[0] - this.lo[0] + 1, this.hi[1] - this.lo[1] + 1, this.hi[2] - this.lo[2] + 1);
		}

		/** The next region's palette and words; false after the last one. */
		private boolean next() {
			if (++this.region >= this.names.size()) {
				return false;
			}
			CompoundTag r = this.regions.getCompoundOrEmpty(this.names.get(this.region));
			int[] p = xyz(r.getCompoundOrEmpty("Position")), s = xyz(r.getCompoundOrEmpty("Size"));
			this.sx = Math.abs(s[0]);
			this.sz = Math.abs(s[2]);
			this.ox = (s[0] > 0 ? p[0] : p[0] + s[0] + 1) - this.lo[0];
			this.oy = (s[1] > 0 ? p[1] : p[1] + s[1] + 1) - this.lo[1];
			this.oz = (s[2] > 0 ? p[2] : p[2] + s[2] + 1) - this.lo[2];
			ListTag pal = r.getListOrEmpty("BlockStatePalette");
			this.map = new int[pal.size()];
			for (int i = 0; i < pal.size(); i++) {
				BlockState st = state(pal.getCompoundOrEmpty(i));
				if (st == null) {
					this.building.unknown.add(pal.getCompoundOrEmpty(i).getStringOr("Name", "?").replace("minecraft:", "").replace('_', ' '));
				}
				if (st == null || st.isAir()) {
					continue;
				}
				Integer have = this.index.get(st);
				if (have == null) {
					have = this.building.palette.size();
					if (have > Short.MAX_VALUE) {
						throw new IllegalArgumentException("too many different blocks");
					}
					this.building.palette.add(st);
					this.index.put(st, have);
				}
				this.map[i] = have;
			}
			this.words = r.getLongArray("BlockStates").orElse(new long[0]);
			this.bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
			this.vol = this.sx * Math.abs(s[1]) * this.sz;
			this.at = 0;
			return true;
		}

		private void cells(final int end) {
			long mask = (1L << this.bits) - 1;
			Schem to = this.building;
			this.cellsDone += end - this.at;
			for (int i = this.at; i < end; i++) {
				long start = (long) i * this.bits;
				int w = (int) (start >>> 6), off = (int) (start & 63);
				if (w >= this.words.length) {
					break;
				}
				long v = this.words[w] >>> off;
				if (off + this.bits > 64 && w + 1 < this.words.length) {
					v |= this.words[w + 1] << (64 - off);
				}
				int pi = (int) (v & mask);
				if (pi >= this.map.length || this.map[pi] == 0) {
					continue;
				}
				int x = i % this.sx, z = (i / this.sx) % this.sz, y = i / (this.sx * this.sz);
				to.cells[((y + this.oy) * to.sz + (z + this.oz)) * to.sx + (x + this.ox)] = (short) this.map[pi];
			}
			this.at = end;
		}
	}

	private static int[] xyz(final CompoundTag c) {
		return new int[] {c.getIntOr("x", 0), c.getIntOr("y", 0), c.getIntOr("z", 0)};
	}

	private static BlockState state(final CompoundTag e) {
		Identifier id = Identifier.tryParse(e.getStringOr("Name", ""));
		Block b = id == null ? null : BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
		if (b == null) {
			return null;
		}
		BlockState s = b.defaultBlockState();
		CompoundTag props = e.getCompoundOrEmpty("Properties");
		for (String k : props.keySet()) {
			Property<?> p = b.getStateDefinition().getProperty(k);
			if (p != null) {
				s = with(s, p, props.getStringOr(k, ""));
			}
		}
		return s;
	}

	private static <T extends Comparable<T>> BlockState with(final BlockState s, final Property<T> p, final String v) {
		return p.getValue(v).map(x -> s.setValue(p, x)).orElse(s);
	}

	// ------------------------------------------------------------------ placement transform
	/** Footprint after rotation: x/z swap on quarter turns. */
	static int fx() { return rot % 2 == 0 ? schem.sx : schem.sz; }
	static int fz() { return rot % 2 == 0 ? schem.sz : schem.sx; }

	/** World position of schematic cell (x, y, z) under mirror (x) then rotation (clockwise quarter turns). */
	static BlockPos world(int x, final int y, int z) {
		if (mirror) {
			x = schem.sx - 1 - x;
		}
		int w = schem.sx, d = schem.sz;
		for (int i = 0; i < rot; i++) {
			int nx = d - 1 - z, nz = x;
			x = nx;
			z = nz;
			int t = w;
			w = d;
			d = t;
		}
		return origin.offset(x, y, z);
	}

	static BlockState worldState(final BlockState s) {
		BlockState out = mirror ? s.mirror(Mirror.FRONT_BACK) : s;
		return switch (rot) {
			case 1 -> out.rotate(Rotation.CLOCKWISE_90);
			case 2 -> out.rotate(Rotation.CLOCKWISE_180);
			case 3 -> out.rotate(Rotation.COUNTERCLOCKWISE_90);
			default -> out;
		};
	}

	/** Same block, ignoring properties that change by themselves (power, waterlogging, leaf distance, crop age…). Grass and
	 *  dirt count as each other: grass dies under a finished floor and grows back over open dirt, whatever was placed. */
	static boolean same(final BlockState want, final BlockState have) {
		if (turf(want) && turf(have)) {
			return true;
		}
		if (want.getBlock() != have.getBlock()) {
			return false;
		}
		for (Property<?> p : want.getProperties()) {
			if (!LOOSE.contains(p.getName()) && have.hasProperty(p) && !want.getValue(p).equals(have.getValue(p))) {
				return false;
			}
		}
		return true;
	}

	private static boolean turf(final BlockState s) {
		return s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT);
	}

	/** The placed build reaches further than the ghosts are shown: without a word it looks cut off. */
	static boolean cutOff() {
		Minecraft mc = Minecraft.getInstance();
		if (origin == null || hidden || mc.player == null || !here(mc)) {
			return false;
		}
		BlockPos me = mc.player.blockPosition();
		return me.getX() - origin.getX() > RADIUS || origin.getX() + placedW() - 1 - me.getX() > RADIUS
			|| me.getZ() - origin.getZ() > RADIUS || origin.getZ() + placedD() - 1 - me.getZ() > RADIUS
			|| me.getY() - origin.getY() > RADIUS || origin.getY() + schem.sy - 1 - me.getY() > RADIUS;
	}

	static String reach() {
		return "shows what's within " + RADIUS + " blocks";
	}

	// ------------------------------------------------------------------ commands (screen + tests)
	static void command(final String cmd) {
		try {
			run(cmd);
		} catch (RuntimeException ex) {              // a bad argument (tests, a stale screen): a message, not a crash (COVL-11)
			say("couldn't do that: " + cmd.trim().split("\\s+")[0], true);
		}
		restart();
		remember(Minecraft.getInstance());
	}

	private static void run(final String cmd) {
		String[] a = cmd.trim().split("\\s+");
		Minecraft mc = Minecraft.getInstance();
		switch (a[0]) {
			case "list" -> refreshList();
			case "load" -> list.stream().filter(e -> e.id().equals(a[1])).findFirst().ifPresent(SmpSchematics::load);
			case "select" -> select(a[1]);
			case "place", "place-look" -> {
				if (schem != null && mc.player != null) {
					origin = mc.player.blockPosition();
					// the button: the corner goes where you'd place a block on what you look at (review COVL-15)
					if (a[0].equals("place-look") && mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
						&& hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
						origin = hit.getBlockPos().relative(hit.getDirection());
					}
					originDim = mc.level.dimension();
					hidden = false;
					say(schem.name + " placed at " + origin.getX() + " " + origin.getY() + " " + origin.getZ(), false);
					ticks = 0;
				}
			}
			case "nudge" -> {
				if (origin != null) {
					origin = origin.offset(Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
				}
			}
			case "rotate" -> { rot = (rot + 1) % 4; clearGhosts(); }      // every ghost's facing changes with it
			case "mirror" -> { mirror = !mirror; clearGhosts(); }
			case "layer" -> layer = a[1].equals("all") || schem == null ? -1 : Math.max(0, Math.min(schem.sy - 1, Integer.parseInt(a[1])));
			case "hide" -> hidden = true;
			case "show" -> hidden = false;
			case "remove" -> {
				origin = null;
				schem = null;
				loadedId = null;
				say("", false);
			}
			case "layer-materials" -> layerMaterials = !layerMaterials;
			case "materials-missing" -> missingOnly = !missingOnly;
			case "screen" -> mc.gui.setScreen(new SmpSchematicScreen(null));
			default -> {
			}
		}
	}

	// ------------------------------------------------------------------ remembered placement (review COVL-15)
	// Per world (server + dimension + hashed seed, as the waypoints): which schematic sat where, turned how. A reload or a
	// server hop used to lose it, and finding the exact corner again was the hardest part.
	private static void remember(final Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			return;
		}
		try {
			String k = SmpWaypoints.key(mc);
			String s = SmpHud.lsGet("smp.schem");
			JsonObject all = s == null ? new JsonObject() : JsonParser.parseString(s).getAsJsonObject();
			if (schem == null || origin == null || loadedId == null || (originDim != null && mc.level.dimension() != originDim)) {
				if (schem == null && all.has(k)) {
					all.remove(k);
				} else {
					return;
				}
			} else {
				JsonObject o = new JsonObject();
				o.addProperty("id", loadedId);
				o.addProperty("n", schem.name);
				JsonArray p = new JsonArray();
				p.add(origin.getX());
				p.add(origin.getY());
				p.add(origin.getZ());
				o.add("o", p);
				o.addProperty("r", rot);
				o.addProperty("m", mirror);
				o.addProperty("l", layer);
				all.add(k, o);
			}
			SmpHud.lsSet("smp.schem", all.toString());
		} catch (Throwable ignored) {
		}
	}

	/** Entering a world: bring back what was placed there (once per world, only when nothing is loaded). */
	private static void recall(final Minecraft mc) {
		String k;
		try {
			k = SmpWaypoints.key(mc);
		} catch (Throwable t) {
			return;
		}
		if (k.equals(restoredFor)) {
			return;
		}
		restoredFor = k;
		if (schem != null || guideLoad != null) {
			return;
		}
		try {
			String s = SmpHud.lsGet("smp.schem");
			JsonObject all = s == null ? null : JsonParser.parseString(s).getAsJsonObject();
			if (all == null || !all.has(k)) {
				return;
			}
			JsonObject o = all.getAsJsonObject(k);
			restoring = o;
			guideLoad = new Load(o.get("id").getAsString(), o.get("n").getAsString());
			say("bringing back " + guideLoad.name + "…", false);
		} catch (Throwable ignored) {
			restoring = null;
		}
	}

	/** Something changed (placed, moved, turned, layer): both passes start over. */
	static void restart() {
		countAt = 0;
		countMissing = countWrong = 0;
		countNear = Long.MIN_VALUE;
		countNearD = Double.MAX_VALUE;
		counting.clear();
		ghostBox = null;
		ticks = 0;
	}

	// ------------------------------------------------------------------ every frame
	public static void frame() {
		String cmd = takeCommand();
		if (cmd != null) {
			command(cmd);
		}
		poll();
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != ghostLevel) {           // left the world / changed server: old ghosts are gone with it
			ghosts.clear();
			ghostKind.clear();
			outline.clear();
			outlineKey = null;
			ghostLevel = mc.level;
		}
		if (mc.level == null || mc.player == null) {
			return;
		}
		if (mc.player.connection != null) {
			recall(mc);
		}
		int budget = BUDGET;
		budget -= countSlice(mc, budget);
		ghostSlice(mc, budget);
		sync(mc.level, want);
		outline(mc);
		if (--ticks <= 0) {
			ticks = 10;
			publish();
		}
	}

	/** Width (x) and depth (z) of the placed box after the turns. */
	private static int placedW() { return rot % 2 == 0 ? schem.sx : schem.sz; }
	private static int placedD() { return rot % 2 == 0 ? schem.sz : schem.sx; }

	/** Inverse of world(): an x/z offset from the origin -> the schematic's own x/z ({x, z}). */
	static int[] local(int x, int z) {
		int w = placedW(), d = placedD();
		for (int i = 0; i < rot; i++) {          // undo one clockwise quarter turn: (x, z) <- (z, w - 1 - x)
			int ox = z, oz = w - 1 - x;
			x = ox;
			z = oz;
			int t = w;
			w = d;
			d = t;
		}
		if (mirror) {
			x = schem.sx - 1 - x;
		}
		return new int[] {x, z};
	}

	private static boolean here(final Minecraft mc) {
		return schem != null && origin != null && (originDim == null || mc.level.dimension() == originDim);
	}

	/** Material counts + missing/wrong over the whole box, a slice at a time; swapped in when a pass completes. */
	private static int countSlice(final Minecraft mc, final int budget) {
		if (!here(mc)) {
			missing = wrong = 0;
			nearest = null;
			materials.clear();
			return 0;
		}
		BlockPos me = mc.player.blockPosition();
		int total = schem.cells.length, used = 0;
		while (used < budget && countAt < total) {
			int i = countAt++;
			used++;
			int c = schem.cells[i];
			if (c == 0) {
				continue;
			}
			int x = i % schem.sx, z = (i / schem.sx) % schem.sz, y = i / (schem.sx * schem.sz);
			boolean inLayer = layer < 0 || y == layer;
			boolean counted = inLayer || !layerMaterials;
			if (!counted) {
				continue;
			}
			BlockState target = worldState(schem.palette.get(c));
			BlockPos at = world(x, y, z);
			BlockState have = mc.level.getBlockState(at);
			boolean done = same(target, have);
			count(target, counting, done);
			if (!inLayer || done) {
				continue;
			}
			if (have.isAir() || have.canBeReplaced()) {
				countMissing++;
				double d = at.distSqr(me);
				if (d < countNearD) {
					countNearD = d;
					countNear = at.asLong();
				}
			} else {
				countWrong++;
			}
		}
		if (countAt >= total) {                 // a full pass: publish it, start the next
			missing = countMissing;
			wrong = countWrong;
			nearest = countNear == Long.MIN_VALUE ? null : BlockPos.of(countNear);
			materials.clear();
			materials.putAll(counting);
			carried(mc);
			countAt = 0;
			countMissing = countWrong = 0;
			countNear = Long.MIN_VALUE;
			countNearD = Double.MAX_VALUE;
			counting.clear();
		}
		return used;
	}

	private static void carried(final Minecraft mc) {
		carried(mc, materials);
	}

	/** Fills in how many of each the player carries. */
	static void carried(final Minecraft mc, final Map<Item, int[]> into) {
		Inventory inv = mc.player.getInventory();
		for (Map.Entry<Item, int[]> e : into.entrySet()) {
			int have = 0;
			for (int i = 0; i < inv.getContainerSize(); i++) {
				ItemStack st = inv.getItem(i);
				if (st.getItem() == e.getKey()) {
					have += st.getCount();
				}
			}
			e.getValue()[1] = have;
		}
	}

	/** Ghosts: only the part of the box within RADIUS of the player, only while shown, a slice at a time. */
	private static void ghostSlice(final Minecraft mc, int budget) {
		if (hidden || !here(mc)) {
			want = new HashMap<>();
			ghostBox = null;
			return;
		}
		BlockPos me = mc.player.blockPosition();
		if (ghostBox == null) {
			int x0 = Math.max(0, me.getX() - RADIUS - origin.getX()), x1 = Math.min(placedW() - 1, me.getX() + RADIUS - origin.getX());
			int z0 = Math.max(0, me.getZ() - RADIUS - origin.getZ()), z1 = Math.min(placedD() - 1, me.getZ() + RADIUS - origin.getZ());
			int y0 = Math.max(0, me.getY() - RADIUS - origin.getY()), y1 = Math.min(schem.sy - 1, me.getY() + RADIUS - origin.getY());
			if (layer >= 0) {
				y0 = Math.max(y0, layer);
				y1 = Math.min(y1, layer);
			}
			if (x0 > x1 || y0 > y1 || z0 > z1) {    // too far from the box: nothing to show
				want = new HashMap<>();
				return;
			}
			ghostBox = new int[] {x0, x1, y0, y1, z0, z1};
			ghostAt = 0;
			wantNext.clear();
		}
		int bw = ghostBox[1] - ghostBox[0] + 1, bh = ghostBox[3] - ghostBox[2] + 1, bd = ghostBox[5] - ghostBox[4] + 1;
		int total = bw * bh * bd;
		while (budget-- > 0 && ghostAt < total) {
			int i = ghostAt++;
			int wx = ghostBox[0] + i % bw, wz = ghostBox[4] + (i / bw) % bd, y = ghostBox[2] + i / (bw * bd);
			int[] l = local(wx, wz);
			int c = schem.cells[(y * schem.sz + l[1]) * schem.sx + l[0]];
			if (c == 0) {
				continue;
			}
			BlockPos p = origin.offset(wx, y, wz);
			BlockState target = worldState(schem.palette.get(c));
			BlockState have = mc.level.getBlockState(p);
			if (!same(target, have)) {
				wantNext.put(p.asLong(), new long[] {c, have.isAir() || have.canBeReplaced() ? 0 : 1});
			}
		}
		if (ghostAt >= total) {
			Map<Long, long[]> done = new HashMap<>(wantNext);
			if (done.size() > MAX_GHOSTS) {          // nearest first
				List<Long> keys = new ArrayList<>(done.keySet());
				keys.sort((a, b) -> Double.compare(BlockPos.of(a).distSqr(me), BlockPos.of(b).distSqr(me)));
				for (int k = MAX_GHOSTS; k < keys.size(); k++) {
					done.remove(keys.get(k));
				}
			}
			want = done;
			ghostBox = null;                     // the next pass follows the player
		}
	}

	private static void count(final BlockState s, final Map<Item, int[]> into, final boolean done) {
		if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
			return;
		}
		if (s.hasProperty(BlockStateProperties.BED_PART) && s.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) {
			return;
		}
		boolean fluid = s.is(Blocks.WATER) || s.is(Blocks.LAVA);
		if (fluid && s.hasProperty(BlockStateProperties.LEVEL) && s.getValue(BlockStateProperties.LEVEL) != 0) {
			return;                             // flowing: comes from a source, no bucket of its own (review COVL-14)
		}
		Item item = s.is(Blocks.WATER) ? Items.WATER_BUCKET : s.is(Blocks.LAVA) ? Items.LAVA_BUCKET : s.getBlock().asItem();
		if (item == Items.AIR) {
			return;
		}
		int n = s.hasProperty(BlockStateProperties.SLAB_TYPE) && s.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE ? 2
			: s.hasProperty(BlockStateProperties.CANDLES) ? s.getValue(BlockStateProperties.CANDLES)
			: s.hasProperty(BlockStateProperties.PICKLES) ? s.getValue(BlockStateProperties.PICKLES) : 1;
		int[] v = into.computeIfAbsent(item, k -> new int[3]);
		v[0] += n;
		if (!done) {
			v[2] += n;
		}
	}

	private static void sync(final ClientLevel level, final Map<Long, long[]> want) {
		for (Long k : new ArrayList<>(ghosts.keySet())) {
			long[] w = want.get(k);
			Display.BlockDisplay d = ghosts.get(k);
			if (w == null || d.isRemoved() || ghostKind.get(k) != (w[0] << 1 | w[1])) {
				if (!d.isRemoved()) {
					level.removeEntity(d.getId(), Entity.RemovalReason.DISCARDED);
				}
				ghosts.remove(k);
				ghostKind.remove(k);
			}
		}
		int added = 0;
		for (Map.Entry<Long, long[]> e : want.entrySet()) {
			if (ghosts.containsKey(e.getKey())) {
				continue;
			}
			if (added++ >= SPAWN_CAP) {
				break;                               // the rest next frame
			}
			BlockPos p = BlockPos.of(e.getKey());
			BlockState s = worldState(schem.palette.get((int) e.getValue()[0]));
			Display.BlockDisplay d = ghost(level, s, e.getValue()[1] == 1);
			d.setId(nextId--);
			d.setPos(p.getX(), p.getY(), p.getZ());
			level.addEntity(d);
			ghosts.put(e.getKey(), d);
			ghostKind.put(e.getKey(), e.getValue()[0] << 1 | e.getValue()[1]);
		}
	}

	/** A client-only mini block (built from NBT: Display's setters are private; loading is the public way). */
	private static Display.BlockDisplay ghost(final ClientLevel level, final BlockState s, final boolean wrong) {
		// a wrong block: a red glass shell just around it, drawn like any block (walls hide it). It used to be the target
		// block with a glow outline, which shows through everything: a small x-ray of the client's world (owner 2026-12-13).
		BlockState shown = wrong ? Blocks.STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.RED).defaultBlockState() : s;
		float scale = wrong ? WRONG_SCALE : GHOST_SCALE;
		return display(level, shown, scale, scale, scale, (1 - scale) / 2, 1F);
	}

	/** A client-only block display: scaled (x, y, z), shifted by off on each axis; viewRange as vanilla's view_range. */
	private static Display.BlockDisplay display(final ClientLevel level, final BlockState shown, final float sx, final float sy,
			final float sz, final float off, final float viewRange) {
		CompoundTag t = new CompoundTag();
		t.put("block_state", NbtUtils.writeBlockState(shown));
		t.putFloat("view_range", viewRange);
		CompoundTag tr = new CompoundTag();
		tr.put("translation", floats(off, off, off));
		tr.put("scale", floats(sx, sy, sz));
		tr.put("left_rotation", floats(0, 0, 0, 1));
		tr.put("right_rotation", floats(0, 0, 0, 1));
		t.put("transformation", tr);
		CompoundTag light = new CompoundTag();
		light.putInt("sky", 15);
		light.putInt("block", 15);
		t.put("brightness", light);
		Display.BlockDisplay d = new Display.BlockDisplay(net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY, level);
		d.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), t));
		return d;
	}

	private static ListTag floats(final float... v) {
		ListTag l = new ListTag();
		for (float f : v) {
			l.add(FloatTag.valueOf(f));
		}
		return l;
	}

	// ------------------------------------------------------------------ footprint outline (ghosts hidden)
	private static void outline(final Minecraft mc) {
		boolean show = hidden && here(mc);
		String key = show ? origin.asLong() + "," + placedW() + "," + schem.sy + "," + placedD() : null;
		boolean alive = outline.stream().noneMatch(Entity::isRemoved);
		if (java.util.Objects.equals(key, outlineKey) && alive) {
			return;
		}
		for (Display.BlockDisplay d : outline) {
			if (!d.isRemoved()) {
				mc.level.removeEntity(d.getId(), Entity.RemovalReason.DISCARDED);
			}
		}
		outline.clear();
		outlineKey = key;
		if (!show) {
			return;
		}
		double x0 = origin.getX(), y0 = origin.getY(), z0 = origin.getZ();
		float w = placedW(), h = schem.sy, d = placedD(), t = EDGE;
		BlockState s = Blocks.CONCRETE.pick(net.minecraft.world.item.DyeColor.LIGHT_BLUE).defaultBlockState();
		for (int a = 0; a < 2; a++) {
			for (int b = 0; b < 2; b++) {
				edge(mc.level, s, x0, y0 + a * h, z0 + b * d, w + t, t, t);      // along x
				edge(mc.level, s, x0 + a * w, y0, z0 + b * d, t, h + t, t);      // along y
				edge(mc.level, s, x0 + a * w, y0 + b * h, z0, t, t, d + t);      // along z
			}
		}
	}

	private static void edge(final ClientLevel level, final BlockState s, final double x, final double y, final double z,
			final float sx, final float sy, final float sz) {
		Display.BlockDisplay e = display(level, s, sx, sy, sz, 0, 4F);
		e.setId(nextId--);
		e.setPos(x - EDGE / 2, y - EDGE / 2, z - EDGE / 2);
		level.addEntity(e);
		outline.add(e);
	}

	static int outlineCount() { return outline.size(); }

	// ------------------------------------------------------------------ the way to the nearest missing block (HUD)
	private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};

	/** "↗ 7 m (2 up)" while a placed schematic still misses blocks within 64 m; null = nothing to show. */
	static String arrow(final Minecraft mc) {
		if (mc.player == null || mc.level == null || nearest == null || !here(mc) || missing == 0) {
			return null;
		}
		double dx = nearest.getX() + 0.5 - mc.player.getX(), dz = nearest.getZ() + 0.5 - mc.player.getZ();
		int dy = nearest.getY() - mc.player.getBlockY();
		double dist = Math.sqrt(dx * dx + dz * dz + dy * dy);
		if (dist > 64 || dist < 1.5) {
			return null;                        // far: not this build; right next to it: the ghosts say it all
		}
		double rel = net.minecraft.util.Mth.wrapDegrees(Math.toDegrees(Math.atan2(-dx, dz)) - mc.player.getYRot());
		String a = ARROWS[Math.floorMod((int) Math.round(rel / 45), 8)];
		return a + " " + Math.round(dist) + " m to the next block" + (dy >= 2 ? " (" + dy + " up)" : dy <= -2 ? " (" + -dy + " down)" : "");
	}

	static boolean drawArrow(final net.minecraft.client.gui.GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		String a = arrow(mc);
		if (a == null) {
			return false;
		}
		g.centeredText(mc.font, net.minecraft.network.chat.Component.literal(a), g.guiWidth() / 2, g.guiHeight() / 2 + 14, -6250336);
		return true;
	}

	/** "3 st + 12" for counts of a stack or more (stack size from the item: 64, 16, 1). */
	static String stacks(final Item item, final int n) {
		int st = item.getDefaultMaxStackSize();
		if (st <= 1 || n < st) {
			return String.valueOf(n);
		}
		return n / st + " st" + (n % st == 0 ? "" : " + " + n % st);
	}

	private static void clearGhosts() {
		ClientLevel level = Minecraft.getInstance().level;
		for (Display.BlockDisplay d : ghosts.values()) {
			if (level != null && !d.isRemoved()) {
				level.removeEntity(d.getId(), Entity.RemovalReason.DISCARDED);
			}
		}
		ghosts.clear();
		ghostKind.clear();
	}

	static int missing() { return missing; }
	static int wrong() { return wrong; }
	static int ghostCount() { return ghosts.size(); }

	private static void publish() {
		StringBuilder m = new StringBuilder("[");
		for (Map.Entry<Item, int[]> e : materials.entrySet()) {
			if (m.length() > 1) {
				m.append(',');
			}
			m.append("[\"").append(BuiltInRegistries.ITEM.getKey(e.getKey()).getPath()).append("\",").append(e.getValue()[0])
				.append(',').append(e.getValue()[1]).append(',').append(e.getValue()[2]).append(']');
		}
		m.append(']');
		// names and the status can hold any character: escaped as JSON, not just quotes (review COVL-14)
		String names = String.join("\",\"", list.stream().map(e -> SmpVoice.json(e.id() + "|" + e.name())).toList());
		String out = "{\"loaded\":" + (schem == null ? "null" : "\"" + SmpVoice.json(schem.name) + "\"")
			+ ",\"placed\":" + (origin != null) + ",\"origin\":" + (origin == null ? "null" : "[" + origin.getX() + "," + origin.getY() + "," + origin.getZ() + "]")
			+ ",\"rot\":" + rot + ",\"mirror\":" + mirror + ",\"layer\":" + layer + ",\"hidden\":" + hidden
			+ ",\"ghosts\":" + ghosts.size() + ",\"missing\":" + missing + ",\"wrong\":" + wrong
			+ ",\"cutOff\":" + cutOff() + ",\"outline\":" + outline.size() + ",\"missingOnly\":" + missingOnly
			+ ",\"arrow\":" + (arrow(Minecraft.getInstance()) == null ? "null" : "\"" + SmpVoice.json(arrow(Minecraft.getInstance())) + "\"")
			+ ",\"nearest\":" + (nearest == null ? "null" : "[" + nearest.getX() + "," + nearest.getY() + "," + nearest.getZ() + "]")
			+ ",\"materials\":" + m + ",\"list\":" + (list.isEmpty() ? "[]" : "[\"" + names + "\"]")
			+ ",\"selected\":" + (selected == null ? "null" : "\"" + SmpVoice.json(selected) + "\"")
			+ ",\"viewed\":" + (viewed == null ? "null" : "\"" + SmpVoice.json(viewed.name) + "\"")
			+ ",\"bad\":" + statusBad + ",\"status\":\"" + SmpVoice.json(status) + "\"}";
		if (!out.equals(lastPublished)) {                  // the JS call only when something changed
			lastPublished = out;
			publishState(out);
		}
	}

	private static String lastPublished;

	// ------------------------------------------------------------------ JS glue
	@JSBody(params = {"key", "url", "text"}, script = "var m = window.__smpSchemDl || (window.__smpSchemDl = {});"
		+ " m[key] = { s: 0 };"
		+ " var put = function (v) { if (m[key]) { m[key] = v; } };"      // (dropped meanwhile: nothing stays behind)
		+ " fetch(url, { credentials: 'same-origin', cache: 'no-store' }).then(function (r) {"
		+ "   if (!r.ok) { throw new Error('HTTP ' + r.status); } if (text) { return r.text(); }"
		// unpacked by the browser, off the game's thread, where it can (Java does it otherwise)
		+ "   return r.arrayBuffer().then(function (b) { var h = new Uint8Array(b, 0, Math.min(2, b.byteLength));"
		+ "     if (typeof DecompressionStream === 'undefined' || h[0] !== 31 || h[1] !== 139) { return b; }"
		+ "     return new Response(new Blob([b]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer(); }); })"
		+ " .then(function (v) { put(text ? { s: 1, t: v } : { s: 1, b: new Int8Array(v) }); })"
		+ " .catch(function () { put({ s: -1 }); });")
	private static native void startFetch(String key, String url, boolean text);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; if (m) { delete m[key]; }")
	private static native void forget(String key);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; return m && m[key] ? m[key].s : -1;")
	private static native int fetchState(String key);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; var e = m && m[key]; if (m) { delete m[key]; } return e ? e.t : null;")
	private static native String takeText(String key);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; var e = m && m[key]; if (m) { delete m[key]; } return e ? e.b : null;")
	private static native Int8Array takeBytes(String key);

	/**
	 * The browser's picker for one .litematic (marked so smp-guard.js leaves it alone), then its upload, as a job to poll:
	 * p = pick, send (pct), refused (never sent: text says why), done (status, text). Touch devices get a wider filter:
	 * their pickers grey out a file whose extension they don't know.
	 */
	@JSBody(params = "touch", script = ""
		+ "var job = { p: 'pick', pct: 0, status: 0, text: '', name: '' };"
		+ "var no = function (t) { job.text = t; job.p = 'refused'; };"
		+ "var i = document.createElement('input'); i.type = 'file';"
		+ "i.accept = touch ? '.litematic,application/octet-stream' : '.litematic';"
		+ "i.setAttribute('data-smp-schem', '1'); i.style.display = 'none';"
		+ "i.onchange = function () {"
		+ "  var f = i.files && i.files[0]; i.remove(); if (!f) { return; }"
		+ "  job.name = String(f.name).replace(/\\.litematic$/i, '').slice(0, 40);"
		+ "  if (!/\\.litematic$/i.test(f.name)) { no(\"that isn't a .litematic file (Litematica saves them)\"); return; }"
		+ "  if (f.size > 4194304) { no(\"can't add \" + job.name + ': the file is too big (at most 4 MB)'); return; }"
		+ "  f.arrayBuffer().then(function (b) {"
		+ "    var h = new Uint8Array(b, 0, Math.min(2, b.byteLength));"
		+ "    if (h[0] !== 31 || h[1] !== 139) { no(\"can't add \" + job.name + \": that isn't a real .litematic file\"); return; }"
		+ "    var x = new XMLHttpRequest(); x.open('POST', '/schematics/upload'); x.timeout = 180000;"
		+ "    x.setRequestHeader('Content-Type', 'application/octet-stream');"
		+ "    x.setRequestHeader('X-Schem-Name', encodeURIComponent(f.name));"
		+ "    x.upload.onprogress = function (e) { if (e.lengthComputable) { job.pct = Math.floor(e.loaded * 100 / e.total); } };"
		+ "    x.upload.onload = function () { job.pct = 100; };"
		+ "    x.onloadend = function () { job.status = x.status; job.text = x.status ? String(x.responseText || '') : ''; job.p = 'done'; };"
		+ "    job.p = 'send'; x.send(b);"
		+ "  }, function () { no(\"couldn't read that file\"); });"
		+ "};"
		+ "document.body.appendChild(i); i.click(); return job;")
	private static native JSObject pickFile(boolean touch);

	@JSBody(params = "job", script = "return job.p;")
	private static native String jobPhase(JSObject job);

	@JSBody(params = "job", script = "return job.name;")
	private static native String jobName(JSObject job);

	@JSBody(params = "job", script = "return job.pct | 0;")
	private static native int jobPct(JSObject job);

	@JSBody(params = "id", script = "var job = { done: false, status: 0, text: '' };"
		+ "fetch('/schematics/' + id, { method: 'DELETE', credentials: 'same-origin' }).then(function (r) {"
		+ "  return r.text().then(function (t) { job.status = r.status; job.text = t; job.done = true; }); })"
		+ ".catch(function () { job.done = true; }); return job;")
	private static native JSObject startDelete(String id);

	/** Text = the file name when it worked. With share set the file is only prepared (job.file), for SmpGallery.share. */
	@JSBody(params = {"id", "name", "share"}, script = ""
		+ "var job = { done: false, status: 0, text: '', file: null, failed: false, sharing: false, armed: false, late: '' };"
		+ "var file = (name.replace(/[\\\\\\/:*?\"<>|\\x00-\\x1f]/g, '_').trim() || 'schematic') + '.litematic';"
		+ "fetch('/schematics/file/' + id + '.litematic', { credentials: 'same-origin', cache: 'no-store' }).then(function (r) {"
		+ "  if (!r.ok) { return r.text().then(function (t) { job.status = r.status; job.text = t; job.done = true; }); }"
		+ "  return r.blob().then(function (b) {"
		+ "    if (share) { job.file = new File([b], file, { type: 'application/octet-stream' }); }"
		+ "    else { var url = URL.createObjectURL(b), a = document.createElement('a');"
		+ "      a.href = url; a.download = file; a.style.display = 'none'; document.body.appendChild(a); a.click();"
		+ "      setTimeout(function () { a.remove(); URL.revokeObjectURL(url); }, 10000); }"
		+ "    job.text = file; job.status = 200; job.done = true; }); })"
		+ ".catch(function () { job.done = true; }); return job;")
	private static native JSObject startSave(String id, String name, boolean share);

	@JSBody(script = "var c = window.__smpSchemCmd; window.__smpSchemCmd = null; return typeof c === 'string' ? c : null;")
	private static native String takeCommand();

	@JSBody(params = "s", script = "window.__smpSchematic = s;")
	private static native void publishState(String s);
}
