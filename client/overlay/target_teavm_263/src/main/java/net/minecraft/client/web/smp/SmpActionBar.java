// SMP: where the action bar's line goes. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Vanilla's place, 68 above the screen's bottom, or just above the chat's lines where they reach under it (they do on every GUI narrower than about
 * 800 px). Up there it stays off the crosshair, a big title, the drift arc, the sidebar and a phone's round buttons. Text, colour and timing are the
 * game's own.
 * <p>
 * It doesn't follow every line of chat: a message moves once at most, up because it is covered, or back once vanilla's place is free again; while the
 * chat fades line by line it stays where it is. Covered again after its move, or where there is no room above the chat, it is drawn over the lines on a
 * dark ground.
 */
final class SmpActionBar {
	/** From the line's middle to its box's edges; vanilla's middle, from the bottom. */
	private static final int UP = 6, DOWN = 7, FROM_BOTTOM = 68;
	private static final int GROUND = 0x14181C;
	/** Below the screen's middle: the line under the crosshair ("LOW AMMO", "click to play", a schematic's arrow) ends here. Kept free all the time, or
	 *  the bar would jump whenever one of them comes or goes. */
	private static final int UNDER_CROSSHAIR = 24;
	/** For the tests: what was last drawn. */
	static String drawn = "null";

	private static Component message;
	private static int at, width, height, tick = -99, moves, topEdge;
	private static boolean moved, dark;

	private SmpActionBar() {
	}

	/** The upper edge of an action bar on screen now (it moves up with the chat), else of vanilla's place for it. */
	static int top(final int h) {
		return shown() ? Math.min(topEdge, h - FROM_BOTTOM - UP) : h - FROM_BOTTOM - UP;
	}

	private static boolean shown() {
		return Math.abs(Minecraft.getInstance().gui.hud.getGuiTicks() - tick) <= 2;
	}

	/** A spot for the line: its middle, its size, and what stands there. */
	private record Spot(int x, int y, float scale, int half, boolean chat, boolean reel, int free) {
	}

	/** The line at this height: beside the phone's buttons and the sidebar, smaller if it has to be. {@code free}: the next height above whatever is in
	 *  its way (y = nothing is); {@code reel}: it is on the lucky block reel. */
	private static Spot spot(final Minecraft mc, final int w, final int h, final int y, final int wide, final int chatTop, final int chatRight) {
		boolean raised = y < h - FROM_BOTTOM, title = mc.gui.hud.webTitle();       // (a title takes 40 above the middle, its second line 28 below)
		double beside = SmpTouch.buttonsBeside(y - UP, y + DOWN, w);
		int left = (int) (beside / 1e8), right = (int) (beside / 1e4 % 1e4), buttons = (int) (beside % 1e4), free = y;
		int[] side = SmpHud.sidebar(), arc = SmpDriftHud.rect, ammo = SmpGunFx.panel, reel = SmpReel.standing();
		if (raised && side != null && y + DOWN > side[1] && y - UP < side[2]) {
			right = Math.max(left + 1, Math.min(right, side[0] - 2));
		}
		if (ammo != null && y + DOWN > ammo[1] && y - UP < ammo[3]) {    // (a passenger's stands above the gauges, as high as vanilla's place)
			right = Math.max(left + 1, Math.min(right, ammo[0] - 2));
		}
		float scale = Math.min(1, (right - left) / (float) wide);
		int half = (int) (wide * scale / 2);
		int x = scale < 1 ? (left + right) / 2 : Math.clamp(w / 2, left + half, Math.max(left + half, right - half));
		boolean chat = x - half < chatRight && chatTop < y + DOWN;
		if (chat) {
			free = chatTop - DOWN;
		}
		if (scale < SmpHud.SIDE_SMALLEST && buttons > 20) {
			free = Math.min(free, buttons - DOWN - 1);
		}
		if (raised) {                                                   // (vanilla's place is clear of these)
			int from = h / 2 - (title ? 40 : 8), to = h / 2 + (title ? 28 : UNDER_CROSSHAIR);
			if (y + DOWN > from && y - UP < to) {
				free = Math.min(free, from - DOWN);
			}
			if (arc != null && y + DOWN > arc[1] && y - UP < arc[3] && x + half > arc[0] && x - half < arc[2]) {
				free = Math.min(free, arc[1] - DOWN);
			}
		}
		boolean onReel = raised && reel != null && y + DOWN > reel[1] && y - UP < reel[3] && x + half > reel[0] && x - half < reel[2];
		if (onReel) {
			free = Math.min(free, reel[1] - DOWN);
		}
		return new Spot(x, y, scale, half, chat, onReel, free);
	}

	/** From vanilla's place upwards to the first one that is free. */
	private static Spot search(final Minecraft mc, final int w, final int h, final int wide, final int chatTop, final int chatRight) {
		Spot s = spot(mc, w, h, h - FROM_BOTTOM, wide, chatTop, chatRight);
		for (int i = 0; i < 8 && s.free < s.y; i++) {                    // each step up can meet something new
			s = spot(mc, w, h, s.free, wide, chatTop, chatRight);
		}
		return s;
	}

	/** Hud.webOverlay: moves the pose to the line's middle; {@code alpha}: 0 to 255, how much of it is left. */
	static void place(final GuiGraphicsExtractor g, final Component text, final int ticks, final int alpha) {
		if (text.getString().isEmpty()) {
			drawn = "null";                                         // (somebody took their line away: SmpTvNet)
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		int w = g.guiWidth(), h = g.guiHeight(), wide = mc.font.width(text) + 4;
		ChatComponent chat = mc.gui.hud.getChat();
		int chatTop = chat.webTop(h, ticks), chatRight = chat.webRight(), highest = SmpTouch.bossDown(w) + 19;      // (one boss bar has its room)
		if (SmpDriftHud.rect != null) {
			highest = Math.max(highest, SmpDriftHud.rect[4]);
		}
		Spot plain = search(mc, w, h, wide, h, chatRight), best = search(mc, w, h, wide, chatTop, chatRight);
		boolean room = best.y - UP >= highest && best.free >= best.y;
		if (!room) {                                                    // (plain was looked for without the chat: is it on its lines?)
			best = spot(mc, w, h, plain.y, wide, chatTop, chatRight);
		}
		boolean going = Math.abs(ticks - tick) <= 2 && w == width && h == height;
		if (!going || text != message) {
			moved = false;
		}
		Spot now = best;
		if (going && at != best.y) {
			Spot stay = spot(mc, w, h, at, wide, chatTop, chatRight);
			boolean pushed = stay.free < stay.y || at - UP < highest;
			// had its move, or is fine up there while the chat still fades (but it always makes room for a reel that starts there)
			if (!stay.reel && (moved || !pushed && best.y != plain.y)) {
				now = stay;
			} else {
				moved = true;
				moves++;
			}
		}
		dark = now.chat;
		message = text;
		tick = ticks;
		at = now.y;
		width = w;
		height = h;
		topEdge = now.y - UP;
		g.pose().translate(now.x, now.y);
		g.pose().scale(now.scale, now.scale);
		if (dark) {
			g.fill(-wide / 2 - 2, -UP, wide / 2 + 2, DOWN, (alpha * 230 / 255) << 24 | GROUND);
		}
		drawn = "{\"text\":" + SmpHud.json(text.getString()) + ",\"box\":[" + (now.x - now.half) + "," + topEdge + "," + (now.x + now.half) + "," + (now.y + DOWN)
			+ "],\"chat\":[" + chatTop + "," + chatRight + "],\"scale\":" + Math.round(now.scale * 100) + ",\"tick\":" + ticks
			+ ",\"dark\":" + dark + ",\"moves\":" + moves + "}";
	}

	/** Gui.webScreenOver: the open chat is drawn over the whole HUD, so a line that has to lie on it comes once more after it. */
	static void overChat(final GuiGraphicsExtractor g, final Screen s) {
		if (dark && s instanceof ChatScreen && shown() && !Minecraft.getInstance().gui.hud.isHidden()) {
			Minecraft.getInstance().gui.hud.webOverlayAgain(g);
		}
	}
}
