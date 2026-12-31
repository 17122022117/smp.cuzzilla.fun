// SMP cars: the drift maps' points (docs/DRIFT-PLAN.md § Points). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Vec3;
import java.io.DataInputStream;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * What a drifting driver reads without looking away: at the very top of the screen the line of hype and under it the points at stake, big, as on
 * the classic drift servers ({@link SmpHype}); under them one short word on why the number moves or doesn't, or what a beginner tries next. When the slide ends the line goes
 * back to the server's name and the number stays for a few seconds. Under the car a small arc with a mark at the slide's angle (the well-paid part of
 * the arc is gold). The angle is the car's own as it is driven here; points, line, colour and words are the server's (smp:qol 21, DriftRuns),
 * which counts from its own simulation. Beside the points stand the time that is left to reach the finish, red in the last ten seconds, and how far it still is; while no
 * points are up both are in the bar at the top.
 */
final class SmpDriftHud {
	private static final int R = 60, FROM_BOTTOM = 92;
	/** Degrees at the arc's ends, and from where it pays well (DriftScore's 35). */
	private static final double MOST = 60, DEEP = 35;
	/** At 1080 pixels of screen height: the letters' size; on a phone a little bigger. Between two lines: 1.22 of it. */
	private static final double SIZE = 47.5 / 1080, TOUCH_SIZE = 0.0526, PITCH = 1.22;
	/** The start line's width, the widest of the shipped ones: 16.9 times the size, with a little air. */
	private static final double WIDEST = 17.2;
	private static boolean shown, sliding, much, up;
	private static int total, points, tone, rgb, left = -1, metres = -1;
	private static double combo = 1;
	private static String why = "", hype = "";
	/** For the tests: what was last drawn. */
	static String drawn = "null";

	private SmpDriftHud() {
	}

	/** What is on screen at this moment, GUI px: the arc's left, top, right and bottom edge and where the words at the top end; null = nothing. */
	static int[] rect;

	static void reset() {
		shown = false;
		why = "";
	}

	static void received(final DataInputStream in) throws IOException {
		int flags = in.readByte();
		shown = (flags & 1) != 0;
		if (!shown) {
			return;
		}
		sliding = (flags & 2) != 0;
		much = (flags & 4) != 0;
		total = in.readInt();
		up = (flags & 8) != 0;
		points = in.readInt();
		combo = in.readShort() / 100.0;
		in.readByte();                                     // (the word's number: a new one of the same text, for whoever animates it)
		tone = in.readByte();
		why = in.readUTF();
		hype = in.readUTF();
		rgb = in.readInt();
		left = in.available() >= 2 ? in.readShort() : -1;
		metres = in.available() >= 2 ? in.readShort() : -1;  // (a server from before the time limit)
		SmpHype.ready();                                  // (asks for the letters before the first slide)
	}

	/** Degrees between where the car goes and where it points, + = the nose to the right. */
	private static double angle(final CarState s) {
		Vec3 v = s.velocity(), f = s.rotation().rotate(Vec3.FORWARD), l = s.rotation().rotate(Vec3.LEFT);
		if (v.x * v.x + v.z * v.z < 4) {
			return 0;
		}
		return Math.toDegrees(Math.atan2(v.x * l.x + v.z * l.z, v.x * f.x + v.z * f.z));
	}

	/** SmpHud.draw: true while it is up (the mark moves every frame). */
	static boolean draw(final GuiGraphicsExtractor g) {
		CarClient client = SmpCarNet.client();
		CarState own = client != null && client.driving() != 0 ? client.ownState() : null;
		if (!shown || own == null) {
			drawn = "null";
			rect = null;
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		int cx = g.guiWidth() / 2, low = g.guiHeight() - FROM_BOTTOM, cy = low - R;
		double a = angle(own);
		// the arc: a dot every three degrees, gold where it pays well, lit up to the mark
		for (int d = -(int) MOST; d <= MOST; d += 3) {
			double t = Math.toRadians(d);
			boolean lit = sliding && (a > 0 ? d >= 0 && d <= a : d <= 0 && d >= a), deep = Math.abs(d) >= DEEP;
			int x = (int) Math.round(cx + R * Math.sin(t)), y = (int) Math.round(cy + R * Math.cos(t));
			g.fill(x - 1, y - 1, x + 1, y + 1, lit ? deep ? SmpHudKit.EMBER : SmpHudKit.GLOW : deep ? 0x80C89040 : 0x60FFFFFF);
		}
		double t = Math.toRadians(Math.max(-MOST, Math.min(MOST, a)));
		int mx = (int) Math.round(cx + R * Math.sin(t)), my = (int) Math.round(cy + R * Math.cos(t));
		g.fill(mx - 2, my - 3, mx + 2, my + 3, sliding ? much ? SmpHudKit.EMBER : SmpHudKit.TEXT : SmpHudKit.IRON);
		String n = up ? String.format(java.util.Locale.ROOT, "%,d", points) : "";
		String c = sliding && combo > 1 ? "x" + (combo == Math.rint(combo) ? Integer.toString((int) combo) : String.format(java.util.Locale.ROOT, "%.1f", combo)) : "";
		int[] at = top(g, mc, n);
		// under the points: the combo and why they move
		rect = new int[] {cx - R, low - R / 2, cx + R, low + 14, at[3] + 13};
		int y = at[3] + 2, gap = c.isEmpty() || why.isEmpty() ? 0 : 5, w = mc.font.width(c) + gap + mc.font.width(why), x = cx - w / 2;
		if (!c.isEmpty()) {
			SmpHudKit.text(g, c, x, y, SmpHudKit.EMBER);
		}
		int[] clock = up && left >= 0 ? clock(g, mc, at) : null;
		if (!why.isEmpty()) {
			SmpHudKit.text(g, why, x + mc.font.width(c) + gap, y, switch (tone) {
				case 2 -> SmpHudKit.EMBER;
				case 3 -> SmpHudKit.BLOOD;
				case 4 -> SmpHudKit.IRON;
				case 5 -> SmpHudKit.TEXT;
				default -> SmpHudKit.GLOW;
			});
		}
		if (SmpCarDebug.HERE) {
			drawn = "{\"angle\":" + Math.round(a) + ",\"sliding\":" + sliding + ",\"points\":\"" + n + "\",\"line\":\"" + (up ? hype.replace("\"", "'") : "") + "\",\"colour\":" + rgb
				+ ",\"combo\":\"" + c + "\",\"why\":\"" + why.replace("\"", "'") + "\",\"total\":" + total + ",\"letters\":" + SmpHype.drawn + ",\"plain\":" + SmpHype.plain()
				+ ",\"rect\":[" + (cx - R) + "," + (low - R / 2) + "," + (cx + R) + "," + (low + 14) + "],\"top\":[" + at[0] + "," + at[1] + "," + at[2] + "," + at[3] + "," + at[4] + "," + at[5] + "]"
				+ ",\"left\":" + left + ",\"far\":\"" + (clock == null ? "" : far) + "\",\"clock\":" + (clock == null ? "null" : "[" + clock[0] + "," + clock[1] + "," + clock[2] + "," + clock[3] + "]")
				+ ",\"words\":[" + x + "," + y + "," + (x + w) + "," + (y + 9) + "]}";
		}
		return true;
	}

	/** The way to the finish as it was last drawn; empty: no room. */
	private static String far = "";
	/** Seconds before the end from which the time is red (DriftRuns.LAST). */
	private static final int LAST = 10;

	/** The time left, right of the points and on their line, in the game's own letters, and small behind it the way to the finish if there is room; returns the time's edges. */
	private static int[] clock(final GuiGraphicsExtractor g, final Minecraft mc, final int[] at) {
		String t = left / 60 + ":" + (left % 60 < 10 ? "0" : "") + left % 60;
		// as tall as two thirds of the points; in whole steps of the screen's own pixels, so the letters stay sharp
		int s = Math.max(1, (int) mc.getWindow().getGuiScale()), row = at[3] - at[5];
		float k = Math.max(1, Math.round(row * s * 0.66f / 8)) / (float) s;
		int w = (int) Math.ceil(mc.font.width(t) * k), h = (int) Math.ceil(8 * k), x = at[4] + 6, y = at[5] + (row - h) / 2;
		if (left <= LAST) {
			g.fill(x - 3, y - 2, x + w + 2, y + h + 2, 0x99000000);   // the red alone is lost against an evening sky
		}
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(k, k);
		g.text(mc.font, t, 0, 0, left <= LAST ? SmpHudKit.BLOOD : SmpHudKit.TEXT, true);
		g.pose().popMatrix();
		String m = metres + " m";
		int mx = x + w + 5, end = g.guiWidth() - (SmpHud.minimap && SmpTouch.barBottom < 0 ? SmpMinimap.shownSize + 10 : 4);
		far = metres >= 0 && mx + mc.font.width(m) <= end ? m : "";
		if (!far.isEmpty()) {
			SmpHudKit.text(g, far, mx, y + h - 8, SmpHudKit.TEXT);
		}
		return new int[] {x, y, x + w, y + h};
	}

	/** The two lines at the top, in the screen's own pixels; returns the room they have or would have, in GUI pixels (left, top, right, bottom), then the points' right edge and top. */
	private static int[] top(final GuiGraphicsExtractor g, final Minecraft mc, final String n) {
		int s = Math.max(1, (int) mc.getWindow().getGuiScale()), sw = g.guiWidth() * s, sh = g.guiHeight() * s, bar = SmpTouch.barBottom;
		// clear of the minimap on a small window; under the buttons on a phone
		double room = SmpHud.minimap && bar < 0 ? sw - 2 * s * (SmpMinimap.shownSize + 10) : sw * 0.96;
		room = Math.max(room, sw * 0.4);
		int px = (int) Math.max(10, Math.round(Math.min((bar >= 0 ? TOUCH_SIZE : SIZE) * sh, room / WIDEST)));
		int y = bar >= 0 ? (bar + 3) * s : (int) Math.round(sh * 2 / 1080.0), pitch = (int) Math.round(px * PITCH), wide = 0, number = 0;
		if (!n.isEmpty() && SmpHype.ready()) {
			g.pose().pushMatrix();
			g.pose().scale(1f / s, 1f / s);
			int linePx = px;
			if (!hype.isEmpty() && !SmpHype.plain()) {
				wide = SmpHype.line(hype, linePx);
				if (wide > room) {                              // a longer line from the config: only it is smaller
					linePx = (int) Math.max(8, Math.floor(px * room / wide));
					wide = SmpHype.line(hype, linePx);
				}
			}
			int nw = SmpHype.plain() ? 0 : SmpHype.numberWidth(n, px);
			if (!SmpHype.plain()) {
				if (!hype.isEmpty()) {
					SmpHype.drawLine(g, sw / 2, y, rgb);
				}
				SmpHype.drawNumber(g, n, sw / 2, y + pitch, px, rgb);
			} else {                                            // this browser gives no drawn letters: the game's own font
				float k = px / 9f;
				int row = y;
				for (String t : new String[] {hype, n}) {
					float f = (float) Math.min(k, room / Math.max(1, mc.font.width(t)));
					number = Math.round(mc.font.width(t) * f);
					g.pose().pushMatrix();
					g.pose().translate(sw / 2f - mc.font.width(t) * f / 2, row);
					g.pose().scale(f, f);
					g.text(mc.font, t, 0, 0, 0xFF000000 | rgb, true);
					g.pose().popMatrix();
					wide = Math.max(wide, Math.round(mc.font.width(t) * f));
					row += pitch;
				}
			}
			wide = Math.max(wide, nw);
			number = Math.max(number, nw);
			g.pose().popMatrix();
		}
		return new int[] {(sw - wide) / 2 / s, y / s, (sw + wide + 2 * s - 1) / 2 / s, (int) Math.ceil((y + pitch + px * 1.14) / s),
			(sw + number + 2 * s - 1) / 2 / s, (y + pitch) / s};
	}
}
