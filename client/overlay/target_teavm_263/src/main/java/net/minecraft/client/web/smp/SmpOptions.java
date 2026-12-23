// SMP: settings that mean nothing in a browser, or break our mods, are hidden and pinned (owner 2026-12-23). Smp overlay.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.NarratorStatus;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.PlayerModelPart;

/**
 * The options the owner ticked off (2026-12-23; evidence per option in the audit behind docs/DECISIONS.md "Hidden
 * settings"). webcraft's WebOptionsList asks {@link #hidden} for every option of every options screen (Video, Sound,
 * Controls, Chat, Accessibility; client/apply_smp.py), {@link #hiddenWidget} for the Skin Customization buttons, and the
 * pinned values are put back by {@link #enforce} (every screen change, from SmpLock.enforceOptions) and {@link #frame}
 * (every frame: the two that a key or a preset can flip without a screen).
 * <ul>
 * <li>Video: Max Framerate (Unlimited: V-Sync paces the frames; the chunk-mesh budget follows the measured display rate,
 *   {@link #presentedFps}), Reduce FPS when (AFK), Improved Transparency (off, and its F3+X key unbound: it froze the
 *   client), Simulation Distance (the server decides), Autosave Indicator (multiplayer never autosaves).</li>
 * <li>Sound: Voice/Speech (1.0: our voice chat has its own volume), Directional Audio (the browser engine ignores it).</li>
 * <li>Chat / Accessibility / Controls: Narrator + its hotkey (off: no narrator in a browser), Only Show Secure Chat (off:
 *   it would strip our chat format), High Contrast (off: its pack isn't shipped), Quit Shortcuts, Dark Mojang Studios
 *   Background (our loading screen is always the brand colour), Hide Splash Texts and Panorama Scroll Speed (no title
 *   screen), Rotate with Minecarts (not enabled on the server).</li>
 * <li>Skin: Cape (offline mode: nobody has one).</li>
 * </ul>
 */
public final class SmpOptions {
	private SmpOptions() {
	}

	public static boolean hidden(final OptionInstance<?> o) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null || o == null) {
			return false;
		}
		Options op = mc.options;
		return o == op.framerateLimit() || o == op.inactivityFpsLimit() || o == op.improvedTransparency()
			|| o == op.simulationDistance() || o == op.showAutosaveIndicator()
			|| o == op.getSoundSourceOptionInstance(SoundSource.VOICE) || o == op.directionalAudio()
			|| o == op.narrator() || o == op.narratorHotkey() || o == op.onlyShowSecureChat() || o == op.highContrast()
			|| o == op.quitShortcuts() || o == op.darkMojangStudiosBackground() || o == op.hideSplashTexts()
			|| o == op.panoramaSpeed() || o == op.rotateWithMinecart();
	}

	/** Skin Customization builds plain buttons, one per model part: the Cape one goes. */
	public static boolean hiddenWidget(final AbstractWidget w) {
		String cape = PlayerModelPart.CAPE.getName().getString();
		return w != null && w.getMessage().getString().startsWith(cape);
	}

	/** Puts every pinned value back; true when something changed (the caller saves). */
	public static boolean enforce(final Minecraft mc) {
		Options op = mc.options;
		boolean[] dirty = {false};
		op.webQuietly(() -> {   // a pin is ours, not the player's: it never turns the graphics preset into "Custom"
			dirty[0] |= video(op);
			dirty[0] |= pin(op.inactivityFpsLimit(), InactivityFpsLimit.AFK);
			dirty[0] |= pin(op.getSoundSourceOptionInstance(SoundSource.VOICE), 1.0);
			dirty[0] |= pin(op.narrator(), NarratorStatus.OFF);
			dirty[0] |= pin(op.highContrast(), false);
			dirty[0] |= frameFixes(op);
		});
		return dirty[0];
	}

	/**
	 * The hidden video settings a graphics preset can touch. Also run by SmpLock.forced after every preset (SmpPresets),
	 * which can run inside Minecraft's constructor: only plain option values here, nothing that needs a running game.
	 */
	public static boolean video(final Options op) {
		boolean dirty = pin(op.framerateLimit(), Options.UNLIMITED_FRAMERATE_CUTOFF);
		dirty |= pin(op.improvedTransparency(), false);
		return dirty;
	}

	/** Every frame (SmpHud.frame): F3+X or a preset can turn Improved Transparency on without a screen. */
	public static void frame(final Minecraft mc) {
		Options op = mc.options;
		if (op == null) {
			return;
		}
		boolean[] dirty = {false};
		op.webQuietly(() -> dirty[0] = frameFixes(op));
		if (dirty[0]) {
			op.save();
		}
	}

	private static boolean frameFixes(final Options op) {
		boolean dirty = pin(op.improvedTransparency(), false);
		dirty |= pin(op.onlyShowSecureChat(), false);
		KeyMapping k = op.keyDebugSwitchTranslucencyMode;
		if (k != null && !k.isUnbound()) {
			k.setKey(InputConstants.UNKNOWN);
			KeyMapping.resetMapping();
			dirty = true;
		}
		return dirty;
	}

	private static <T> boolean pin(final OptionInstance<T> o, final T value) {
		if (o == null || value.equals(o.get())) {
			return false;
		}
		o.set(value);
		return true;
	}

	// ------------------------------------------------------------------ the chunk-mesh budget's frame rate
	private static final int WINDOW = 120;
	private static final long[] gaps = new long[WINDOW];
	private static int n;
	private static long lastNanos;
	private static int fps = 60;

	/**
	 * Frames per second the screen really shows, for webcraft's chunk-mesh budget per frame (WebMain.meshBudgetNanos
	 * read the Max Framerate option, which is pinned to Unlimited now): the 10th-percentile gap between frames over the
	 * last 120 frames (V-Sync paces them, so the short gaps are the display's refresh). Slow frames under load never
	 * raise the budget beyond what the display rate allows. 60 until measured. Called once per frame.
	 */
	public static int presentedFps() {
		long now = System.nanoTime();
		long gap = lastNanos == 0 ? 0 : now - lastNanos;
		lastNanos = now;
		if (gap > 0 && gap < 250_000_000L) {
			gaps[n++] = gap;
			if (n == WINDOW) {
				long[] s = gaps.clone();
				java.util.Arrays.sort(s);
				long p10 = s[WINDOW / 10];
				fps = (int) Math.max(30, Math.min(259, Math.round(1e9 / Math.max(1, p10))));
				n = 0;
			}
		}
		return fps;
	}
}
