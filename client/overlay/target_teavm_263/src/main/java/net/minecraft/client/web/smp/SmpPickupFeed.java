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
 * <p>Where it sits: SmpHudKit's FEED slot (right edge, below the map, above the car / gun panel; lines stack upwards
 * from its bottom, never lower than the action bar's top), in the kit's panels and text.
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

	/** Where the lines were drawn last (tests): x0, y0, x1, y1. */
	static String box = "null";

	/** Draws the lines in SmpHudKit's FEED slot, newest at the bottom; true while any shows (they fade). */
	static boolean draw(final GuiGraphicsExtractor g) {
		long now = System.currentTimeMillis();
		lines.removeIf(l -> now - l.since > SHOW_MS + FADE_MS);
		if (lines.isEmpty()) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		SmpHudKit.Rect r = SmpHudKit.slot(SmpHudKit.Slot.FEED, g.guiWidth(), g.guiHeight());
		// they end above the action bar at the latest: it is centred, and long hints reach the FEED slot's left side
		int y = Math.min(r.y1(), SmpActionBar.top(g.guiHeight()));
		if (SmpCarHud.top != Integer.MAX_VALUE) {              // in a car: above its gauges and their chips
			y = Math.min(y, SmpCarHud.top - 4);
		}
		int bottom = y, left = r.x1();
		for (int i = lines.size() - 1; i >= 0 && y - 18 >= r.y0(); i--) {
			Line l = lines.get(i);
			long age = now - l.since;
			float a = age < SHOW_MS ? 1f : 1f - (age - SHOW_MS) / (float) FADE_MS;
			String text = SmpHudKit.fit(mc.font, "+" + l.count + " " + l.item.getHoverName().getString(), r.w() - 28);
			int x1 = r.x1(), x0 = x1 - mc.font.width(text) - 28;
			y -= 18;
			left = Math.min(left, x0);
			if (a >= 1f) {
				SmpHudKit.panel(g, x0, y, x1, y + 17);
			} else {                                              // fading: the panel's fill alone, thinning out
				g.fill(x0 + 1, y, x1 - 1, y + 17, ((int) (0xE0 * a) << 24) | (SmpHudKit.VOID & 0xFFFFFF));
			}
			if (a > 0.35f) {
				g.item(l.item, x1 - 19, y);
			}
			int alpha = (int) (0xFF * Math.max(0.1f, a)) << 24;
			SmpHudKit.text(g, text, x0 + 5, y + 5, alpha | (SmpHudKit.TEXT & 0xFFFFFF));
		}
		box = "[" + left + "," + y + "," + r.x1() + "," + bottom + "]";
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
