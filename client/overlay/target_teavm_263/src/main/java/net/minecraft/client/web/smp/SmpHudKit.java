// SMP HUD kit: one look for every in-game overlay of our features (owner 2026-12-23). Smp overlay.

package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Shared drawing for our HUD pieces, so every feature's overlay is drawn by the game (F1 hides it, the GUI scale applies,
 * screens cover it like the hotbar) and looks Minecraft + smp.cuzzilla.fun. Style guide: docs/BRANDING.md "HUD".
 * <ul>
 * <li>{@link #grid} / {@link #drawGrid}: pixel icons from character grids, one character = one GUI pixel, with a
 *   computed 1-px black outline (readable on snow and in caves). Palette {@link #pal}.</li>
 * <li>{@link #panel}: a vanilla-tooltip-shaped frame in brand colours (void fill, glow-to-doom border).</li>
 * <li>{@link #text}: the game font, brand text colour, vanilla drop shadow.</li>
 * <li>{@link #slot}: where each feature may draw, so nothing overlaps (GUI pixels, recomputed per frame).</li>
 * </ul>
 * Where to draw: from SmpHud.draw (Hud.webHudExtra: after the hotbar, effects and boss bars, before the sidebar, chat
 * and tab list) for anything chat may cover; Hud.webHudLate (after chat, before the tab list) is the voice badge's and
 * the signal effect's. Return true from a draw only while it animates every frame; otherwise put what changes into
 * SmpHud's fingerprint (Hud.webHudFingerprintExtra) so the cached HUD rebuilds when it changes.
 */
public final class SmpHudKit {
	// docs/BRANDING.md colour tokens, opaque ARGB
	public static final int VOID = 0xFF050607, IRON = 0xFF9AA3A8, DOOM = 0xFF4F7A52, GLOW = 0xFF8FD19E, TEXT = 0xFFE9ECEF,
		EMBER = 0xFFC8A24A, BLOOD = 0xFFC0504D, DIM = 0xFFB4BABE;
	/** Panel fill: the void, a little see-through like vanilla's tooltip. */
	public static final int PANEL_FILL = 0xE0050607;
	private static final int BORDER_TOP = 0x908FD19E, BORDER_BOTTOM = 0x904F7A52;

	private SmpHudKit() {
	}

	// ------------------------------------------------------------------ pixel icons
	/**
	 * A pixel grid from rows of characters ('.' = empty). Palette: W white, L light grey (shade), D dark grey, H highlight,
	 * K black, G glow, g doom green, R red, S dark red, E ember, I iron.
	 */
	public static char[][] grid(final String[] rows) {
		char[][] g = new char[rows.length][];
		for (int i = 0; i < rows.length; i++) {
			g[i] = rows[i].toCharArray();
		}
		return g;
	}

	public static int pal(final char k) {
		return switch (k) {
			case 'W' -> 0xFFF2F2F2;
			case 'L' -> 0xFFB9BDC2;
			case 'D' -> 0xFF474B51;
			case 'H' -> 0xFF676D75;
			case 'K' -> 0xFF000000;
			case 'G' -> GLOW;
			case 'g' -> DOOM;
			case 'R' -> 0xFFE0463F;
			case 'S' -> 0xFFA8302B;
			case 'E' -> EMBER;
			case 'I' -> IRON;
			default -> 0;
		};
	}

	/** Recolours a grid's pixels (e.g. the voice level lighting the mic): return the ARGB, or 0 for the palette's. */
	public interface Tint {
		int color(char k, int row, int col);
	}

	/** Draws a grid at GUI (x, y) with its 1-px black outline. The grid needs one free pixel on every side for it. */
	public static void drawGrid(final GuiGraphicsExtractor g, final int x, final int y, final char[][] px) {
		drawGrid(g, x, y, px, null);
	}

	public static void drawGrid(final GuiGraphicsExtractor g, final int x, final int y, final char[][] px, final Tint tint) {
		int rows = px.length, cols = 0;
		for (char[] r : px) {
			cols = Math.max(cols, r.length);
		}
		for (int r = 0; r < rows; r++) {                       // shape + outline, in runs of one colour
			int c = 0;
			while (c < cols) {
				int col = color(px, r, c, tint);
				if (col == 0) {
					c++;
					continue;
				}
				int c0 = c;
				while (c + 1 < cols && color(px, r, c + 1, tint) == col) {
					c++;
				}
				g.fill(x + c0, y + r, x + c + 1, y + r + 1, col);
				c++;
			}
		}
	}

	private static boolean on(final char[][] px, final int r, final int c) {
		return r >= 0 && r < px.length && c >= 0 && c < px[r].length && px[r][c] != '.';
	}

	private static int color(final char[][] px, final int r, final int c, final Tint tint) {
		if (!on(px, r, c)) {                                     // the outline: empty, next to a shape pixel
			return on(px, r - 1, c) || on(px, r + 1, c) || on(px, r, c - 1) || on(px, r, c + 1) ? 0xFF000000 : 0;
		}
		int t = tint == null ? 0 : tint.color(px[r][c], r, c);
		return t != 0 ? t : pal(px[r][c]);
	}

	// ------------------------------------------------------------------ panels + text
	/** A panel in vanilla's tooltip shape (rounded by a missing corner pixel, 1-px inner border), in brand colours. */
	public static void panel(final GuiGraphicsExtractor g, final int x0, final int y0, final int x1, final int y1) {
		g.fill(x0 + 1, y0, x1 - 1, y1, PANEL_FILL);
		g.fill(x0, y0 + 1, x0 + 1, y1 - 1, PANEL_FILL);
		g.fill(x1 - 1, y0 + 1, x1, y1 - 1, PANEL_FILL);
		g.fill(x0 + 1, y0 + 1, x1 - 1, y0 + 2, BORDER_TOP);             // border: glow at the top, doom at the bottom
		g.fill(x0 + 1, y1 - 2, x1 - 1, y1 - 1, BORDER_BOTTOM);
		g.fillGradient(x0 + 1, y0 + 2, x0 + 2, y1 - 2, BORDER_TOP, BORDER_BOTTOM);
		g.fillGradient(x1 - 2, y0 + 2, x1 - 1, y1 - 2, BORDER_TOP, BORDER_BOTTOM);
	}

	/** A panel with a coloured accent bar down its left side (radio TX = blood, held = glow, carried = iron). */
	public static void panel(final GuiGraphicsExtractor g, final int x0, final int y0, final int x1, final int y1, final int accent) {
		panel(g, x0, y0, x1, y1);
		g.fill(x0 + 1, y0 + 2, x0 + 2, y1 - 2, accent);
	}

	/** Text in the game font with vanilla's shadow. */
	public static void text(final GuiGraphicsExtractor g, final String s, final int x, final int y, final int color) {
		g.text(Minecraft.getInstance().font, s, x, y, color, true);
	}

	/** Text cut to a width, with an ellipsis. */
	public static String fit(final Font font, final String s, final int width) {
		if (font.width(s) <= width) {
			return s;
		}
		return font.plainSubstrByWidth(s, Math.max(0, width - font.width("…"))) + "…";
	}

	// ------------------------------------------------------------------ slots
	/** Where each feature draws. Rects in GUI pixels for the current frame; a feature stays inside its own. */
	public enum Slot {
		/** top left: the look-at panel (SmpLookAt). */
		LOOK_AT,
		/** top left, below the look-at panel: the race HUD (timer, lap, position). */
		RACE,
		/** top right: minimap + coordinates (SmpMinimap), below vanilla's effect icons. */
		MAP,
		/** bottom left, below the chat's lowest line, left of the hotbar: own voice badge + radio label (SmpVoiceHud). */
		VOICE,
		/** bottom right, right of the hotbar: car gauges (78x53). With touch buttons top left: the pedals are down there. */
		CAR,
		/** right edge, above the car slot and below the minimap: the pickup feed (lines stack upwards). */
		FEED,
		/** bottom right, the gun's ammo panel (SmpGunFx, ~130x48); seated in a vehicle it stacks above CAR. */
		AMMO
	}

	public record Rect(int x0, int y0, int x1, int y1) {
		public int w() {
			return x1 - x0;
		}

		public int h() {
			return y1 - y0;
		}
	}

	/** Width vanilla may use just left/right of the hotbar for the offhand slot or the attack indicator. */
	static int hotbarSide(final Minecraft mc, final boolean left) {
		if (mc.player == null) {
			return 0;
		}
		boolean offLeft = mc.player.getMainArm() == net.minecraft.world.entity.HumanoidArm.RIGHT;
		boolean offhand = !mc.player.getOffhandItem().isEmpty() && offLeft == left;
		boolean indicator = offLeft != left && mc.options.attackIndicator().get() == net.minecraft.client.AttackIndicatorStatus.HOTBAR;
		return offhand || indicator ? 29 : 0;
	}

	/** In a vehicle with a gun in hand (a passenger): car HUD at the bottom, ammo above it, the feed above both. */
	static boolean stacked(final Minecraft mc) {
		return SmpTouch.barBottom < 0 && mc.player != null && mc.player.isPassenger() && SmpGuns.current() != null;
	}

	private static Rect touchCar(final int w) {
		int x = 4 + SmpTouch.notchLeft, y = (w - 312) / 2 >= x + 78 + 2 ? 4 : SmpTouch.barBottom + 20;
		return new Rect(x, y, x + 78, y + 53);
	}

	public static Rect slot(final Slot s, final int w, final int h) {
		Minecraft mc = Minecraft.getInstance();
		int hotLeft = w / 2 - 91 - hotbarSide(mc, true), hotRight = w / 2 + 91 + hotbarSide(mc, false);
		int mapBottom = mc.player == null ? 4 : 4 + SmpHud.effectRows(mc) + SmpMinimap.shownSize + 14;
		return switch (s) {
			case LOOK_AT -> new Rect(2, 2, Math.min(w / 2 - 20, 220), 36);
			case RACE -> new Rect(2, 40, Math.min(w / 2 - 20, 160), 96);
			case MAP -> new Rect(w - 4 - Math.max(SmpMinimap.shownSize, 32) - 2, 2, w - 2, mapBottom);
			case VOICE -> new Rect(2, h - 24, Math.max(2, hotLeft - 3), h - 2);
			// (under the race's bars where the screen is too narrow to stand beside them: they are up to 312 wide, centred)
			case CAR -> SmpTouch.barBottom >= 0 ? touchCar(w) : new Rect(Math.max(hotRight + 3, w - 2 - 78), h - 2 - 53, w - 2, h - 2);
			case FEED -> new Rect(Math.max(hotRight + 3, w - 2 - 120), Math.min(h - 59, mapBottom + 4), w - 2,
				stacked(mc) ? h - 2 - 53 - 4 - 48 - 4 : h - 2 - 53 - 4);
			// a seated passenger may drive nothing but hold a gun: the ammo panel then stacks above the car HUD
			case AMMO -> stacked(mc) ? new Rect(Math.max(hotRight + 3, w - 132), h - 2 - 53 - 4 - 48, w - 2, h - 2 - 53 - 4)
				: new Rect(Math.max(hotRight + 3, w - 132), h - 50, w - 2, h - 2);
		};
	}
}
