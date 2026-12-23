// SMP: the Render Distance slider says what the server gives right now (owner 12-23, docs/VIEW-DISTANCE-PLAN.md).
// Smp overlay, not upstream. Lives in net.minecraft.client because the slider's updateMessage is protected there.

package net.minecraft.client;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.SmpOptionsAccess;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

/**
 * The smp lowers each player's view distance when the server is busy (smp-polish ViewDistance): the server's
 * {@code ClientboundSetChunkCacheRadiusPacket} lands in {@code Options.serverRenderDistance}. While in a world, and
 * only when that is less than the slider's value, the caption reads "Render Dist.: 32 (actual: 12)". The longest
 * wording that fits the 150-pixel button is used (vanilla's "Render Distance" when it fits, e.g. with the Unicode font).
 * {@link #frame} keeps an open options screen's caption live, and tells the server about a new setting at once
 * (vanilla only does that when the options screen closes), so "actual" follows the slider within a round trip.
 */
public final class SmpViewLabel {
	/** Text room inside a 150-pixel slider (AbstractSliderButton.TEXT_MARGIN on both sides). */
	static final int ROOM = 150 - 2 * 2;

	private static long shownKey = Long.MIN_VALUE;
	private static int sentValue = -1;
	private static String published = "";

	private SmpViewLabel() {
	}

	public static void install() {
		Options.webRenderDistanceLabel = SmpViewLabel::label;
	}

	/** What the server sends now, if it is less than {@code value} and we are in a world; else -1. */
	public static int actual(final Minecraft mc, final int value) {
		if (mc == null || mc.options == null || mc.level == null || mc.getConnection() == null) {
			return -1;
		}
		int server = mc.options.webServerRenderDistance();
		return server > 0 && server < value ? server : -1;
	}

	static Component label(final Component caption, final Integer value) {
		Minecraft mc = Minecraft.getInstance();
		int v = value == null ? 0 : value;
		int a = actual(mc, v);
		if (a < 0) {
			return Options.genericValueLabel(caption, Component.translatable("options.chunks", v));
		}
		String tail = v + " (actual: " + a + ")";
		Component[] tries = {
			Options.genericValueLabel(caption, Component.literal(tail)),
			Component.literal("Render Dist.: " + tail),
			Component.literal("Render: " + tail),
		};
		if (mc.font != null) {
			for (Component c : tries) {
				if (mc.font.width(c) <= ROOM) {
					return c;
				}
			}
		}
		return tries[tries.length - 1];
	}

	/** Every frame (SmpLock.frame). */
	public static void frame() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null) {
			return;
		}
		int setting = mc.options.renderDistance().get();
		boolean inWorld = mc.player != null && mc.getConnection() != null;
		// a new setting goes to the server now (the slider applies it 600 ms after the last change), not on close
		if (!inWorld) {
			sentValue = -1;
		} else if (sentValue < 0) {
			sentValue = setting;                      // joined: vanilla sent it with the login
		} else if (setting != sentValue) {
			sentValue = setting;
			mc.options.broadcastOptions();
		}
		Screen s = mc.gui.screen();
		if (!(s instanceof OptionsSubScreen screen)) {
			shownKey = Long.MIN_VALUE;
			return;
		}
		OptionsList list = SmpOptionsAccess.list(screen);
		AbstractWidget w = list == null ? null : list.findOption(mc.options.renderDistance());
		if (!(w instanceof OptionInstance.OptionInstanceSliderButton<?> slider)) {
			return;
		}
		long key = ((long) (mc.level != null ? 1 : 0) << 40) | ((long) mc.options.webServerRenderDistance() << 8) | (mc.font != null ? 1 : 0);
		if (key != shownKey) {
			shownKey = key;
			slider.updateMessage();
		}
		// tests + debugging: what the slider says and whether it fits (window.__smpView)
		String text = slider.getMessage().getString();
		String state = "{\"label\":\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"setting\":" + setting
			+ ",\"server\":" + mc.options.webServerRenderDistance() + ",\"inWorld\":" + inWorld
			+ ",\"width\":" + (mc.font == null ? -1 : mc.font.width(slider.getMessage())) + ",\"room\":" + ROOM
			+ ",\"x\":" + slider.getX() + ",\"y\":" + slider.getY() + ",\"w\":" + slider.getWidth() + ",\"h\":" + slider.getHeight()
			+ ",\"top\":" + list.getY() + ",\"bottom\":" + list.getBottom() + "}";
		if (!state.equals(published)) {
			published = state;
			publish(state);
		}
	}

	@JSBody(params = "s", script = "window.__smpView = s;")
	private static native void publish(String s);
}
