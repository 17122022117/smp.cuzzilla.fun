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
 * in a spot glows red; a right one makes its ghost disappear. The screen lists the materials: needed, carried, missing.
 * The owner allowed exactly this (guide + layers + materials), so nothing here places, breaks or pastes anything.
 * <p>
 * Tests (and the screen) drive it with commands: window.__smpSchemCmd = "load <id>" | "place" | "nudge dx dy dz" |
 * "rotate" | "mirror" | "layer <n|all>" | "hide" | "show" | "remove" | "list"; the state is window.__smpSchematic (JSON).
 */
public final class SmpSchematics {
	private static final int RADIUS = 24;          // ghosts within this many blocks of the player
	private static final int MAX_GHOSTS = 2048;
	private static final float GHOST_SCALE = 0.6F;
	private static final java.util.Set<String> LOOSE = java.util.Set.of("waterlogged", "powered", "distance", "persistent",
		"triggered", "power", "moisture", "age", "stage", "note", "instrument", "occupied", "has_book", "lit");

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
	static String status = "";
	static Schem schem;
	static BlockPos origin;
	static int rot;                  // quarter turns clockwise
	static boolean mirror;
	static int layer = -1;           // -1 = all, else a y index from the schematic's bottom
	static boolean hidden;
	static boolean layerMaterials;
	private static String pendingList, pendingFile, pendingName;
	private static ClientLevel ghostLevel;
	private static final Map<Long, Display.BlockDisplay> ghosts = new HashMap<>();
	private static final Map<Long, Long> ghostKind = new HashMap<>();   // pos -> state id << 1 | wrong
	private static int nextId = -1_500_000;
	private static int ticks, missing, wrong;
	static final Map<Item, int[]> materials = new LinkedHashMap<>();    // item -> {needed, carried}

	private SmpSchematics() {
	}

	// ------------------------------------------------------------------ network
	static void refreshList() {
		pendingList = "list";
		status = "loading your schematics…";
		startFetch(pendingList, "/schematics/mine.json", true);
	}

	static void load(final Entry e) {
		pendingFile = "file-" + e.id();
		pendingName = e.name();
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
				List<Entry> out = new ArrayList<>();
				for (JsonElement el : JsonParser.parseString(text).getAsJsonArray()) {
					JsonObject o = el.getAsJsonObject();
					JsonArray s = o.getAsJsonArray("size");
					out.add(new Entry(o.get("id").getAsString(), o.get("name").getAsString(), s.get(0).getAsInt(), s.get(1).getAsInt(),
						s.get(2).getAsInt(), o.get("blocks").getAsInt()));
				}
				list = out;
				status = out.isEmpty() ? "no schematics yet: upload one on the site (/schematics)" : "";
			}
		}
		if (pendingFile != null && fetchState(pendingFile) != 0) {
			Int8Array b = fetchState(pendingFile) == 1 ? takeBytes(pendingFile) : null;
			pendingFile = null;
			if (b == null) {
				status = "couldn't download it";
			} else {
				try {
					clearGhosts();
					schem = parse(pendingName, b.copyToJavaArray());
					origin = null;
					rot = 0;
					mirror = false;
					layer = -1;
					status = schem.name + " loaded: stand where its corner goes and press Place here";
				} catch (Exception ex) {
					schem = null;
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
				int a0 = s[a] > 0 ? p[a] : p[a] + s[a] + 1, a1 = s[a] > 0 ? p[a] + s[a] - 1 : p[a];
				lo[a] = Math.min(lo[a], a0);
				hi[a] = Math.max(hi[a], a1);
			}
		}
		if (lo[0] == Integer.MAX_VALUE) {
			throw new IllegalArgumentException("no regions");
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
		String[] a = cmd.trim().split("\\s+");
		Minecraft mc = Minecraft.getInstance();
		switch (a[0]) {
			case "list" -> refreshList();
			case "load" -> list.stream().filter(e -> e.id().equals(a[1])).findFirst().ifPresent(SmpSchematics::load);
			case "place" -> {
				if (schem != null && mc.player != null) {
					origin = mc.player.blockPosition();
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
			case "rotate" -> rot = (rot + 1) % 4;
			case "mirror" -> mirror = !mirror;
			case "layer" -> layer = a[1].equals("all") || schem == null ? -1 : Math.max(0, Math.min(schem.sy - 1, Integer.parseInt(a[1])));
			case "hide" -> hidden = true;
			case "show" -> hidden = false;
			case "remove" -> {
				origin = null;
				schem = null;
				status = "";
			}
			case "layer-materials" -> layerMaterials = !layerMaterials;
			case "screen" -> mc.gui.setScreen(new SmpSchematicScreen(null));
			default -> {
			}
		}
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
			ghostLevel = mc.level;
		}
		if (mc.level == null || mc.player == null) {
			return;
		}
		if (--ticks > 0) {
			return;
		}
		ticks = 10;                             // ~6 times a second at 60 fps: plenty for a guide
		update(mc);
		publish();
	}

	private static void update(final Minecraft mc) {
		Map<Long, long[]> want = new HashMap<>();   // pos -> {state index, wrong}
		missing = 0;
		wrong = 0;
		materials.clear();
		if (schem != null && origin != null) {
			BlockPos me = mc.player.blockPosition();
			for (int y = 0; y < schem.sy; y++) {
				boolean inLayer = layer < 0 || y == layer;
				for (int z = 0; z < schem.sz; z++) {
					for (int x = 0; x < schem.sx; x++) {
						int c = schem.cells[(y * schem.sz + z) * schem.sx + x];
						if (c == 0) {
							continue;
						}
						BlockState target = worldState(schem.palette.get(c));
						if (inLayer || !layerMaterials) {
							count(target);
						}
						if (!inLayer) {
							continue;
						}
						BlockPos p = world(x, y, z);
						BlockState have = mc.level.getBlockState(p);
						if (same(target, have)) {
							continue;
						}
						boolean bad = !(have.isAir() || have.canBeReplaced());
						if (bad) {
							wrong++;
						} else {
							missing++;
						}
						if (!hidden && Math.abs(p.getX() - me.getX()) <= RADIUS && Math.abs(p.getY() - me.getY()) <= RADIUS
							&& Math.abs(p.getZ() - me.getZ()) <= RADIUS) {
							want.put(p.asLong(), new long[] {c, bad ? 1 : 0});
						}
					}
				}
			}
		}
		if (want.size() > MAX_GHOSTS) {          // nearest first
			BlockPos me = mc.player.blockPosition();
			List<Long> keys = new ArrayList<>(want.keySet());
			keys.sort((a, b) -> Double.compare(BlockPos.of(a).distSqr(me), BlockPos.of(b).distSqr(me)));
			for (int i = MAX_GHOSTS; i < keys.size(); i++) {
				want.remove(keys.get(i));
			}
		}
		sync(mc.level, want);
		Inventory inv = mc.player.getInventory();
		for (Map.Entry<Item, int[]> e : materials.entrySet()) {
			int have = 0;
			for (int i = 0; i < inv.getContainerSize(); i++) {
				ItemStack s = inv.getItem(i);
				if (s.getItem() == e.getKey()) {
					have += s.getCount();
				}
			}
			e.getValue()[1] = have;
		}
	}

	private static void count(final BlockState s) {
		if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
			return;
		}
		if (s.hasProperty(BlockStateProperties.BED_PART) && s.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) {
			return;
		}
		Item item = s.is(Blocks.WATER) ? Items.WATER_BUCKET : s.is(Blocks.LAVA) ? Items.LAVA_BUCKET : s.getBlock().asItem();
		if (item == Items.AIR) {
			return;
		}
		int n = s.hasProperty(BlockStateProperties.SLAB_TYPE) && s.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE ? 2 : 1;
		materials.computeIfAbsent(item, k -> new int[2])[0] += n;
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
		for (Map.Entry<Long, long[]> e : want.entrySet()) {
			if (ghosts.containsKey(e.getKey())) {
				continue;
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
		CompoundTag t = new CompoundTag();
		t.put("block_state", NbtUtils.writeBlockState(s));
		float off = (1 - GHOST_SCALE) / 2;
		CompoundTag tr = new CompoundTag();
		tr.put("translation", floats(off, off, off));
		tr.put("scale", floats(GHOST_SCALE, GHOST_SCALE, GHOST_SCALE));
		tr.put("left_rotation", floats(0, 0, 0, 1));
		tr.put("right_rotation", floats(0, 0, 0, 1));
		t.put("transformation", tr);
		CompoundTag light = new CompoundTag();
		light.putInt("sky", 15);
		light.putInt("block", 15);
		t.put("brightness", light);
		if (wrong) {
			t.putInt("glow_color_override", 0xE03030);
			t.putBoolean("Glowing", true);
		}
		Display.BlockDisplay d = new Display.BlockDisplay(net.minecraft.world.entity.EntityTypes.BLOCK_DISPLAY, level);
		d.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), t));
		if (wrong) {
			d.setGlowingTag(true);
		}
		return d;
	}

	private static ListTag floats(final float... v) {
		ListTag l = new ListTag();
		for (float f : v) {
			l.add(FloatTag.valueOf(f));
		}
		return l;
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
				.append(',').append(e.getValue()[1]).append(']');
		}
		m.append(']');
		String names = String.join("\",\"", list.stream().map(e -> e.id() + "|" + e.name().replace("\"", "'")).toList());
		publishState("{\"loaded\":" + (schem == null ? "null" : "\"" + schem.name.replace("\"", "'") + "\"")
			+ ",\"placed\":" + (origin != null) + ",\"origin\":" + (origin == null ? "null" : "[" + origin.getX() + "," + origin.getY() + "," + origin.getZ() + "]")
			+ ",\"rot\":" + rot + ",\"mirror\":" + mirror + ",\"layer\":" + layer + ",\"hidden\":" + hidden
			+ ",\"ghosts\":" + ghosts.size() + ",\"missing\":" + missing + ",\"wrong\":" + wrong
			+ ",\"materials\":" + m + ",\"list\":" + (list.isEmpty() ? "[]" : "[\"" + names + "\"]")
			+ ",\"status\":\"" + status.replace("\"", "'") + "\"}");
	}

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
