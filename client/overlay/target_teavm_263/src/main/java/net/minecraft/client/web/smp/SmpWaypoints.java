// SMP: waypoints (owner 2026-12-10). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.world.phys.Vec3;

/**
 * Your waypoints, per server + dimension, in this browser (localStorage "smp.waypoints"): B adds one where you stand,
 * U lists them (rename, hide, delete; no teleporting), dying adds "death" (one, replaced each time). Shown as a marker
 * with name + distance on the screen, projected from the camera (any distance: no entities, so nothing depends on
 * loaded chunks), and as dots on the minimap.
 */
public final class SmpWaypoints {
	static final int[] COLORS = {0x8FD19E, 0xE8C030, 0x5FA8E8, 0xE07A5F, 0xC77DFF, 0xF2F2F2};

	/** One waypoint. */
	static final class Wp {
		String name;
		int x, y, z, color;
		boolean on = true;
		boolean death;                          // the death point: replaced on the next death (a name the player can reuse)
		float sx = Float.NaN, sy = Float.NaN;   // last screen position (tests)

		Wp(final String name, final int x, final int y, final int z, final int color) {
			this.name = name;
			this.x = x;
			this.y = y;
			this.z = z;
			this.color = color;
		}
	}

	private static final List<Wp> list = new ArrayList<>();
	private static String loadedKey = "";
	private static boolean deathSeen, anyShown;

	private SmpWaypoints() {
	}

	private static String overKey;
	private static List<Wp> overList = List.of();
	private static long overAt;

	/**
	 * In the Nether: your Overworld waypoints, at their Nether coordinates (x/8, z/8), to line up portals (review CMAP-20).
	 * Read from storage at most once a second; empty anywhere but the Nether.
	 */
	static List<Wp> overworldInNether(final Minecraft mc) {
		if (mc.level == null || mc.level.dimension() != net.minecraft.world.level.Level.NETHER) {
			return List.of();
		}
		String k = key(mc).replace("|" + mc.level.dimension().identifier() + "|", "|minecraft:overworld|");
		long now = System.currentTimeMillis();
		if (k.equals(overKey) && now - overAt < 1000) {
			return overList;
		}
		overKey = k;
		overAt = now;
		List<Wp> out = new ArrayList<>();
		try {
			String s = SmpHud.lsGet("smp.waypoints");
			JsonObject all = s == null ? null : JsonParser.parseString(s).getAsJsonObject();
			if (all != null && all.has(k)) {
				for (JsonElement el : all.getAsJsonArray(k)) {
					JsonObject o = el.getAsJsonObject();
					if (o.has("on") && !o.get("on").getAsBoolean()) {
						continue;
					}
					out.add(new Wp(o.get("n").getAsString(), Math.floorDiv(o.get("x").getAsInt(), 8), o.get("y").getAsInt(),
						Math.floorDiv(o.get("z").getAsInt(), 8), o.get("c").getAsInt()));
				}
			}
		} catch (Throwable ignored) {
		}
		overList = out;
		return out;
	}

	static List<Wp> list() {
		return list;
	}

	/** Per server + dimension + world (the hashed seed, like the world map): the test plot's waypoints never show up
	 *  in the season world (owner 2026-12-13). Waypoints saved under the old key (no seed) just stay unused. */
	static String key(final Minecraft mc) {
		String server = mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "local";
		long seed = net.minecraft.client.multiplayer.ClientPacketListener.webSeed;
		return server + "|" + mc.level.dimension().identifier() + "|" + Long.toHexString(seed * 0x9E3779B97F4A7C15L >>> 32);
	}

	static void frame(final Minecraft mc) {
		String k = key(mc);
		if (!k.equals(loadedKey)) {
			loadedKey = k;
			load();
		}
		boolean dead = mc.gui.screen() instanceof DeathScreen;
		if (dead && !deathSeen) {
			list.removeIf(w -> w.death);
			Wp d = new Wp("death", mc.player.getBlockX(), mc.player.getBlockY(), mc.player.getBlockZ(), 0xE05050);
			d.death = true;
			list.add(d);
			save();
		}
		deathSeen = dead;
	}

	static void addHere(final String name) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return;
		}
		addAt(name, mc.player.getBlockX(), mc.player.getBlockY(), mc.player.getBlockZ());
		mc.gui.hud.setOverlayMessage(net.minecraft.network.chat.Component.literal("waypoint added · "
			+ SmpHud.keyName(SmpHud.keyScreen) + " to manage"), false);
	}

	/** A new waypoint at a spot (the world map's right-click). */
	static Wp addAt(final String name, final int x, final int y, final int z) {
		int n = 1;                                                      // after the highest "waypoint n": no repeats after deletes
		for (Wp o : list) {
			if (o.name.startsWith("waypoint ")) {
				try {
					n = Math.max(n, Integer.parseInt(o.name.substring(9).trim()) + 1);
				} catch (NumberFormatException ignored) {
				}
			}
		}
		Wp w = new Wp(name == null || name.isBlank() ? "waypoint " + n : name.trim(), x, y, z, COLORS[(n - 1) % COLORS.length]);
		list.add(w);
		save();
		return w;
	}

	static void delete(final Wp w) {
		if (list.remove(w)) {
			save();
		}
	}

	static boolean anyShown() {
		return anyShown;
	}

	/** Screen markers: project each waypoint through the camera (yaw/pitch/fov), name + distance next to it. */
	static boolean draw(final GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		Camera cam = mc.gameRenderer.mainCamera();
		anyShown = false;
		if (!cam.isInitialized() || list.isEmpty()) {
			return false;
		}
		Vec3 c = cam.position();
		double yaw = Math.toRadians(cam.yRot()), pitch = Math.toRadians(cam.xRot());
		double fx = -Math.sin(yaw) * Math.cos(pitch), fy = -Math.sin(pitch), fz = Math.cos(yaw) * Math.cos(pitch);
		double rx = -fz, rz = fx, rl = Math.sqrt(rx * rx + rz * rz);                     // right = forward × up
		rx /= rl;
		rz /= rl;
		double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;                       // up = right × forward
		int w = g.guiWidth(), h = g.guiHeight();
		double k = (h / 2.0) / Math.tan(Math.toRadians(cam.getFov()) / 2.0);
		for (Wp p : list) {
			p.sx = Float.NaN;
			p.sy = Float.NaN;
			if (!p.on) {
				continue;
			}
			double dx = p.x + 0.5 - c.x, dy = p.y + 1.0 - c.y, dz = p.z + 0.5 - c.z;
			double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
			double depth = dx * fx + dy * fy + dz * fz;
			if (dist < 4 || depth < 0.5) {
				continue;
			}
			double sx = w / 2.0 + (dx * rx + dz * rz) / depth * k, sy = h / 2.0 - (dx * ux + dy * uy + dz * uz) / depth * k;
			if (sx < 0 || sx > w || sy < 0 || sy > h) {
				continue;
			}
			p.sx = (float) sx;
			p.sy = (float) sy;
			anyShown = true;
			int x = (int) sx, y = (int) sy, col = 0xFF000000 | p.color;
			g.fill(x - 2, y - 2, x + 3, y + 3, col);
			g.fill(x - 1, y - 1, x + 2, y + 2, 0xFF050607);
			String label = p.name + " · " + (int) dist + " m";
			int lw = mc.font.width(label);
			g.fill(x - lw / 2 - 2, y - 14, x + lw / 2 + 2, y - 4, 0xA0050607);
			g.centeredText(mc.font, label, x, y - 13, col);
		}
		return anyShown;
	}

	static void drawOnMap(final GuiGraphicsExtractor g, final int x0, final int y0, final int s, final int px, final int pz) {
		for (Wp p : list) {
			if (!p.on) {
				continue;
			}
			int dx = Math.max(-s / 2 + 2, Math.min(s / 2 - 2, p.x - px)), dz = Math.max(-s / 2 + 2, Math.min(s / 2 - 2, p.z - pz));
			int x = x0 + s / 2 + dx, y = y0 + s / 2 + dz;
			g.fill(x - 1, y - 1, x + 2, y + 2, 0xFF000000 | p.color);
		}
	}

	// ------------------------------------------------------------------ storage
	private static void load() {
		list.clear();
		try {
			String s = SmpHud.lsGet("smp.waypoints");
			if (s == null) {
				return;
			}
			JsonObject all = JsonParser.parseString(s).getAsJsonObject();
			if (!all.has(loadedKey)) {
				return;
			}
			for (JsonElement el : all.getAsJsonArray(loadedKey)) {
				JsonObject o = el.getAsJsonObject();
				Wp w = new Wp(o.get("n").getAsString(), o.get("x").getAsInt(), o.get("y").getAsInt(), o.get("z").getAsInt(), o.get("c").getAsInt());
				w.on = !o.has("on") || o.get("on").getAsBoolean();
				// older saves had no flag: their death point is the red "death" one
				w.death = o.has("d") ? o.get("d").getAsBoolean() : w.name.equals("death") && w.color == 0xE05050;
				list.add(w);
			}
		} catch (Throwable ignored) {
		}
	}

	static void save() {
		try {
			String s = SmpHud.lsGet("smp.waypoints");
			JsonObject all = s == null ? new JsonObject() : JsonParser.parseString(s).getAsJsonObject();
			JsonArray a = new JsonArray();
			for (Wp w : list) {
				JsonObject o = new JsonObject();
				o.addProperty("n", w.name);
				o.addProperty("x", w.x);
				o.addProperty("y", w.y);
				o.addProperty("z", w.z);
				o.addProperty("c", w.color);
				o.addProperty("on", w.on);
				if (w.death) {
					o.addProperty("d", true);
				}
				a.add(o);
			}
			all.add(loadedKey, a);
			SmpHud.lsSet("smp.waypoints", all.toString());
		} catch (Throwable ignored) {
		}
	}

	static String state() {
		StringBuilder b = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++) {
			Wp w = list.get(i);
			b.append(i > 0 ? "," : "").append("{\"name\":").append(SmpHud.json(w.name)).append(",\"x\":").append(w.x).append(",\"y\":").append(w.y)
				.append(",\"z\":").append(w.z).append(",\"on\":").append(w.on).append(",\"screen\":")
				.append(Float.isNaN(w.sx) ? "null" : "[" + (int) w.sx + "," + (int) w.sy + "]").append('}');
		}
		return b.append(']').toString();
	}
}
