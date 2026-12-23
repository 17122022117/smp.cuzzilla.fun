package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.item.ItemStack;

/**
 * QoL batch 4 #11 (docs/QOL4-PLAN.md): "+12 Cobblestone" lines at the right edge for what you pick up from the ground.
 * The source is the server's take-item packet for our own player (ClientPacketListener.webPickup), so trades, crafting
 * and commands never show. A line merges further pickups of the same item while it shows, then fades after 3 s.
 * Hidden with F1 (the HUD is) and by SMP Settings → HUD → Pickup feed.
 *
 * <p>Where it sits: {@link #slot}, shaped like SmpHudKit's FEED slot (voice-hud branch: right edge, below the map,
 * above the car / gun panel; lines stack upwards from its bottom). Once the kit is in, slot() becomes
 * {@code SmpHudKit.slot(Slot.FEED, w, h)} and the panel/text calls its panel()/text().
 */
public final class SmpPickupFeed {
	private SmpPickupFeed() {}

	static final long SHOW_MS = 3000, FADE_MS = 500;
	static final int MAX_LINES = 5;

	private static final class Line {
		final ItemStack item;
		int count;
		long since;

		Line(ItemStack item, int count, long since) {
			this.item = item;
			this.count = count;
			this.since = since;
		}
	}

	private static final List<Line> lines = new ArrayList<>();
	static long version;                                       // part of the HUD cache fingerprint: a new line redraws

	public static void install() {
		ClientPacketListener.webPickup = SmpPickupFeed::picked;
	}

	static void picked(ItemStack s) {
		if (!SmpHud.pickups || !SmpQolNet.has(SmpQolNet.F_FEED)) {
			return;
		}
		long now = System.currentTimeMillis();
		version++;
		for (Line l : lines) {
			if (now - l.since < SHOW_MS && ItemStack.isSameItemSameComponents(l.item, s)) {
				l.count += s.getCount();
				l.since = now;                                     // shows on, from now
				return;
			}
		}
		lines.add(new Line(s.copyWithCount(1), s.getCount(), now));
		while (lines.size() > MAX_LINES) {
			lines.remove(0);
		}
	}

	/** The feed's rect {x0, y0, x1, y1} in GUI px (SmpHudKit FEED's shape, see the class comment). */
	static int[] slot(final int w, final int h) {
		return new int[] {w / 2 + 60, h / 3, w - 4, h - 78};    // the bottom clear of the action bar (h - 72 .. h - 63)
	}

	/** Draws the lines; true while any shows (they fade: the HUD must redraw every frame meanwhile). */
	static boolean draw(final GuiGraphicsExtractor g) {
		long now = System.currentTimeMillis();
		lines.removeIf(l -> now - l.since > SHOW_MS + FADE_MS);
		if (lines.isEmpty()) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		int[] r = slot(g.guiWidth(), g.guiHeight());
		int y = r[3];
		for (int i = lines.size() - 1; i >= 0 && y - 18 >= r[1]; i--) {
			Line l = lines.get(i);
			long age = now - l.since;
			float a = age < SHOW_MS ? 1f : 1f - (age - SHOW_MS) / (float) FADE_MS;
			String text = "+" + l.count + " " + l.item.getHoverName().getString();
			int tw = Math.min(mc.font.width(text), r[2] - r[0] - 24);
			text = mc.font.plainSubstrByWidth(text, tw);
			int x1 = r[2], x0 = x1 - tw - 24;
			y -= 18;
			g.fill(x0, y, x1, y + 17, ((int) (0xB0 * a) << 24) | 0x050607);
			if (a > 0.35f) {
				g.item(l.item, x1 - 18, y);
			}
			g.text(mc.font, text, x0 + 3, y + 5, ((int) (0xFF * Math.max(0.1f, a)) << 24) | 0xFFFFFF, true);
		}
		return true;
	}

	/** Test probe: the lines showing now. */
	static String state() {
		StringBuilder b = new StringBuilder("[");
		long now = System.currentTimeMillis();
		for (Line l : lines) {
			if (now - l.since > SHOW_MS + FADE_MS) {
				continue;
			}
			b.append(b.length() > 1 ? "," : "").append(SmpHud.json("+" + l.count + " " + l.item.getHoverName().getString()));
		}
		return b.append("]").toString();
	}
}
