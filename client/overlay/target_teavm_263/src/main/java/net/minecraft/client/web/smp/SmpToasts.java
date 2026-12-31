// SMP: the pop-ups at the top right. Vanilla's beginner ones are off, ours come one at a time. Smp overlay.

package net.minecraft.client.web.smp;

import java.util.ArrayDeque;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * A new player used to get "Move with W, A, S and D", "Social Interactions" and our "hold V to talk" stacked up over the
 * right half of the screen, menus included. Everyone here owns the game and knows how to walk, so vanilla's tutorial and
 * its Social Interactions pop-up never start ({@link #bootOptions}) and "New Recipes Unlocked!" is off (apply_smp.py,
 * ClientPacketListener: the recipe book marks new recipes itself). Advancements stay.
 * <p>Our own (voice, the ctrl+w tip) wait here: one at a time, not beside another pop-up and never over an open menu.
 * One that a menu cuts off before it could be read comes again when the menu closes.
 */
public final class SmpToasts {
	private static final net.minecraft.resources.Identifier BG = net.minecraft.resources.Identifier.withDefaultNamespace("toast/tutorial");
	private static final int ICON = 16;
	private static final long READ_MS = 4000;
	private static final ArrayDeque<Hint> waiting = new ArrayDeque<>();
	private static Hint shown;

	private SmpToasts() {
	}

	/** Written into options.txt before the game reads it: the tutorial is done, and this isn't the first server. */
	public static void bootOptions(final java.io.File optionsFile) {
		try {
			String text = net.minecraft.client.OptionsStorage.read(optionsFile);
			if (text == null) {
				return;
			}
			String now = line(line(text, "tutorialStep", "none"), "joinedFirstServer", "true");
			if (SmpFullscreen.isFull()) {                  // F11 while loading: a game that starts with "off" would leave it again
				now = line(now, "fullscreen", "true");
			}
			if (!now.equals(text)) {
				net.minecraft.client.OptionsStorage.write(optionsFile, now);
			}
		} catch (Throwable t) {
			System.out.println("[smp] toast options: " + t);
		}
	}

	/** The options text with this option set (its line replaced, or a new one at the end). */
	private static String line(final String text, final String key, final String value) {
		StringBuilder out = new StringBuilder(text.length() + 32);
		boolean found = false;
		for (String l : text.split("\n")) {
			if (l.startsWith(key + ":")) {
				if (found) {
					continue;
				}
				l = key + ":" + value;
				found = true;
			}
			if (!l.isEmpty()) {
				out.append(l).append('\n');
			}
		}
		return found ? out.toString() : out.append(key).append(':').append(value).append('\n').toString();
	}

	/** Shows this when its turn comes. art = its 16x16 picture (null: the pixel mic). first = the answer to something the
	 *  player just did (a blocked microphone): it takes the place of a tip that is up. */
	static void offer(final String[] parts, final char[][] art, final long forMs, final boolean first) {
		Hint h = new Hint(parts, art, forMs, first);
		if (shown != null && shown.same(h) || waiting.stream().anyMatch(h::same)) {
			return;
		}
		if (first) {
			waiting.addFirst(h);
			if (shown != null) {
				shown.visibility = Toast.Visibility.HIDE;
			}
		} else {
			waiting.addLast(h);
		}
	}

	/** Every frame (SmpLock.frame). */
	static void frame() {
		if (waiting.isEmpty() && shown == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (shown != null && mc.gui.toastManager().getToast(Hint.class, Toast.NO_TOKEN) == null) {
			shown = null;                                 // slid out, or the game cleared its pop-ups
		}
		if (shown != null || waiting.isEmpty()) {
			return;
		}
		if (mc.player == null || mc.level == null || mc.gui.overlay() != null || mc.gui.screen() != null
				|| mc.gui.toastManager().getToast(Toast.class, Toast.NO_TOKEN) != null) {
			return;
		}
		shown = waiting.pollFirst();
		mc.gui.toastManager().addToast(shown);
	}

	/** A menu is open (the chat isn't one: it is at the other side of the screen). */
	private static boolean menu() {
		var s = Minecraft.getInstance().gui.screen();
		return s != null && !(s instanceof ChatScreen);
	}

	/** A vanilla tutorial-style pop-up with our own 16x16 picture. Toasts sit in their own column (below the minimap), so
	 *  it never lands on chat lines. */
	static final class Hint implements Toast {
		private final String[] parts;
		private final List<FormattedCharSequence> lines = new java.util.ArrayList<>();
		private final int titleLines;
		private final char[][] art;
		private final long forMs;
		private final boolean notice;
		private Visibility visibility = Visibility.SHOW;

		Hint(final String[] parts, final char[][] art, final long forMs, final boolean notice) {
			Font font = Minecraft.getInstance().font;
			this.parts = parts;
			this.art = art;
			this.forMs = forMs;
			this.notice = notice;
			this.lines.addAll(font.split(Component.literal(parts[0]), width() - 36));
			this.titleLines = this.lines.size();
			for (int i = 1; i < parts.length; i++) {
				this.lines.addAll(font.split(Component.literal(parts[i]), width() - 36));
			}
		}

		boolean same(final Hint o) {
			return java.util.Arrays.equals(this.parts, o.parts);
		}

		@Override
		public Visibility getWantedVisibility() {
			return this.visibility;
		}

		@Override
		public void update(final ToastManager manager, final long fullyVisibleForMs) {
			if (this.visibility == Visibility.HIDE) {
				return;
			}
			if (menu()) {
				this.visibility = Visibility.HIDE;
				if (fullyVisibleForMs < READ_MS) {
					waiting.addFirst(new Hint(this.parts, this.art, this.forMs, this.notice));
				}
			} else if (fullyVisibleForMs > this.forMs) {
				this.visibility = Visibility.HIDE;
			}
		}

		@Override
		public int height() {
			return 7 + Math.max(20, this.lines.size() * 11) + 3;
		}

		@Override
		public void extractRenderState(final GuiGraphicsExtractor g, final Font font, final long fullyVisibleForMs) {
			if (menu()) {
				return;                                   // (sliding out: not over the menu either)
			}
			int h = height();
			g.blitSprite(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, BG, 0, 0, width(), h);
			if (this.art != null) {
				SmpHudKit.drawGrid(g, 7, (h - ICON) / 2, this.art);
			} else {
				SmpVoiceHud.icon(g, 7, (h - ICON) / 2, this.notice ? "muted" : "plain", 0);
			}
			int y = 7 + (Math.max(20, this.lines.size() * 11) - this.lines.size() * 11) / 2;
			for (int i = 0; i < this.lines.size(); i++) {
				g.text(font, this.lines.get(i), 30, y + i * 11, i < this.titleLines ? 0xFF500050 : 0xFF000000, false);
			}
		}
	}
}
