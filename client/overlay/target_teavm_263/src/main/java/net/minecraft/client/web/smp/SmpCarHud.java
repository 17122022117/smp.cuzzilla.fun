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
	private static final int PANEL = 0xC0050607, WHITE = 0xFFE9ECEF, GREY = 0xFF9AA3A8, GREEN = 0xFF8FD19E, DARK = 0xFF4F7A52,
		GOLD = 0xFFC8A24A, RED = 0xFFC0504D, TRACK = 0x60FFFFFF;
	private static final int W = 78, H = 53;
	private static double steepSince = -1, edgeSince = -1;
	/** For the tests: what was last drawn. */
	static int shownSpeed = -1;
	static String shownGear = "";
	static double shownRevs, shownFuel = -1, shownHealth = -1;
	static String shownNote = "", shownTyres = "";
	static int shownRadio;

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
			steepSince = edgeSince = -1;
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		CarSpec spec = seen.spec;
		boolean driver = client.driving() == seen.id;
		int h = driver ? H : 26;
		int x0 = g.guiWidth() - W - 4, y0 = g.guiHeight() - h - 4;
		g.fill(x0, y0, x0 + W, y0 + h, PANEL);
		CarCodec.Status st = seen.status;
		CarState own = driver ? client.ownState() : null;
		// above the panel: the radio, and one note at most (the most pressing)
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
		int ay = y0 - 11;
		if (!note.isEmpty()) {
			int nw = mc.font.width(note);
			g.fill(x0 + W - nw - 6, ay - 2, x0 + W, ay + 9, PANEL);
			g.text(mc.font, note, x0 + W - nw - 3, ay, note.startsWith("wrecked") || note.startsWith("out of") ? RED : GOLD, false);
			ay -= 12;
		}
		shownRadio = st != null ? st.radio : 0;
		if (shownRadio != 0) {
			String radio = "radio " + shownRadio;
			int rw = mc.font.width(radio);
			g.fill(x0 + W - rw - 6, ay - 2, x0 + W, ay + 9, PANEL);
			g.text(mc.font, radio, x0 + W - rw - 3, ay, GREY, false);
		}
		// the speed, large, and its unit
		int kmh = (int) Math.round(v.speed() * 3.6);
		shownSpeed = kmh;
		String n = Integer.toString(kmh);
		g.pose().pushMatrix();
		g.pose().translate(x0 + 6, y0 + 5);
		g.pose().scale(2, 2);
		g.text(mc.font, n, 0, 0, WHITE, false);
		g.pose().popMatrix();
		g.text(mc.font, "km/h", x0 + 8 + mc.font.width(n) * 2, y0 + 12, GREY, false);
		if (!driver) {
			return true;
		}
		// the gear, in its own box
		String gear = v.gear < 0 ? "R" : v.gear == 0 ? "N" : Integer.toString(v.gear);
		shownGear = gear;
		int gx = x0 + W - 16;
		g.fill(gx, y0 + 4, gx + 12, y0 + 20, 0x30FFFFFF);
		g.text(mc.font, gear, gx + 6 - mc.font.width(gear) / 2, y0 + 8, v.gear < 0 ? GOLD : GREEN, false);
		// the revs: a bar from idle-less zero to the limit
		double revs = spec.redlineRpm > 0 ? Math.max(0, Math.min(1, v.rpm / spec.redlineRpm)) : 0;
		shownRevs = revs;
		int bx = x0 + 6, bw = W - 12, by = y0 + 26;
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
		// the fuel
		double fuel = Math.max(0, Math.min(1, tank));
		shownFuel = fuels ? fuel : -1;
		int fy = y0 + 35;
		if (fuels) {
			g.text(mc.font, "F", bx, fy - 2, fuel < 0.12 ? RED : GREY, false);
			g.fill(bx + 9, fy, bx + bw, fy + 3, TRACK);
			g.fill(bx + 9, fy, bx + 9 + (int) Math.round((bw - 9) * fuel), fy + 3, fuel < 0.12 ? RED : fuel < 0.25 ? GOLD : DARK);
		}
		// the car's health (once the server said: a test car has none), and a dot per tyre
		int hy = y0 + 44;
		int wheels = wears ? Math.min(8, v.wheels) : 0;
		int dotsW = wheels > 0 ? wheels * 5 - 1 : -5;
		double health = st != null && st.maxHealth > 0 ? Math.max(0, Math.min(1, st.health / st.maxHealth)) : -1;
		shownHealth = health;
		if (health >= 0) {
			g.text(mc.font, "+", bx, hy - 2, health < 0.25 ? RED : GREY, false);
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
}
