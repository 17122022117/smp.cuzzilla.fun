// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.Net;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Where this player's own parked cars are (the server's S_OWN: sent to the owner only, never to anyone else), as
 * marks on the minimap and the world map: a small car-shaped mark in the brand's gold, red when it is wrecked, hollow
 * while someone else drives it. Only the cars of the world the player is in are shown.
 */
final class SmpCarOwn {
	private static final int GOLD = 0xFFC8A24A, RED = 0xFFC0504D, EDGE = 0xFF050607;
	private static List<CarCodec.Own> cars = List.of();

	private SmpCarOwn() {
	}

	static void set(final List<CarCodec.Own> list) {
		cars = list;
	}

	static void clear() {
		cars = List.of();
	}

	static List<CarCodec.Own> all() {
		return cars;
	}

	/**
	 * Is a car in the server's world {@code world} in the dimension this client is in? The server names its worlds
	 * (world, world_nether, world_the_end); the client only knows the dimension.
	 */
	static boolean here(final Minecraft mc, final String world) {
		if (mc.level == null) {
			return false;
		}
		String dim = mc.level.dimension().identifier().getPath();
		boolean nether = world.endsWith("_nether"), end = world.endsWith("_the_end");
		return dim.equals("the_nether") ? nether : dim.equals("the_end") ? end : !nether && !end;
	}

	/** The mark itself, centred on x, y: a body with a cabin. */
	static void mark(final GuiGraphicsExtractor g, final int x, final int y, final int flags) {
		int c = (flags & Net.OWN_WRECKED) != 0 ? RED : GOLD;
		g.fill(x - 4, y - 2, x + 5, y + 3, EDGE);
		g.fill(x - 2, y - 4, x + 3, y - 1, EDGE);
		g.fill(x - 3, y - 1, x + 4, y + 2, c);
		g.fill(x - 1, y - 3, x + 2, y - 1, c);
		if ((flags & Net.OWN_DRIVEN) != 0) {              // somebody else has it: hollow
			g.fill(x - 2, y, x + 3, y + 1, EDGE);
		}
	}

	/** SmpMinimap: the cars within the map's square (the others pinned to its edge, as waypoints are). */
	static void drawOnMap(final GuiGraphicsExtractor g, final int x0, final int y0, final int s, final int px, final int pz) {
		Minecraft mc = Minecraft.getInstance();
		for (CarCodec.Own c : cars) {
			if (!here(mc, c.world)) {
				continue;
			}
			int dx = Math.max(-s / 2 + 4, Math.min(s / 2 - 5, c.x - px)), dz = Math.max(-s / 2 + 4, Math.min(s / 2 - 3, c.z - pz));
			mark(g, x0 + s / 2 + dx, y0 + s / 2 + dz, c.flags);
		}
	}

	/** For the debug line and the tests. */
	static String state() {
		StringBuilder sb = new StringBuilder("[");
		for (CarCodec.Own c : cars) {
			sb.append(sb.length() > 1 ? "," : "").append("{\"id\":").append(c.id).append(",\"name\":\"").append(c.name.replace("\\", "").replace("\"", ""))
				.append("\",\"world\":\"").append(c.world.replace("\\", "").replace("\"", "")).append("\",\"x\":").append(c.x).append(",\"y\":").append(c.y)
				.append(",\"z\":").append(c.z).append(",\"flags\":").append(c.flags).append('}');
		}
		return sb.append(']').toString();
	}
}
