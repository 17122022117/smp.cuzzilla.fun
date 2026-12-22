// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * What someone in a car reads at a glance, bottom right, in the brand's colours: the speed (km/h: a block is a
 * metre), the gear, the revs as a bar that turns gold near the limit and red at it, and the fuel as a bar that turns
 * red when nearly dry. The driver sees all of it; a passenger the speed. It hides with the rest of the HUD (F1).
 */
final class SmpCarHud {
	private static final int PANEL = 0xC0050607, WHITE = 0xFFE9ECEF, GREY = 0xFF9AA3A8, GREEN = 0xFF8FD19E, DARK = 0xFF4F7A52,
		GOLD = 0xFFC8A24A, RED = 0xFFC0504D, TRACK = 0x60FFFFFF;
	private static final int W = 78, H = 44;
	/** For the tests: what was last drawn. */
	static int shownSpeed = -1;
	static String shownGear = "";
	static double shownRevs, shownFuel = -1;

	private SmpCarHud() {
	}

	/** SmpHud.draw: true while there is something that changes every frame. */
	static boolean draw(final GuiGraphicsExtractor g) {
		CarClient client = SmpCarNet.client();
		SmpCarNet.Seen seen = SmpCarNet.myCar != 0 ? SmpCarNet.seen(SmpCarNet.myCar) : null;
		CarView v = seen != null && client != null ? client.view(seen.id) : null;
		if (v == null || seen.spec == null) {
			shownSpeed = -1;
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		CarSpec spec = seen.spec;
		boolean driver = client.driving() == seen.id;
		int x0 = g.guiWidth() - W - 4, y0 = g.guiHeight() - H - 4 - (driver ? 0 : -18);
		int h = driver ? H : H - 18;
		g.fill(x0, y0, x0 + W, y0 + h, PANEL);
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
		CarState own = client.ownState();
		double fuel = own != null && spec.fuelCapacity > 0 ? Math.max(0, Math.min(1, own.fuel / spec.fuelCapacity)) : 0;
		shownFuel = fuel;
		int fy = y0 + 35;
		g.text(mc.font, "F", bx, fy - 2, fuel < 0.12 ? RED : GREY, false);
		g.fill(bx + 9, fy, bx + bw, fy + 3, TRACK);
		g.fill(bx + 9, fy, bx + 9 + (int) Math.round((bw - 9) * fuel), fy + 3, fuel < 0.12 ? RED : fuel < 0.25 ? GOLD : DARK);
		return true;
	}
}
