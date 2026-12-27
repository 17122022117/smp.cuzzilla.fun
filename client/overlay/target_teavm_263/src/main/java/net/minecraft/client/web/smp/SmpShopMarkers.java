// SMP: chest shop markers on the minimap and the world map (docs/CHEST-SHOPS-PLAN.md § 3.7). Part of the smp overlay.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * The server sends (smp:qol SHOPS) the listed shops of this dimension whose owners show their location: position and a
 * short label ("1× Netherite Ingot · 12× Diamond"), plus whether it has stock. A new list replaces the old one (on
 * join, a dimension change and every shop change); hidden shops are never sent, so they can't be drawn. Small ember
 * squares (grey when sold out or paused): on the minimap only inside its square (never pinned to the edge, there can be
 * many), on the world map with the label under the cursor.
 */
public final class SmpShopMarkers {
	private SmpShopMarkers() {}

	static final int MAX = 300;

	static final class Shop {
		final int x, z;
		final boolean live;
		final String label;

		Shop(final int x, final int z, final boolean live, final String label) {
			this.x = x;
			this.z = z;
			this.live = live;
			this.label = label;
		}
	}

	private static List<Shop> shops = List.of();
	static long version;

	/** A SHOPS message (SmpQolNet.drain): short n, n × (int x, int z, byte flags, UTF label). */
	static void received(final java.io.DataInputStream in) throws java.io.IOException {
		int n = Math.min(in.readShort() & 0xFFFF, MAX);
		List<Shop> l = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			int x = in.readInt(), z = in.readInt();
			int flags = in.readByte();
			String label = in.readUTF();
			l.add(new Shop(x, z, (flags & 1) != 0, label.length() > 48 ? label.substring(0, 48) : label));
		}
		shops = l;
		version++;
	}

	/** A new connection: the old server's list is gone. */
	static void reset() {
		shops = List.of();
		version++;
	}

	private static int colour(final Shop s) {
		return s.live ? SmpHudKit.EMBER : 0xFF8A8F93;
	}

	static void drawOnMap(final GuiGraphicsExtractor g, final int x0, final int y0, final int size, final int px, final int pz) {
		for (Shop s : shops) {
			int dx = s.x - px, dz = s.z - pz;
			if (Math.abs(dx) > size / 2 - 2 || Math.abs(dz) > size / 2 - 2) {
				continue;
			}
			int x = x0 + size / 2 + dx, y = y0 + size / 2 + dz;
			g.fill(x - 2, y - 2, x + 2, y + 2, 0xFF050607);
			g.fill(x - 1, y - 1, x + 1, y + 1, colour(s));
		}
	}

	static void drawOnWorldMap(final GuiGraphicsExtractor g, final DoubleUnaryOperator screenX, final DoubleUnaryOperator screenY,
		final int w, final int h) {
		for (Shop s : shops) {
			double sx = screenX.applyAsDouble(s.x + 0.5), sy = screenY.applyAsDouble(s.z + 0.5);
			if (sx < 6 || sy < 18 || sx > w - 6 || sy > h - 30) {
				continue;
			}
			int x = (int) sx, y = (int) sy;
			g.fill(x - 3, y - 3, x + 3, y + 3, 0xFF050607);
			g.fill(x - 2, y - 2, x + 2, y + 2, colour(s));
		}
	}

	/** The world map's hover line for a shop under the cursor, or null. */
	static String hover(final DoubleUnaryOperator screenX, final DoubleUnaryOperator screenY, final double mx, final double my) {
		for (Shop s : shops) {
			if (Math.abs(screenX.applyAsDouble(s.x + 0.5) - mx) <= 4 && Math.abs(screenY.applyAsDouble(s.z + 0.5) - my) <= 4) {
				return "shop · " + s.label + " · " + s.x + " " + s.z;
			}
		}
		return null;
	}

	/** Test probe: the markers known. */
	static String state() {
		StringBuilder b = new StringBuilder("[");
		for (Shop s : shops) {
			b.append(b.length() > 1 ? "," : "").append("{\"label\":").append(SmpHud.json(s.label)).append(",\"x\":").append(s.x)
				.append(",\"z\":").append(s.z).append(",\"live\":").append(s.live).append("}");
		}
		return b.append("]").toString();
	}
}
