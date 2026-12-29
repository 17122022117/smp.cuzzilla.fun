// SMP: the strip of items that rolls by when you open a lucky block (owner 2026-12-26). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.DataInputStream;
import java.io.IOException;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import org.teavm.jso.JSBody;

/**
 * The lucky block reel, client half (smp-polish LuckyReelNet has the messages, core/LuckyReel the numbers and why they are
 * what they are). The server has rolled and written the result down before the first message; this only shows it, and asks
 * for the end early when the player skips.
 * <p>
 * The strip is a HUD piece above the crosshair: nothing is frozen, no key but the skip key is taken, and screens cover it
 * like the hotbar. It stands still a moment (the unlock sound), then moves by the clock, not by frames:
 * {@code left = way × (1 − t)^power}, one tick per item that passes the marker. Then it rests until the server's RESULT, which turns it into the card with what it was.
 */
public final class SmpReel {
	private SmpReel() {
	}

	private static final int FADE_MS = 350, FLASH_MS = 260, GIVE_UP_MS = 15000;
	/** Tier order of the server's core/LuckyTable: trap, common, uncommon, rare, epic, jackpot (docs/BRANDING.md). */
	private static final int TRAP_TIER = 0, EPIC_TIER = 4, GOLD_TIER = 5;
	private static final int[] RARITY = {0xC0504D, 0xB0C3D9, 0x4B69FF, 0x8847FF, 0xD32CE6, 0xFFD700};

	/** Gold on the strip: one emblem, whatever it is; what it is comes with the reveal. Our own drawing. */
	private static final char[][] GOLD = SmpHudKit.grid(new String[] {
		"................",
		".......yy.......",
		".......yy.......",
		"......yWWy......",
		"......yWWy......",
		".yyyyyyWWyyyyyy.",
		".oyWWWWWWWWWWyo.",
		"..oyyWWWWWWyyo..",
		"...oyyWWWWyyo...",
		"....yyWWWWyy....",
		"....yyWyyWyy....",
		"...oyyyooyyyo...",
		"...yyyo..oyyy...",
		"...yo......oy...",
		"................",
		"................"});

	private record Tile(int tier, ItemStack item) {
	}

	static KeyMapping keySkip;
	/** SMP Settings: the strip, or the block opens as it always did. */
	static boolean on = true;
	static long version;

	private static Tile[] tiles;
	private static int show, start, land, ticked;
	private static double ms, rest, power, slack;
	private static long startedAt, revealAt;
	private static Tile result;
	private static String tierName = "", name = "";
	private static boolean asked;
	private static boolean pendingReveal;
	// tests: every frame's position and every tick, for the curve (local pages only)
	private static StringBuilder frames, ticks;
	private static int[] box = {0, 0, 0, 0};
	private static String sentBox = "";

	private static long now() {
		return System.nanoTime() / 1_000_000L;
	}

	/** A strip or its card is on screen. */
	static boolean showing() {
		return tiles != null;
	}

	/** Rolling, or waiting for the result: there is something to skip. */
	static boolean rolling() {
		return tiles != null && revealAt == 0;
	}

	// ------------------------------------------------------------------ the server's side of it

	/** After every FEATURES and every change of the setting: does this player get strips? */
	static void tellServer() {
		if (SmpQolNet.has(SmpQolNet.F_REEL)) {
			SmpQolNet.send(11, o -> {
				o.writeByte(1);
				o.writeByte(on ? 1 : 0);
			});
		}
	}

	static void reset() {
		tiles = null;
		result = null;
		revealAt = 0;
		pendingReveal = false;
		version++;
	}

	static void received(final DataInputStream in) throws IOException {
		int op = in.readByte(), id = in.readInt();
		if (op == 0) {
			int time = in.readInt(), count = in.readUnsignedByte(), from = in.readUnsignedByte(), to = in.readUnsignedByte(), still = in.readUnsignedShort();
			double s = in.readUnsignedShort() / 1000.0, p = in.readUnsignedShort() / 100.0;
			if (count > 100 || to >= count || from >= to || time < 100 || p < 1) {
				return;
			}
			Tile[] t = new Tile[count];
			read(in, t, 0);
			reset();
			tiles = t;
			show = id;
			ms = time;
			rest = still;
			start = from;
			land = to;
			slack = s;
			power = p;
			ticked = from;
			asked = false;
			startedAt = now();
			Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.VAULT_INSERT_ITEM, 1.3f, 0.8f));   // the key in the lock
			if (SmpQolNet.localPage()) {
				frames = new StringBuilder();
				ticks = new StringBuilder();
			}
		} else if (tiles == null || id != show) {
			return;
		} else if (op == 1) {
			read(in, tiles, in.readUnsignedByte());
		} else if (op == 2) {
			result = readTile(in);
			tierName = in.readUTF();
			name = in.readUTF();
			if (tiles[land] == null) {
				tiles[land] = result;
			}
			pendingReveal = true;
		}
		version++;
	}

	private static void read(final DataInputStream in, final Tile[] into, final int from) throws IOException {
		int n = in.readUnsignedByte();
		for (int i = 0; i < n; i++) {
			Tile t = readTile(in);
			if (from + i < into.length) {
				into[from + i] = t;
			}
		}
	}

	private static Tile readTile(final DataInputStream in) throws IOException {
		int tier = Math.max(0, Math.min(RARITY.length - 1, in.readByte()));
		String id = in.readUTF(), model = in.readUTF();
		boolean shimmers = in.readByte() == 1;
		if (id.isEmpty()) {
			return new Tile(tier, null);
		}
		ItemStack s = new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(id)));
		if (!model.isEmpty()) {
			s.set(DataComponents.ITEM_MODEL, Identifier.parse(model));
		}
		if (shimmers) {
			s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		}
		return new Tile(tier, s);
	}

	// ------------------------------------------------------------------ every frame

	/** Key, tap or controller button: ask for the result now; on the card: away with it. */
	static void skip() {
		if (revealAt != 0) {
			revealAt = Math.min(revealAt, now() - holdMs());
		} else if (tiles != null && !asked) {
			asked = SmpQolNet.send(11, o -> {
				o.writeByte(0);
				o.writeInt(show);
			});
		}
	}

	/** How long the card stays: gold is a moment (review 2026-12-27), the rest makes room again. */
	private static int holdMs() {
		return result.tier == GOLD_TIER ? 4600 : result.tier == EPIC_TIER ? 3400 : 2600;
	}

	/** What the marker points at after {@code t} ms of rolling (before 0 it stands still), in items from the left end (core/LuckyReel.position). */
	private static double position(final double t) {
		double from = start + 0.5, to = land + slack;
		return to - (to - from) * Math.pow(1 - Math.max(0, Math.min(1, t / ms)), power);
	}

	/** Every frame (SmpHud.frame): the ticks, the end, the skip key. */
	static void frame(final Minecraft mc) {
		boolean pressed = false;
		while (keySkip != null && mc.gui.screen() == null && keySkip.consumeClick()) {
			pressed = true;
		}
		if (tiles == null) {
			publishBox("");
			return;
		}
		if (pressed) {
			skip();
		}
		long now = now(), t = now - startedAt - (long) rest;
		if (revealAt == 0) {
			double pos = position(t);
			boolean tick = false;
			while (ticked < land && pos >= ticked + 1) {          // one per item; two items in one slow frame sound as one
				ticked++;
				tick = true;
				if (ticks != null) {
					ticks.append(ticks.length() > 0 ? "," : "").append('[').append(t).append(',').append(ticked).append(']');
				}
			}
			if (tick) {
				mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_HAT.value(), 1.5f, 0.55f));
			}
			if (frames != null) {
				frames.append(frames.length() > 0 ? "," : "").append('[').append(t).append(',').append(Math.round(pos * 10000) / 10000.0).append(']');
			}
			// the result a moment early (the net's jitter): the strip still comes to rest first, unless it was skipped
			if (pendingReveal && (asked || t >= ms || ms - t > 400)) {
				revealAt = now;
				version++;
				if (frames != null) {
					publishLog("{\"show\":" + show + ",\"ms\":" + (int) ms + ",\"rest\":" + (int) rest + ",\"start\":" + start + ",\"land\":" + land + ",\"slack\":" + slack
						+ ",\"power\":" + power + ",\"skipped\":" + asked + ",\"revealed\":" + t + ",\"frames\":[" + frames + "],\"ticks\":[" + ticks + "]}");
				}
			} else if (t > ms + GIVE_UP_MS) {                     // the server never said: it is owed and will come
				reset();
			}
		} else if (now - revealAt > holdMs() + FADE_MS) {
			reset();
		}
	}

	// ------------------------------------------------------------------ drawing

	/** Sizes for this screen, in GUI px. {@code cap}: the caption's scale, {@code mark}: the marker's width. */
	private record Layout(int cx, int y, int tileW, int tileH, int gap, int half, float icon, float cap, float mark) {
		int pitch() {
			return this.tileW + this.gap;
		}
	}

	/**
	 * A strip above the crosshair, five items wide where there is room. Phones count in the glass's own px: tiles 70 high
	 * lying down, three across standing up, and words a thumb's distance away can read.
	 */
	private static Layout layout(final int w, final int h) {
		int bar = SmpTouch.topBar(w);
		double css = bar < 0 ? 0 : SmpTouch.cssPerGui();             // 0 = no touch controls
		int tileH;
		if (css > 0) {
			tileH = (int) Math.round(w < h ? (w - 8) / 3.1 * 3 / 4 : 70 / css);
			tileH = Math.max(30, Math.min(tileH, h * 22 / 100));
		} else {
			tileH = Math.max(30, Math.min(54, Math.min(h * 22 / 100, w * 21 / 100)));
		}
		int tileW = tileH * 4 / 3, gap = Math.max(2, tileH / 13);
		int half = Math.min((tileW + gap) * 5 / 2, w / 2 - 3);
		float cap = css > 0 ? (float) Math.max(1, Math.min(2, 14 / (8 * css))) : 1;
		double gs = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale());
		float mark = (float) (css > 0 ? 2.5 / css : Math.max(2, Math.round(gs * 1.34)) / gs);
		int top = Math.max(20, bar < 0 ? 0 : bar % 10000 + 6);
		// the crosshair stays free: the caption under the strip ends 14 px above it
		int y = Math.max(4, Math.min(Math.max(top, h * 13 / 100), h / 2 - 14 - 4 - Math.round(8 * cap) - tileH));
		float icon = (float) (Math.floor(tileH * 0.62 / 16 * gs) / gs);   // whole screen px, or the items' own pixels get uneven
		return new Layout(w / 2, y, tileW, tileH, gap, half, Math.max(1, icon), cap, mark);
	}

	/** True while it moves (SmpHud.draw). */
	static boolean draw(final GuiGraphicsExtractor g) {
		if (tiles == null) {
			return away > 0 && SmpHud.minimap;
		}
		Layout l = layout(g.guiWidth(), g.guiHeight());
		if (revealAt == 0) {
			strip(g, l, position(now() - startedAt - rest));
		} else {
			card(g, l, now() - revealAt);
		}
		return true;
	}

	private static double away;
	private static long awayAt;

	/** The minimap makes room while the strip needs its corner: 0 = in its place, 1 = off the screen's side. */
	static double mapAway(final int guiW, final int mapLeft, final int mapBottom) {
		long now = now();
		double step = Math.min(50, now - awayAt) / 200.0;
		awayAt = now;
		Layout l = tiles != null && revealAt == 0 ? layout(guiW, Minecraft.getInstance().getWindow().getGuiScaledHeight()) : null;
		boolean room = l == null || l.cx + l.half < mapLeft - 2 || l.y - 4 > mapBottom;
		away = Math.max(0, Math.min(1, away + (room ? -step : step)));
		return away * away * (3 - 2 * away);
	}

	private static int argb(final double alpha, final int rgb) {
		return (int) (255 * Math.max(0, Math.min(1, alpha))) << 24 | rgb & 0xFFFFFF;
	}

	/** A rectangle with fractions of a px. */
	private static void rect(final GuiGraphicsExtractor g, final float x, final float y, final float w, final float h, final int col) {
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(w, h);
		g.fill(0, 0, 1, 1, col);
		g.pose().popMatrix();
	}

	private static void centered(final GuiGraphicsExtractor g, final String s, final int cx, final int y, final float scale, final int col) {
		g.pose().pushMatrix();
		g.pose().translate(cx, y);
		g.pose().scale(scale, scale);
		SmpHudKit.text(g, s, -Minecraft.getInstance().font.width(s) / 2, 0, col);
		g.pose().popMatrix();
	}

	private static final float SMALL = 0.88f;
	private static final int FEATHER = 8, SLICES = 4;

	private static void strip(final GuiGraphicsExtractor g, final Layout l, final double pos) {
		int x0 = l.cx - l.half, x1 = l.cx + l.half, y1 = l.y + l.tileH, lens = Math.min(l.pitch(), l.half - FEATHER);
		double in = Math.min(1, (now() - startedAt) / 180.0);
		g.fill(x0, l.y - 2, x1, y1 + 2, argb(0.94 * in, SmpHudKit.VOID));
		// a glass over the middle: full size and bright there, a little smaller and dim outside, from one to the other over 8 px
		row(g, l, pos, SMALL, x0, l.cx - lens, 1);
		row(g, l, pos, SMALL, l.cx + lens, x1, 1);
		int step = FEATHER / SLICES, inner = lens - FEATHER;
		for (int k = 0; k < SLICES; k++) {
			float out = (k + 0.5f) / SLICES, scale = 1 - (1 - SMALL) * out;
			row(g, l, pos, scale, l.cx + inner + k * step, l.cx + inner + (k + 1) * step, out);
			row(g, l, pos, scale, l.cx - inner - (k + 1) * step, l.cx - inner - k * step, out);
		}
		row(g, l, pos, 1f, l.cx - inner, l.cx + inner, 0);
		// the ends run out into the dark
		int fade = Math.max(8, l.half / 4);
		for (int i = 0; i < fade; i += 2) {
			int c = argb(0.92 * (1 - i / (double) fade), SmpHudKit.VOID);
			g.fill(x0 + i, l.y - 2, x0 + i + 2, y1 + 2, c);
			g.fill(x1 - i - 2, l.y - 2, x1 - i, y1 + 2, c);
		}
		// the marker
		rect(g, l.cx - l.mark / 2 - 1, l.y - 4, l.mark + 2, l.tileH + 8, 0x70000000);
		rect(g, l.cx - l.mark / 2, l.y - 4, l.mark, l.tileH + 8, SmpHudKit.GLOW);
		String s = asked ? "…" : SmpTouch.topBar(g.guiWidth()) >= 0 ? "tap to skip" : SmpGamepad.inUse() ? "d-pad down · skip"
			: SmpHud.keyName(keySkip).toLowerCase(java.util.Locale.ROOT) + " · skip";
		int tw = Math.round(Minecraft.getInstance().font.width(s) * l.cap / 2) + 4;
		g.fill(l.cx - tw, y1 + 4, l.cx + tw, y1 + 8 + Math.round(8 * l.cap), argb(0.6 * in, SmpHudKit.VOID));   // readable against a bright sky
		centered(g, s, l.cx, y1 + 6, l.cap, SmpHudKit.TEXT);
		where(g, x0, l.y - 4, x1, y1 + 8 + Math.round(8 * l.cap));
	}

	/** The tiles of one part of the strip, cut to x0..x1. The marker points at the same spot of the same tile in all of them. */
	private static void row(final GuiGraphicsExtractor g, final Layout l, final double pos, final float scale, final int x0, final int x1, final float dim) {
		if (x1 <= x0) {
			return;
		}
		g.enableScissor(x0, l.y - 3, x1, l.y + l.tileH + 3);
		double pitch = l.pitch() * scale;
		int first = Math.max(0, (int) Math.floor(pos - (l.cx - x0) / pitch)), last = Math.min(tiles.length - 1, (int) Math.floor(pos + (x1 - l.cx) / pitch));
		for (int i = first; i <= last; i++) {
			g.pose().pushMatrix();
			g.pose().translate((float) (l.cx - (pos - i) * pitch), l.y + l.tileH * (1 - scale) / 2);
			g.pose().scale(scale, scale);
			g.pose().translate(l.gap / 2F, 0);
			tile(g, l, tiles[i], dim);
			g.pose().popMatrix();
		}
		g.disableScissor();
	}

	/** A plate (light in the middle, or coal and discs sink in), its rarity colour rising from the bottom, the item, the bar. */
	private static void tile(final GuiGraphicsExtractor g, final Layout l, final Tile t, final float dim) {
		int w = l.tileW, h = l.tileH, rgb = t == null ? 0x474B51 : RARITY[t.tier];
		boolean trap = t != null && t.tier == TRAP_TIER;
		int bar = trap ? Math.max(4, h / 9) : Math.max(2, h / 16);
		g.fillGradient(0, 0, w, h * 45 / 100, 0xFF50565E, 0xFF858D97);
		g.fillGradient(0, h * 45 / 100, w, h, 0xFF858D97, 0xFF33373D);
		g.fillGradient(0, h * 50 / 100, w, h - bar, argb(0, rgb), argb(0.6, rgb));
		if (t != null) {
			picture(g, t, w / 2F, (h - bar) / 2F, l.icon);
		}
		if (trap) {
			hazard(g, 0, h - bar, w, bar);
		} else {
			g.fill(0, h - bar, w, h, 0xFF000000 | rgb);
		}
		if (dim > 0) {
			g.fill(0, 0, w, h, argb(0.55 * dim, 0x050607));
		}
	}

	/** Hazard tape in our blood red: red alone would mean the best there is to anyone who knows cases. */
	private static void hazard(final GuiGraphicsExtractor g, final int x, final int y, final int w, final int h) {
		g.fill(x, y, x + w, y + h, 0xFF000000 | RARITY[TRAP_TIER]);
		int band = Math.max(3, h);
		for (int r = 0; r < h; r++) {
			for (int c = -r; c < w; c += 2 * band) {
				int a = Math.max(0, c), b = Math.min(w, c + band);
				if (b > a) {
					g.fill(x + a, y + h - 1 - r, x + b, y + h - r, 0xFF1A0D0D);
				}
			}
		}
	}

	private static void picture(final GuiGraphicsExtractor g, final Tile t, final float cx, final float cy, final float scale) {
		g.pose().pushMatrix();
		g.pose().translate(cx, cy);
		g.pose().scale(scale, scale);
		g.pose().translate(-8, -8);
		if (t.item == null) {
			SmpHudKit.drawGrid(g, 0, 0, GOLD, (k, r, c) -> k == 'y' ? 0xFFFFD700 : k == 'o' ? 0xFFB07D12 : k == 'W' ? 0xFFFFF3B0 : 0);
		} else {
			g.item(t.item, 0, 0);
		}
		g.pose().popMatrix();
	}

	/** A soft light behind the item, or dark things (netherite, coal) sink into the card. */
	private static void glow(final GuiGraphicsExtractor g, final int cx, final int cy, final int radius, final int rgb, final double alpha) {
		for (int k = 6; k >= 1; k--) {
			int rad = radius * k / 6;
			for (int dy = -rad; dy < rad; dy += 2) {
				int half = (int) Math.sqrt(rad * rad - (dy + 1) * (dy + 1));
				g.fill(cx - half, cy + dy, cx + half, cy + dy + 2, argb(alpha / 6, rgb));
			}
		}
	}

	/** Twelve rays out of the middle, turning slowly. */
	private static void rays(final GuiGraphicsExtractor g, final int cx, final int cy, final int length, final double turn, final int rgb, final double alpha) {
		for (int i = 0; i < 12; i++) {
			g.pose().pushMatrix();
			g.pose().translate(cx, cy);
			g.pose().rotate((float) (turn + i * Math.PI / 6));
			for (int a = 14; a < length; a += 2) {                   // wider and fainter going out, in steps too small to see
				float half = a * (i % 2 == 0 ? 0.11F : 0.06F);
				rect(g, -half, a, 2 * half, 2, argb(alpha * (1 - a / (double) length), rgb));
			}
			g.pose().popMatrix();
		}
	}

	/** The reveal: the strip is gone, what it was stands there in its colour. Gold is a moment, epic half of one. */
	private static void card(final GuiGraphicsExtractor g, final Layout l, final long t) {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.client.gui.Font f = mc.font;
		boolean gold = result.tier == GOLD_TIER, epic = result.tier == EPIC_TIER, trap = result.tier == TRAP_TIER;
		// the game's own accessibility settings: Hide Lightning Flashes = no flashes, Distortion Effects = less shake and turning
		boolean flashes = !mc.options.hideLightningFlash().get();
		double motion = mc.options.screenEffectScale().get();
		int rgb = RARITY[result.tier], hold = holdMs();
		double out = t <= hold ? 1 : 1 - (t - hold) / (double) FADE_MS;
		int iconPx = 48, w = Math.max(150, Math.max(f.width(name), f.width(tierName)) + 24), h = iconPx + 30;
		float want = (gold ? 1.5f : epic ? 1.2f : 1f) * Math.max(1, l.cap);
		float s = Math.min(want, Math.min((g.guiWidth() - 6) / (float) w, (g.guiHeight() / 2 - 8 - 2) / (float) h));
		int top = Math.max(2, Math.min(l.y, (int) (g.guiHeight() / 2 - 8 - h * s)));
		if (gold && flashes && t < 420) {                             // across the whole screen, once
			int a = argb(0.55 * Math.pow(1 - t / 420.0, 2), rgb), mid = top + (int) (h * s / 2);
			g.fillGradient(0, 0, g.guiWidth(), mid, argb(0, rgb), a);
			g.fillGradient(0, mid, g.guiWidth(), Math.min(g.guiHeight(), 2 * mid), a, argb(0, rgb));
		}
		double shake = trap && t < 340 ? 3 * motion * (1 - t / 340.0) * Math.sin(t * 0.075) : 0;
		g.pose().pushMatrix();
		g.pose().translate((float) (l.cx + shake), top);
		g.pose().scale(s, s);
		int x0 = -w / 2, x1 = x0 + w, cy = 27 + iconPx / 2;
		if (out < 0.999) {                                           // fading: the ground alone, thinning out
			g.fill(x0 + 1, 0, x1 - 1, h, argb(0.86 * out, SmpHudKit.VOID));
			g.fill(x0 + 6, 25, x1 - 6, 26, argb(out, rgb));
			g.pose().popMatrix();
			return;
		}
		SmpHudKit.panel(g, x0, 0, x1, h);
		g.fillGradient(x0 + 2, 26, x1 - 2, h - 2, argb(0, rgb), argb(trap ? 0.3 : 0.4, rgb));
		if (gold || epic) {
			g.enableScissor(x0 + 2, 27, x1 - 2, h - 2);              // (the scissor follows the pose)
			rays(g, 0, cy, w * 2 / 3, t * 0.00035 * motion, gold ? 0xFFE680 : 0xF0A0FF, (gold ? 0.5 : 0.28) * Math.min(1, t / 400.0));
			g.disableScissor();
		}
		glow(g, 0, cy, 24, gold ? 0xFFF3B0 : trap ? 0xC9CDD2 : 0xDDE6F0, gold ? 0.8 : trap ? 0.4 : 0.5);
		if (gold || epic) {                                          // the border breathes in its colour
			double pulse = 0.55 + 0.45 * Math.sin(t * 2 * Math.PI / 900);
			for (int k = 0; k < (gold ? 3 : 2); k++) {
				g.outline(x0 - k, -k, w + 2 * k, h + 2 * k, argb((gold ? 1 : 0.7) * (k == 0 ? 1 : pulse / k), rgb));
			}
		}
		SmpHudKit.text(g, tierName, -f.width(tierName) / 2, 5, 0xFF000000 | rgb);
		SmpHudKit.text(g, name, -f.width(name) / 2, 15, SmpHudKit.TEXT);
		int line = (int) ((w - 12) / 2 * Math.min(1, t / 160.0));      // the line under the name grows out of the middle
		if (trap) {
			hazard(g, -line, 25, 2 * line, 3);
		} else {
			g.fill(-line, 25, line, 26, 0xFF000000 | rgb);
		}
		picture(g, result, 0, cy + 1, 2.5F * (float) (1 + (gold ? 0.5 : 0.3) * Math.pow(1 - Math.min(1, t / 240.0), 2)));
		if (trap) {                                                   // the colour drains out of it
			g.fill(x0 + 1, 0, x1 - 1, h, argb(flashes && t < 420 ? 0.8 * (1 - t / 420.0) : 0, 0x9A9D9F));
		} else if (flashes && t < FLASH_MS) {
			g.fill(x0 + 1, 0, x1 - 1, h, argb(0.7 * (1 - t / (double) FLASH_MS), rgb));
		}
		g.pose().popMatrix();
		where(g, l.cx - (int) (w * s / 2), top, l.cx + (int) (w * s / 2), top + (int) (h * s));
	}

	// ------------------------------------------------------------------ touch: a tap on it skips (client/smp-touch.js)

	/** Its place on screen while it runs (left, top, right, bottom; strip or card), or null: SmpActionBar keeps off it. */
	static int[] standing() {
		return tiles == null ? null : box;
	}

	/** Where it is, for the page's fingers: parts of the screen in per mille, "x0,y0,x1,y1" ("" = nothing there). */
	private static void where(final GuiGraphicsExtractor g, final int x0, final int y0, final int x1, final int y1) {
		box = new int[] {x0, y0, x1, y1};
		int w = g.guiWidth(), h = g.guiHeight();
		publishBox(x0 * 1000 / w + "," + y0 * 1000 / h + "," + x1 * 1000 / w + "," + y1 * 1000 / h);
	}

	private static void publishBox(final String s) {
		if (!s.equals(sentBox)) {
			sentBox = s;
			boxState(s);
		}
	}

	@JSBody(params = "s", script = "window.__smpReelBox = s;")
	private static native void boxState(String s);

	@JSBody(params = "s", script = "window.__smpReelLog = s;")
	private static native void publishLog(String s);

	/** Test probe. */
	static String state() {
		return "{\"on\":" + on + ",\"phase\":\"" + (tiles == null ? "none" : revealAt == 0 ? "strip" : "card") + "\",\"show\":" + show
			+ ",\"asked\":" + asked + ",\"known\":" + (tiles != null && tiles[land] != null) + ",\"tier\":" + SmpHud.json(tierName) + ",\"name\":" + SmpHud.json(name)
			+ ",\"mapAway\":" + away + ",\"box\":[" + box[0] + "," + box[1] + "," + box[2] + "," + box[3] + "]}";
	}
}
