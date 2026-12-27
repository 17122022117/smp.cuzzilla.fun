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
 * like the hotbar. It moves by the clock, not by frames: {@code left = way × (1 − t)^power}, one tick per item that
 * passes the marker. Then it rests until the server's RESULT, which turns it into the card with what it was.
 */
public final class SmpReel {
	private SmpReel() {
	}

	private static final int CARD_MS = 2600, FADE_MS = 350, FLASH_MS = 260, GIVE_UP_MS = 15000;
	/** Tier order of the server's core/LuckyTable: trap, common, uncommon, rare, epic, jackpot (docs/BRANDING.md). */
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
	private static double ms, power, slack;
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
			int time = in.readInt(), count = in.readUnsignedByte(), from = in.readUnsignedByte(), to = in.readUnsignedByte();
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
			start = from;
			land = to;
			slack = s;
			power = p;
			ticked = from;
			asked = false;
			startedAt = now();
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
			revealAt = Math.min(revealAt, now() - CARD_MS);
		} else if (tiles != null && !asked) {
			asked = SmpQolNet.send(11, o -> {
				o.writeByte(0);
				o.writeInt(show);
			});
		}
	}

	/** What the marker points at after {@code t} ms, in items from the left end (core/LuckyReel.position). */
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
		long now = now(), t = now - startedAt;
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
					publishLog("{\"show\":" + show + ",\"ms\":" + (int) ms + ",\"start\":" + start + ",\"land\":" + land + ",\"slack\":" + slack
						+ ",\"power\":" + power + ",\"skipped\":" + asked + ",\"revealed\":" + t + ",\"frames\":[" + frames + "],\"ticks\":[" + ticks + "]}");
				}
			} else if (t > ms + GIVE_UP_MS) {                     // the server never said: it is owed and will come
				reset();
			}
		} else if (now - revealAt > CARD_MS + FADE_MS) {
			reset();
		}
	}

	// ------------------------------------------------------------------ drawing

	/** Sizes for this screen: a strip above the crosshair, five items wide where there is room, three on a narrow phone. */
	private record Layout(int cx, int y, int tileW, int tileH, int gap, int half, int icon) {
		int pitch() {
			return this.tileW + this.gap;
		}
	}

	private static Layout layout(final int w, final int h) {
		int tileH = Math.max(30, Math.min(54, Math.min(h * 22 / 100, w * 21 / 100)));
		int tileW = tileH * 4 / 3, gap = Math.max(2, tileH / 13);
		int half = Math.min((tileW + gap) * 5 / 2, w / 2 - 3);
		int bar = SmpTouch.topBar(w);
		int top = Math.max(20, bar < 0 ? 0 : bar % 10000 + 6);
		// the crosshair stays free: the caption under the strip ends 14 px above it
		int y = Math.max(4, Math.min(Math.max(top, h * 13 / 100), h / 2 - 14 - 12 - tileH));
		return new Layout(w / 2, y, tileW, tileH, gap, half, tileH >= 40 ? 2 : 1);
	}

	/** True while it moves (SmpHud.draw). */
	static boolean draw(final GuiGraphicsExtractor g) {
		if (tiles == null) {
			return false;
		}
		Layout l = layout(g.guiWidth(), g.guiHeight());
		if (revealAt == 0) {
			strip(g, l, position(now() - startedAt));
		} else {
			card(g, l, now() - revealAt);
		}
		return true;
	}

	private static int argb(final double alpha, final int rgb) {
		return (int) (255 * Math.max(0, Math.min(1, alpha))) << 24 | rgb & 0xFFFFFF;
	}

	private static void strip(final GuiGraphicsExtractor g, final Layout l, final double pos) {
		int x0 = l.cx - l.half, x1 = l.cx + l.half, y1 = l.y + l.tileH, lens = Math.min(l.pitch(), l.half);
		double in = Math.min(1, (now() - startedAt) / 180.0);
		g.fill(x0, l.y - 2, x1, y1 + 2, argb(0.94 * in, SmpHudKit.VOID));
		// outside the lens: a little smaller and dim. Inside: full size and bright, over a darker ground
		row(g, l, pos, 0.88f, x0, l.cx - lens, true);
		row(g, l, pos, 0.88f, l.cx + lens, x1, true);
		g.fill(l.cx - lens, l.y - 3, l.cx + lens, y1 + 3, argb(0.94 * in, SmpHudKit.VOID));
		row(g, l, pos, 1f, l.cx - lens, l.cx + lens, false);
		// the ends run out into the dark
		int fade = Math.max(8, l.half / 4);
		for (int i = 0; i < fade; i++) {
			int c = argb(0.92 * (1 - i / (double) fade), SmpHudKit.VOID);
			g.fill(x0 + i, l.y - 2, x0 + i + 1, y1 + 2, c);
			g.fill(x1 - i - 1, l.y - 2, x1 - i, y1 + 2, c);
		}
		// the marker
		g.fill(l.cx - 1, l.y - 4, l.cx + 2, y1 + 4, 0x60000000);
		g.fill(l.cx, l.y - 4, l.cx + 1, y1 + 4, SmpHudKit.GLOW);
		String s = asked ? "…" : SmpTouch.topBar(g.guiWidth()) >= 0 ? "tap to skip" : SmpGamepad.inUse() ? "d-pad down · skip"
			: SmpHud.keyName(keySkip).toLowerCase(java.util.Locale.ROOT) + " · skip";
		net.minecraft.client.gui.Font f = Minecraft.getInstance().font;
		SmpHudKit.text(g, s, l.cx - f.width(s) / 2, y1 + 6, SmpHudKit.DIM);
		where(g, x0, l.y - 4, x1, y1 + 16);
	}

	/** The tiles of one of the two layers, cut to x0..x1. The marker points at the same spot of the same tile in both. */
	private static void row(final GuiGraphicsExtractor g, final Layout l, final double pos, final float scale, final int x0, final int x1, final boolean dim) {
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

	/** A plate, its rarity colour rising from the bottom, the item, the rarity bar. */
	private static void tile(final GuiGraphicsExtractor g, final Layout l, final Tile t, final boolean dim) {
		int w = l.tileW, h = l.tileH, bar = Math.max(2, h / 16), rgb = t == null ? 0x474B51 : RARITY[t.tier];
		g.fillGradient(0, 0, w, h, 0xFF4A4F56, 0xFF2B2F34);
		g.fillGradient(0, h * 45 / 100, w, h - bar, argb(0, rgb), argb(0.55, rgb));
		if (t != null) {
			picture(g, t, w / 2F, (h - bar) / 2F, l.icon);
		}
		g.fill(0, h - bar, w, h, 0xFF000000 | rgb);
		if (dim) {
			g.fill(0, 0, w, h, 0x8C050607);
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

	/** The reveal: the strip is gone, what it was stands there in its colour. */
	private static void card(final GuiGraphicsExtractor g, final Layout l, final long t) {
		net.minecraft.client.gui.Font f = Minecraft.getInstance().font;
		int rgb = RARITY[result.tier], iconPx = l.icon * 24;
		double out = t <= CARD_MS ? 1 : 1 - (t - CARD_MS) / (double) FADE_MS;
		int w = Math.min(g.guiWidth() - 8, Math.max(l.tileW * 2, Math.max(f.width(name), f.width(tierName)) + 24)), h = iconPx + 30;
		int x0 = l.cx - w / 2, x1 = x0 + w, y0 = Math.max(4, Math.min(l.y, g.guiHeight() / 2 - 14 - h)), y1 = y0 + h;
		if (out < 0.999) {                                           // fading: the ground alone, thinning out
			g.fill(x0 + 1, y0, x1 - 1, y1, argb(0.86 * out, SmpHudKit.VOID));
			g.fill(x0 + 6, y0 + 25, x1 - 6, y0 + 26, argb(out, rgb));
			return;
		}
		SmpHudKit.panel(g, x0, y0, x1, y1);
		SmpHudKit.text(g, tierName, l.cx - f.width(tierName) / 2, y0 + 5, 0xFF000000 | rgb);
		String n = SmpHudKit.fit(f, name, w - 12);
		SmpHudKit.text(g, n, l.cx - f.width(n) / 2, y0 + 15, SmpHudKit.TEXT);
		int line = (int) ((w - 12) / 2 * Math.min(1, t / 160.0));      // the line under the name grows out of the middle
		g.fill(l.cx - line, y0 + 25, l.cx + line, y0 + 26, 0xFF000000 | rgb);
		g.fillGradient(x0 + 2, y0 + 26, x1 - 2, y1 - 2, argb(0, rgb), argb(0.35, rgb));
		float pop = 1.5F * l.icon * (float) (1 + 0.35 * Math.pow(1 - Math.min(1, t / 220.0), 2));
		picture(g, result, l.cx, y0 + 27 + iconPx / 2F, pop);
		if (t < FLASH_MS) {
			g.fill(x0 + 1, y0, x1 - 1, y1, argb(0.7 * (1 - t / (double) FLASH_MS), rgb));
		}
		where(g, x0, y0, x1, y1);
	}

	// ------------------------------------------------------------------ touch: a tap on it skips (client/smp-touch.js)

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
			+ ",\"box\":[" + box[0] + "," + box[1] + "," + box[2] + "," + box[3] + "]}";
	}
}
