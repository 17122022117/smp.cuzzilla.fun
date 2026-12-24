// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.Net;
import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * What someone in a car reads at a glance, bottom right, in the brand's colours: the speed (km/h: a block is a
 * metre), the gear, the revs as a bar that turns gold near the limit and red at it, and the fuel as a bar that turns
 * red when nearly dry, then the car's health and a dot per tyre (green, gold when worn, red when flat). The driver
 * sees all of it; a passenger the speed. Above it, only when there is something to say: the car radio's channel, and
 * one short note (wrecked, out of fuel, a flat tyre, too steep for a car, the world ahead not loaded yet). It hides
 * with the rest of the HUD (F1).
 */
final class SmpCarHud {
	private static final int WHITE = SmpHudKit.TEXT, GREY = SmpHudKit.IRON, GREEN = SmpHudKit.GLOW, DARK = SmpHudKit.DOOM,
		GOLD = SmpHudKit.EMBER, RED = SmpHudKit.BLOOD, TRACK = 0x60FFFFFF;
	private static final int W = 78, H = 53;
	private static double steepSince = -1, edgeSince = -1;
	/** For the tests: what was last drawn. */
	static int shownSpeed = -1;
	static String shownGear = "";
	static double shownRevs, shownFuel = -1, shownHealth = -1;
	static String shownNote = "", shownTyres = "";
	static int shownRadio;
	/** For the tests: the rects last drawn (GUI pixels, x0 y0 x1 y1): the gauge panel, then each chip; and the slots. */
	static String shownRects = "[]";
	/** The highest GUI y the car HUD drew at this frame (its chips may reach into the feed's bottom; the pickup feed
	 *  starts above it). Integer.MAX_VALUE: nothing drawn. */
	static int top = Integer.MAX_VALUE;

	private static int chipTop = Integer.MAX_VALUE;

	private SmpCarHud() {
	}

	/** SmpHud.draw: true while there is something that changes every frame. */
	static boolean draw(final GuiGraphicsExtractor g) {
		CarClient client = SmpCarNet.client();
		SmpCarNet.Seen seen = SmpCarNet.myCar != 0 ? SmpCarNet.seen(SmpCarNet.myCar) : null;
		CarView v = seen != null && client != null ? client.view(seen.id) : null;
		if (v == null || seen.spec == null) {
			shownSpeed = -1;
			shownNote = "";
			shownRadio = 0;
			shownRects = "[]";
			top = Integer.MAX_VALUE;
			steepSince = edgeSince = -1;
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		CarSpec spec = seen.spec;
		boolean driver = client.driving() == seen.id;
		// the kit's car slot, bottom right of the hotbar (SmpHudKit.Slot.CAR); a passenger's panel is the speed only
		SmpHudKit.Rect slot = SmpHudKit.slot(SmpHudKit.Slot.CAR, g.guiWidth(), g.guiHeight());
		int w = Math.min(W, slot.w());
		int h = driver ? H : 26;
		int x1 = slot.x1(), x0 = x1 - w, y1 = slot.y1(), y0 = y1 - h;
		StringBuilder rects = new StringBuilder("[").append(rect(x0, y0, x1, y1));
		SmpHudKit.panel(g, x0, y0, x1, y1);
		CarCodec.Status st = seen.status;
		CarState own = driver ? client.ownState() : null;
		double now = SmpCarNet.now();
		boolean steep = driver && (v.flags & PhysCar.CLIMB_BLOCKED) != 0;
		steepSince = steep ? steepSince < 0 ? now : steepSince : -1;
		boolean edge = driver && SmpCarWorld.unloaded > 0;
		edgeSince = edge ? edgeSince < 0 ? now : edgeSince : -1;
		double tank = own != null && seen.spec.fuelCapacity > 0 ? own.fuel / seen.spec.fuelCapacity : st != null ? st.fuel / 255.0 : 1;
		int flat = own != null ? own.flatMask : st != null ? st.flatMask : 0;
		// a car whose spec (the server's, from S_ADD) burns nothing or wears nothing has no fuel bar or tyre dots: the
		// race server's cars (racing: fuel use and tyre wear 0)
		boolean fuels = seen.spec.fuelIdle > 0 || seen.spec.fuelPerBlock > 0;
		boolean wears = seen.spec.wearPerMeter > 0 || seen.spec.wearPerSlipMeter > 0 || flat != 0;
		String note = st != null && (st.flags & Net.STATUS_WRECKED) != 0 ? "wrecked: a repair kit gets it going"
			: driver && fuels && tank <= 0 ? "out of fuel: coal or charcoal"
			: edge && now - edgeSince > 0.4 ? "the world ahead isn't loaded yet"
			: steep && now - steepSince > 0.6 ? "too steep for this car: build a slab road"
			: driver && flat != 0 ? "flat tyre: swap it at the workshop" : "";
		shownNote = note;
		shownRadio = st != null ? st.radio : 0;
		boolean urgent = note.startsWith("wrecked") || note.startsWith("out of");
		// the chips (one note at most, the most pressing, and the car radio's channel) above the panel: inside the car
		// slot while a gun's ammo panel sits on top of it (a passenger with a gun), else up into the feed's bottom; a
		// driver holding a gun has no room above, so the note takes the panel's lower rows (fuel, health, tyres)
		boolean stacked = SmpHudKit.stacked(mc);
		boolean inPanel = stacked && driver && !note.isEmpty();
		chipTop = Integer.MAX_VALUE;
		if (!inPanel) {
			SmpHudKit.Rect feed = SmpHudKit.slot(SmpHudKit.Slot.FEED, g.guiWidth(), g.guiHeight());
			int top = stacked ? slot.y0() : Math.max(feed.y0(), feed.y1() - 40);   // (the feed's lines stack from its top)
			int cw = stacked ? w : Math.max(w, feed.w());
			int by = y0 - 2;
			if (!note.isEmpty()) {
				by = chip(g, mc, note, x1, by, cw, top, urgent ? RED : GOLD, urgent ? RED : GOLD, rects);
			}
			if (shownRadio != 0 && by >= 0) {
				chip(g, mc, "radio " + shownRadio, x1, by, cw, top, GREY, -1, rects);
			}
		}
		shownRects = rects.append("]").toString();
		top = Math.min(y0, chipTop);
		// the speed, large, and its unit
		int kmh = (int) Math.round(v.speed() * 3.6);
		shownSpeed = kmh;
		String n = Integer.toString(kmh);
		g.pose().pushMatrix();
		g.pose().translate(x0 + 6, y0 + 5);
		g.pose().scale(2, 2);
		g.text(mc.font, n, 0, 0, WHITE, true);
		g.pose().popMatrix();
		SmpHudKit.text(g, "km/h", x0 + 8 + mc.font.width(n) * 2, y0 + 12, GREY);
		if (!driver) {
			return true;
		}
		// the gear, in its own box
		String gear = v.gear < 0 ? "R" : v.gear == 0 ? "N" : Integer.toString(v.gear);
		shownGear = gear;
		int gx = x1 - 16;
		g.fill(gx, y0 + 4, gx + 12, y0 + 20, 0x30FFFFFF);
		SmpHudKit.text(g, gear, gx + 6 - mc.font.width(gear) / 2, y0 + 8, v.gear < 0 ? GOLD : GREEN);
		// the revs: a bar from idle-less zero to the limit
		double revs = spec.redlineRpm > 0 ? Math.max(0, Math.min(1, v.rpm / spec.redlineRpm)) : 0;
		shownRevs = revs;
		int bx = x0 + 6, bw = w - 12, by = y0 + 26;
		g.fill(bx, by, bx + bw, by + 4, TRACK);
		int lit = (int) Math.round(bw * revs);
		int gold = (int) (bw * 0.82), red = (int) (bw * 0.94);
		g.fill(bx, by, bx + Math.min(lit, gold), by + 4, GREEN);
		if (lit > gold) {
			g.fill(bx + gold, by, bx + Math.min(lit, red), by + 4, GOLD);
		}
		if (lit > red) {
			g.fill(bx + red, by, bx + lit, by + 4, RED);
		}
		double fuel = Math.max(0, Math.min(1, tank));
		shownFuel = fuels ? fuel : -1;
		double health = st != null && st.maxHealth > 0 ? Math.max(0, Math.min(1, st.health / st.maxHealth)) : -1;
		shownHealth = health;
		if (inPanel) {                                   // the note in the panel's lower rows, wrapped to its width
			int ly = y0 + 33;
			for (String line : wrap(mc, note, bw)) {
				if (ly + 8 > y1 - 2) {
					break;
				}
				SmpHudKit.text(g, line, bx, ly, urgent ? RED : GOLD);
				ly += 9;
			}
			shownTyres = "";
			return true;
		}
		// the fuel
		int fy = y0 + 35;
		if (fuels) {
			SmpHudKit.text(g, "F", bx, fy - 2, fuel < 0.12 ? RED : GREY);
			g.fill(bx + 9, fy, bx + bw, fy + 3, TRACK);
			g.fill(bx + 9, fy, bx + 9 + (int) Math.round((bw - 9) * fuel), fy + 3, fuel < 0.12 ? RED : fuel < 0.25 ? GOLD : DARK);
		}
		// the car's health (once the server said: a test car has none), and a dot per tyre
		int hy = y0 + 44;
		int wheels = wears ? Math.min(8, v.wheels) : 0;
		int dotsW = wheels > 0 ? wheels * 5 - 1 : -5;
		if (health >= 0) {
			SmpHudKit.text(g, "+", bx, hy - 2, health < 0.25 ? RED : GREY);
			int hw = bw - 9 - dotsW - 5;
			g.fill(bx + 9, hy, bx + 9 + hw, hy + 3, TRACK);
			g.fill(bx + 9, hy, bx + 9 + (int) Math.round(hw * health), hy + 3, health < 0.25 ? RED : health < 0.5 ? GOLD : DARK);
		}
		StringBuilder tyres = new StringBuilder();
		for (int i = 0; i < wheels; i++) {
			boolean gone = (flat >> i & 1) != 0;
			double wear = own != null && i < own.wear.length ? own.wear[i] : 0;
			int c = gone ? RED : wear > 0.6 ? GOLD : GREEN;
			tyres.append(gone ? 'x' : wear > 0.6 ? 'w' : 'o');
			int tx = bx + bw - dotsW + i * 5;
			g.fill(tx, hy - 1, tx + 4, hy + 4, c);
		}
		shownTyres = tyres.toString();
		return true;
	}

	/**
	 * A chip (a kit panel with its text, accent = -1 none) right-aligned at x1 with its bottom at {@code bottom}, the
	 * text wrapped to {@code width}; not drawn when it would reach above {@code top}. Returns the next chip's bottom
	 * (-1: no room left).
	 */
	private static int chip(final GuiGraphicsExtractor g, final Minecraft mc, final String s, final int x1, final int bottom,
		final int width, final int top, final int color, final int accent, final StringBuilder rects) {
		java.util.List<String> lines = wrap(mc, s, width - 8);
		int tw = 0;
		for (String l : lines) {
			tw = Math.max(tw, mc.font.width(l));
		}
		int cx0 = x1 - tw - 8, cy0 = bottom - lines.size() * 9 - 3;
		if (cy0 < top) {
			return -1;
		}
		if (accent != -1) {
			SmpHudKit.panel(g, cx0, cy0, x1, bottom, accent);
		} else {
			SmpHudKit.panel(g, cx0, cy0, x1, bottom);
		}
		for (int i = 0; i < lines.size(); i++) {
			SmpHudKit.text(g, lines.get(i), cx0 + 4, cy0 + 2 + i * 9, color);
		}
		rects.append(",").append(rect(cx0, cy0, x1, bottom));
		chipTop = Math.min(chipTop, cy0);
		return cy0 - 2;
	}

	/** Words to lines no wider than width (a word wider than that is cut by the kit's fit). */
	static java.util.List<String> wrap(final Minecraft mc, final String s, final int width) {
		java.util.List<String> out = new java.util.ArrayList<>();
		StringBuilder line = new StringBuilder();
		for (String word : s.split(" ")) {
			String next = line.length() == 0 ? word : line + " " + word;
			if (mc.font.width(next) <= width || line.length() == 0) {
				line.setLength(0);
				line.append(SmpHudKit.fit(mc.font, next, width));
			} else {
				out.add(line.toString());
				line.setLength(0);
				line.append(SmpHudKit.fit(mc.font, word, width));
			}
		}
		if (line.length() > 0) {
			out.add(line.toString());
		}
		return out;
	}

	private static String rect(final int x0, final int y0, final int x1, final int y1) {
		return "[" + x0 + "," + y0 + "," + x1 + "," + y1 + "]";
	}
}
