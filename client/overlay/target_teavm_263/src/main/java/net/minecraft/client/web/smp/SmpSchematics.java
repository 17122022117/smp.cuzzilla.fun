// SMP: schematics, a Litematica-style building guide (owner 2026-12-10, mod-style pack). Part of the smp overlay.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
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
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Upload a .litematic on the site (/schematics, gateway schematics.py), then Options › Skins & Voice › Schematics…:
 * pick one, "Place here" anchors it at the block you stand in; nudge, rotate, mirror, all layers or one at a time. The
 * blocks still to build show as small ghost blocks (client-only block displays: never sent to the server); a wrong block
 * in a spot gets a red glass shell (depth-tested, never through walls); a right one makes its ghost disappear. The screen lists the materials: needed, carried, missing.
 * The owner allowed exactly this (guide + layers + materials), so nothing here places, breaks or pastes anything.
 * <p>
 * Tests (and the screen) drive it with commands: window.__smpSchemCmd = "load <id>" | "place" | "nudge dx dy dz" |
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

	/** One uploaded schematic, as listed by /schematics/mine.json. */
	public record Entry(String id, String name, int sx, int sy, int sz, int blocks) {}

	/** A loaded schematic: one box (all regions merged), block states by index. */
	static final class Schem {
		final String name;
		final int sx, sy, sz;
		final List<BlockState> palette = new ArrayList<>();
		final int[] cells;      // palette index per (y * sz + z) * sx + x, 0 = nothing

		Schem(final String name, final int sx, final int sy, final int sz) {
			this.name = name;
			this.sx = sx;
			this.sy = sy;
			this.sz = sz;
			this.cells = new int[sx * sy * sz];
			this.palette.add(null);
		}
	}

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
	private static String pendingList, pendingFile, pendingName, pendingId;
	/** The loaded schematic's upload id (for remembering its placement). */
	private static String loadedId;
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
	static void refreshList() {
		pendingList = "list";
		status = "loading your schematics…";
		startFetch(pendingList, "/schematics/mine.json", true);
	}

	static void load(final Entry e) {
		restoring = null;
		pendingFile = "file-" + e.id();
		pendingName = e.name();
		pendingId = e.id();
		status = "loading " + e.name() + "…";
		startFetch(pendingFile, "/schematics/file/" + e.id() + ".nbt", false);
	}

	private static void poll() {
		if (pendingList != null && fetchState(pendingList) != 0) {
			String text = fetchState(pendingList) == 1 ? takeText(pendingList) : null;
			pendingList = null;
			if (text == null) {
				status = "couldn't load the list (log in on the site?)";
			} else {
				try {                                    // a list we can't read says so (review COVL-11), never just a log line
					List<Entry> out = new ArrayList<>();
					for (JsonElement el : JsonParser.parseString(text).getAsJsonArray()) {
						JsonObject o = el.getAsJsonObject();
						JsonArray s = o.getAsJsonArray("size");
						out.add(new Entry(o.get("id").getAsString(), o.get("name").getAsString(), s.get(0).getAsInt(), s.get(1).getAsInt(),
							s.get(2).getAsInt(), o.get("blocks").getAsInt()));
					}
					list = out;
					listGen++;
					status = out.isEmpty() ? "no schematics yet: upload one on the site (/schematics)" : "";
				} catch (RuntimeException ex) {
					status = "couldn't read the list, try Refresh";
				}
			}
		}
		if (pendingFile != null && fetchState(pendingFile) != 0) {
			Int8Array b = fetchState(pendingFile) == 1 ? takeBytes(pendingFile) : null;
			pendingFile = null;
			if (b == null) {
				restoring = null;
				status = "couldn't download it";
			} else {
				try {
					clearGhosts();
					schem = parse(pendingName, b.copyToJavaArray());
					loadedId = pendingId;
					origin = null;
					rot = 0;
					mirror = false;
					layer = -1;
					status = schem.name + " loaded: look at (or stand on) where its corner goes and press Place here";
					if (restoring != null) {                 // back where it was before the reload / server hop
						JsonArray o = restoring.getAsJsonArray("o");
						origin = new BlockPos(o.get(0).getAsInt(), o.get(1).getAsInt(), o.get(2).getAsInt());
						originDim = Minecraft.getInstance().level != null ? Minecraft.getInstance().level.dimension() : null;
						rot = Math.floorMod(restoring.get("r").getAsInt(), 4);
						mirror = restoring.get("m").getAsBoolean();
						layer = Math.max(-1, Math.min(schem.sy - 1, restoring.get("l").getAsInt()));
						status = schem.name + " is back where you left it";
						restoring = null;
						restart();
					}
				} catch (Exception ex) {
					schem = null;
					restoring = null;
					status = "couldn't read it: " + ex.getMessage();
				}
			}
		}
	}

	// ------------------------------------------------------------------ parsing (Litematica)
	static Schem parse(final String name, final byte[] data) throws Exception {
		CompoundTag root = NbtIo.readCompressed(new ByteArrayInputStream(data), NbtAccounter.create(64L * 1024 * 1024));
		CompoundTag regions = root.getCompoundOrEmpty("Regions");
		int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		for (String k : regions.keySet()) {
			CompoundTag r = regions.getCompoundOrEmpty(k);
			int[] p = xyz(r.getCompoundOrEmpty("Position")), s = xyz(r.getCompoundOrEmpty("Size"));
			for (int a = 0; a < 3; a++) {
				// long math: positions near ±2^31 must not wrap (the gateway caps them too; this is the client's own guard)
				if (Math.abs((long) p[a]) > MAX_POS || Math.abs((long) s[a]) > MAX_SIDE) {
					throw new IllegalArgumentException("too big");
				}
				int a0 = s[a] > 0 ? p[a] : p[a] + s[a] + 1, a1 = s[a] > 0 ? p[a] + s[a] - 1 : p[a];
				lo[a] = Math.min(lo[a], a0);
				hi[a] = Math.max(hi[a], a1);
			}
		}
		if (lo[0] == Integer.MAX_VALUE) {
			throw new IllegalArgumentException("no regions");
		}
		long boxCells = 1;                      // the merged box is what gets allocated: check it before
		for (int a = 0; a < 3; a++) {
			long side = (long) hi[a] - lo[a] + 1;
			if (side > MAX_SIDE) {
				throw new IllegalArgumentException("too big");
			}
			boxCells *= side;
		}
		if (boxCells > MAX_CELLS) {
			throw new IllegalArgumentException("too big");
		}
		Schem out = new Schem(name, hi[0] - lo[0] + 1, hi[1] - lo[1] + 1, hi[2] - lo[2] + 1);
		Map<BlockState, Integer> index = new HashMap<>();
		for (String k : regions.keySet()) {
			CompoundTag r = regions.getCompoundOrEmpty(k);
			int[] p = xyz(r.getCompoundOrEmpty("Position")), s = xyz(r.getCompoundOrEmpty("Size"));
			int sx = Math.abs(s[0]), sy = Math.abs(s[1]), sz = Math.abs(s[2]);
			int ox = (s[0] > 0 ? p[0] : p[0] + s[0] + 1) - lo[0], oy = (s[1] > 0 ? p[1] : p[1] + s[1] + 1) - lo[1],
				oz = (s[2] > 0 ? p[2] : p[2] + s[2] + 1) - lo[2];
			ListTag pal = r.getListOrEmpty("BlockStatePalette");
			int[] map = new int[pal.size()];
			for (int i = 0; i < pal.size(); i++) {
				BlockState st = state(pal.getCompoundOrEmpty(i));
				if (st == null || st.isAir()) {
					map[i] = 0;
					continue;
				}
				Integer have = index.get(st);
				if (have == null) {
					have = out.palette.size();
					out.palette.add(st);
					index.put(st, have);
				}
				map[i] = have;
			}
			long[] words = r.getLongArray("BlockStates").orElse(new long[0]);
			int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
			long mask = (1L << bits) - 1;
			int vol = sx * sy * sz;
			for (int i = 0; i < vol; i++) {
				long start = (long) i * bits;
				int w = (int) (start >>> 6), off = (int) (start & 63);
				if (w >= words.length) {
					break;
				}
				long v = words[w] >>> off;
				if (off + bits > 64 && w + 1 < words.length) {
					v |= words[w + 1] << (64 - off);
				}
				int pi = (int) (v & mask);
				if (pi >= map.length || map[pi] == 0) {
					continue;
				}
				int x = i % sx, z = (i / sx) % sz, y = i / (sx * sz);
				out.cells[((y + oy) * out.sz + (z + oz)) * out.sx + (x + ox)] = map[pi];
			}
		}
		return out;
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

	/** Same block, ignoring properties that change by themselves (power, waterlogging, leaf distance, crop age…). */
	static boolean same(final BlockState want, final BlockState have) {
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

	// ------------------------------------------------------------------ commands (screen + tests)
	static void command(final String cmd) {
		try {
			run(cmd);
		} catch (RuntimeException ex) {              // a bad argument (tests, a stale screen): a message, not a crash (COVL-11)
			status = "couldn't do that: " + cmd.trim().split("\\s+")[0];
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
					status = schem.name + " placed at " + origin.getX() + " " + origin.getY() + " " + origin.getZ();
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
				status = "";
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
		if (schem != null || pendingFile != null) {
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
			pendingFile = "file-" + o.get("id").getAsString();
			pendingName = o.get("n").getAsString();
			pendingId = o.get("id").getAsString();
			status = "bringing back " + pendingName + "…";
			startFetch(pendingFile, "/schematics/file/" + pendingId + ".nbt", false);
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
		Inventory inv = mc.player.getInventory();
		for (Map.Entry<Item, int[]> e : materials.entrySet()) {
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
			+ ",\"outline\":" + outline.size() + ",\"missingOnly\":" + missingOnly
			+ ",\"arrow\":" + (arrow(Minecraft.getInstance()) == null ? "null" : "\"" + SmpVoice.json(arrow(Minecraft.getInstance())) + "\"")
			+ ",\"nearest\":" + (nearest == null ? "null" : "[" + nearest.getX() + "," + nearest.getY() + "," + nearest.getZ() + "]")
			+ ",\"materials\":" + m + ",\"list\":" + (list.isEmpty() ? "[]" : "[\"" + names + "\"]")
			+ ",\"status\":\"" + SmpVoice.json(status) + "\"}";
		if (!out.equals(lastPublished)) {                  // the JS call only when something changed
			lastPublished = out;
			publishState(out);
		}
	}

	private static String lastPublished;

	// ------------------------------------------------------------------ JS glue
	@JSBody(params = {"key", "url", "text"}, script = "var m = window.__smpSchemDl || (window.__smpSchemDl = {});"
		+ " m[key] = { s: 0 };"
		+ " fetch(url, { credentials: 'same-origin', cache: 'no-store' }).then(function (r) {"
		+ "   if (!r.ok) { throw new Error('HTTP ' + r.status); } return text ? r.text() : r.arrayBuffer(); })"
		+ " .then(function (v) { m[key] = text ? { s: 1, t: v } : { s: 1, b: new Int8Array(v) }; })"
		+ " .catch(function () { m[key] = { s: -1 }; });")
	private static native void startFetch(String key, String url, boolean text);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; return m && m[key] ? m[key].s : -1;")
	private static native int fetchState(String key);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; var e = m && m[key]; if (m) { delete m[key]; } return e ? e.t : null;")
	private static native String takeText(String key);

	@JSBody(params = "key", script = "var m = window.__smpSchemDl; var e = m && m[key]; if (m) { delete m[key]; } return e ? e.b : null;")
	private static native Int8Array takeBytes(String key);

	@JSBody(script = "var c = window.__smpSchemCmd; window.__smpSchemCmd = null; return typeof c === 'string' ? c : null;")
	private static native String takeCommand();

	@JSBody(params = "s", script = "window.__smpSchematic = s;")
	private static native void publishState(String s);
}
