// SMP proximity voice: your own badge, the radio label and the voice hints, drawn in the game's HUD. Smp overlay.

package net.minecraft.client.web.smp;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.teavm.jso.JSBody;

/**
 * Bottom left of the HUD (owner 2026-12-23: it used to be an HTML canvas over the game): a 16x16 pixel-art badge while
 * you talk, are muted, deafened or have no microphone, and beside it the hand radio's label. Drawn by the Hud
 * (Hud.webHudLate, before the tab list), so it scales with the GUI scale, hides with F1 and sits under screens like the
 * hotbar. The one-time "hold V to talk" hint and the "browser blocked the microphone" notice are a tutorial-style toast
 * (HintToast) with the same pixel mic. Hidden while the chat is open: the chat box and its input own that corner then, and keys are
 * text (no push-to-talk).
 * <p>What to show is decided in client/smp-voice.js; it comes back from every frame's pose call (SmpVoice.frame) as one
 * string: kind, level 0..6, radio kind, radio text, hint lines (\u0001-separated). Phones draw none of this (the talk
 * button shows the state, the radio pill stays a page element at the top): the string is empty there.
 * <p>The icons are our own, drawn from the grids below (one character = one GUI pixel); the black outline is computed
 * around every shape, so they read on snow and in a cave alike.
 */
public final class SmpVoiceHud {
	// W white, L light grey (shade), D capsule / ear cup, H capsule highlight, R strike, S strike shade. The outline is
	// added around every non-'.' pixel (4 neighbours).
	static final String[] MIC = {
		"................",
		"......WWWW......",
		".....WHDDDW.....",
		".....WHDDDL.....",
		".....WDDDDL.....",
		"...W.WDDDDL.L...",
		"...W.WDDDDL.L...",
		"...W.WDDDDL.L...",
		"...W.WDDDDL.L...",
		"...W..WLLL..L...",
		"....W......L....",
		".....WWWLLL.....",
		".......WL.......",
		".....WWWLLL.....",
		"................",
		"................",
	};
	static final String[] HEADSET = {
		"................",
		"................",
		".....WWWWWW.....",
		"...WW......LL...",
		"..W..........L..",
		".W............L.",
		".W............L.",
		".W............L.",
		".WWWW......WWLL.",
		".WDDW......WDDL.",
		".WDDW......WDDL.",
		".WDDW......WDDL.",
		".WDDW......WDDL.",
		".WWWL......WLLL.",
		"................",
		"................",
	};
	static final String[] STRIKE = {
		"................",
		"................",
		"..RR............",
		"...RS...........",
		"....RS..........",
		".....RS.........",
		"......RS........",
		".......RS.......",
		"........RS......",
		".........RS.....",
		"..........RS....",
		"...........RS...",
		"............RS..",
		".............SS.",
		"................",
		"................",
	};
	static final int ICON = 16, MARGIN = 2, LABEL_X = MARGIN + ICON + 3;
	static final int GLOW = 0xFF8FD19E, GLOW_DARK = 0xFF5FA46F, BLOOD = 0xFFC0504D, IRON = 0xFF9AA3A8, TEXT = 0xFFE9ECEF;
	static final int BACKDROP = 0xA0050607;

	private static String last = "";
	private static String kind = "", radioKind = "", radioText = "";
	private static String[] hint = new String[0];
	/** The hint the toast shows now ("" = none; the toast hides once smp-voice.js drops it). */
	private static String toastText = "";
	private static int level;
	/** What the last HUD build drew (tests: window.__smpVoice.debug().hud). */
	private static String drawn = "{}", published = "";

	private SmpVoiceHud() {
	}

	/** A pixel grid from rows of characters (palette: {@link #pal}; '.' = empty). Other HUD pieces may draw with it. */
	public static char[][] grid(final String[] rows) {
		char[][] g = new char[rows.length][];
		for (int i = 0; i < rows.length; i++) {
			g[i] = rows[i].toCharArray();
		}
		return g;
	}

	private static final char[][] G_MIC = grid(MIC), G_HEADSET = grid(HEADSET), G_STRIKE = grid(STRIKE);

	/** Every frame, from SmpVoice.frame: what smp-voice.js wants shown ("" = nothing, also when not in a world). */
	static void update(final String s) {
		String v = s == null ? "" : s;
		if (v.equals(last)) {
			return;
		}
		last = v;
		String[] f = v.split("\u0001", -1);
		kind = f.length > 0 ? f[0] : "";
		level = f.length > 1 && !f[1].isEmpty() ? Math.max(0, Math.min(6, parseInt(f[1]))) : 0;
		radioKind = f.length > 2 ? f[2] : "";
		radioText = f.length > 3 ? f[3] : "";
		hint = f.length > 4 && !f[4].isEmpty() ? java.util.Arrays.copyOfRange(f, 4, f.length) : new String[0];
		String h = String.join("\n", hint);
		if (!h.equals(toastText)) {
			toastText = h;
			if (!h.isEmpty()) {
				try {
					Minecraft mc = Minecraft.getInstance();
					mc.gui.toastManager().addToast(new HintToast(mc.font, hint, h));
				} catch (Throwable t) {
					System.out.println("[smp] voice hint: " + t);
				}
			}
		}
	}

	private static int parseInt(final String s) {
		try {
			return Integer.parseInt(s);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/** Joins the HUD fingerprint: a change of what we show rebuilds the HUD (it's cached between changes). */
	static long hash() {
		boolean chat = Minecraft.getInstance().gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen;
		return (last.hashCode() * 0x9E3779B97F4A7C15L) ^ (chat && !last.isEmpty() ? 0x5DEECE66DL : 0L);
	}

	/** Hud.webHudLate. Never "moving": everything here changes only when the string does (it's in the fingerprint). */
	static boolean draw(final GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || last.isEmpty() || mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen) {
			drawn = "{}";
			return false;
		}
		int w = g.guiWidth(), h = g.guiHeight();
		int right = w / 2 - 91 - leftOfHotbar(mc) - 3;              // the free strip left of the hotbar
		int iy = h - MARGIN - ICON;
		StringBuilder d = new StringBuilder(160).append("{\"kind\":\"").append(kind).append("\",\"level\":").append(level);
		if (!kind.isEmpty()) {
			icon(g, MARGIN, iy, kind, level);
			d.append(",\"icon\":[").append(MARGIN).append(',').append(iy).append(',').append(ICON).append(']');
		}
		Font font = mc.font;
		if (!radioText.isEmpty() && right - LABEL_X > 24) {
			int bar = "tx".equals(radioKind) ? BLOOD : "carried".equals(radioKind) ? IRON : GLOW;
			int color = "carried".equals(radioKind) ? 0xFFB4BABE : TEXT;
			List<String> lines = labelLines(font, radioText, right - LABEL_X - 6);
			int tw = 0;
			for (String l : lines) {
				tw = Math.max(tw, font.width(l));
			}
			// one line: centred on the badge; two: the box grows up from the badge's bottom (under the chat's lowest line)
			int top = lines.size() == 1 ? iy + (ICON - 8) / 2 - 2 : iy + ICON - lines.size() * 10 - 2, bottom = top + lines.size() * 10 + 2;
			g.fill(LABEL_X, top, LABEL_X + tw + 6, bottom, BACKDROP);
			g.fill(LABEL_X, top, LABEL_X + 1, bottom, bar);
			for (int i = 0; i < lines.size(); i++) {
				g.text(font, lines.get(i), LABEL_X + 4, top + 2 + i * 10, color, false);
			}
			d.append(",\"label\":").append(SmpHud.json(String.join(" | ", lines))).append(",\"labelLines\":").append(lines.size())
				.append(",\"labelBox\":[").append(LABEL_X).append(',').append(top).append(',').append(LABEL_X + tw + 6).append(',')
				.append(bottom).append(']');
		}
		drawn = d.append(",\"hint\":").append(SmpHud.json(toastText)).append(",\"gui\":[").append(w).append(',').append(h)
			.append("]}").toString();
		return false;
	}

	/** What vanilla may draw just left of the hotbar: the offhand slot (main hand right) or the attack indicator. */
	private static int leftOfHotbar(final Minecraft mc) {
		boolean offLeft = mc.player.getMainArm() == net.minecraft.world.entity.HumanoidArm.RIGHT;
		boolean offhand = offLeft && !mc.player.getOffhandItem().isEmpty();
		boolean indicator = !offLeft && mc.options.attackIndicator().get() == net.minecraft.client.AttackIndicatorStatus.HOTBAR;
		return offhand || indicator ? 29 : 0;
	}

	/** The radio label on one line, or on two split at a " | " (the strip beside the badge is narrow at big GUI scales),
	 *  the last one cut with an ellipsis if it still doesn't fit. */
	static List<String> labelLines(final Font font, final String text, final int width) {
		if (font.width(text) <= width) {
			return List.of(text);
		}
		String[] parts = text.split(" \\| ");
		StringBuilder first = new StringBuilder(parts[0]);
		int i = 1;
		while (i < parts.length && font.width(first + " | " + parts[i]) <= width) {
			first.append(" | ").append(parts[i++]);
		}
		if (i >= parts.length) {
			return List.of(fit(font, first.toString(), width));
		}
		return List.of(fit(font, first.toString(), width), fit(font, String.join(" | ", java.util.Arrays.copyOfRange(parts, i, parts.length)), width));
	}

	/** The one-time voice hint and the "browser blocked the microphone" notice: a vanilla tutorial-style toast with our
	 *  pixel mic (it shows as long as smp-voice.js keeps the hint up, ~9 s). Toasts sit in their own column (below the
	 *  minimap), so the hint never lands on chat lines. */
	static final class HintToast implements net.minecraft.client.gui.components.toasts.Toast {
		private static final net.minecraft.resources.Identifier BG = net.minecraft.resources.Identifier.withDefaultNamespace("toast/tutorial");
		private final List<FormattedCharSequence> lines = new java.util.ArrayList<>();
		private final int titleLines;
		private final String text;
		private final boolean blocked;
		private Visibility visibility = Visibility.SHOW;

		HintToast(final Font font, final String[] parts, final String text) {
			this.text = text;
			this.blocked = text.contains("blocked");
			this.lines.addAll(font.split(Component.literal(parts[0]), width() - 36));
			this.titleLines = this.lines.size();
			for (int i = 1; i < parts.length; i++) {
				this.lines.addAll(font.split(Component.literal(parts[i]), width() - 36));
			}
		}

		@Override
		public Visibility getWantedVisibility() {
			return this.visibility;
		}

		@Override
		public void update(final net.minecraft.client.gui.components.toasts.ToastManager manager, final long fullyVisibleForMs) {
			if (!this.text.equals(toastText) || fullyVisibleForMs > 15000) {
				this.visibility = Visibility.HIDE;
			}
		}

		@Override
		public int height() {
			return 7 + Math.max(20, this.lines.size() * 11) + 3;
		}

		@Override
		public void extractRenderState(final GuiGraphicsExtractor g, final Font font, final long fullyVisibleForMs) {
			int h = height();
			g.blitSprite(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, BG, 0, 0, width(), h);
			icon(g, 7, (h - ICON) / 2, this.blocked ? "muted" : "plain", 0);
			int y = 7 + (Math.max(20, this.lines.size() * 11) - this.lines.size() * 11) / 2;
			for (int i = 0; i < this.lines.size(); i++) {
				g.text(font, this.lines.get(i), 30, y + i * 11, i < this.titleLines ? 0xFF500050 : 0xFF000000, false);
			}
		}
	}

	/** Text cut to fit, with an ellipsis. */
	private static String fit(final Font font, final String s, final int width) {
		if (font.width(s) <= width) {
			return s;
		}
		return font.plainSubstrByWidth(s, Math.max(0, width - font.width("…"))) + "…";
	}

	/** One badge: the shape, then (not talking) the strike across it, each with its own black outline. */
	static void icon(final GuiGraphicsExtractor g, final int x, final int y, final String kind, final int level) {
		boolean deaf = "deafened".equals(kind);
		layer(g, x, y, deaf ? G_HEADSET : G_MIC, "talking".equals(kind) ? Math.max(1, level) : 0, false);
		if (!"talking".equals(kind) && !"plain".equals(kind)) {
			layer(g, x, y, G_STRIKE, 0, "nomic".equals(kind) || "off".equals(kind));
		}
	}

	/** Draws a grid at GUI (x, y), one character per GUI pixel, with the computed 1-px black outline (for other HUD
	 *  pieces in the same style, e.g. marks over heads). Grids up to 16x16 (the outline needs a free border pixel). */
	public static void drawGrid(final GuiGraphicsExtractor g, final int x, final int y, final char[][] px) {
		layer(g, x, y, px, 0, false);
	}

	/** lit = capsule rows lit from the bottom (the voice level, 1..6); grey = a grey strike instead of red. */
	private static void layer(final GuiGraphicsExtractor g, final int x, final int y, final char[][] px, final int lit, final boolean grey) {
		for (int r = 0; r < ICON; r++) {                       // shape + outline, in runs of one colour
			int c = 0;
			while (c < ICON) {
				int col = color(px, r, c, lit, grey);
				if (col == 0) {
					c++;
					continue;
				}
				int c0 = c;
				while (c + 1 < ICON && color(px, r, c + 1, lit, grey) == col) {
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

	private static int color(final char[][] px, final int r, final int c, final int lit, final boolean grey) {
		if (!on(px, r, c)) {                                     // the outline: empty, next to a shape pixel
			return on(px, r - 1, c) || on(px, r + 1, c) || on(px, r, c - 1) || on(px, r, c + 1) ? 0xFF000000 : 0;
		}
		char k = px[r][c];
		if ((k == 'D' || k == 'H') && lit > 0 && r >= 9 - lit) {   // capsule rows 3..8 light up from the bottom
			return k == 'H' ? GLOW : (c == 9 ? GLOW_DARK : GLOW);
		}
		if (grey && (k == 'R' || k == 'S')) {
			return k == 'R' ? 0xFFB4BABE : 0xFF7E868B;
		}
		return pal(k);
	}

	static int pal(final char k) {
		return switch (k) {
			case 'W' -> 0xFFF2F2F2;
			case 'L' -> 0xFFB9BDC2;
			case 'D' -> 0xFF474B51;
			case 'H' -> 0xFF676D75;
			case 'R' -> 0xFFE0463F;
			case 'S' -> 0xFFA8302B;
			default -> 0;
		};
	}

	/** Tests: what's on the HUD now (window.__smpVoice.debug().hud), sent when it changes. */
	static void publish(final Minecraft mc) {
		boolean hidden = mc.gui.hud.isHidden();
		boolean chat = mc.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen;
		String s = "{\"hidden\":" + hidden + ",\"chat\":" + chat + ",\"scale\":" + (int) mc.getWindow().getGuiScale()
			+ ",\"drawn\":" + drawn + "}";
		if (!s.equals(published)) {
			published = s;
			hudState(s);
		}
	}

	@JSBody(params = "s", script = "if (window.__smpVoice && window.__smpVoice.hud) { window.__smpVoice.hud(s); }")
	private static native void hudState(String s);
}
