// SMP: the fullscreen key on its button, the Ctrl-sprint tip, and "Install app". Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

/**
 * Fullscreen is what gives the game the browser's own keys (Ctrl+W, Ctrl+T...; the keyboard lock in SDLBrowser).
 * <ul>
 *   <li>The key's name for the page, and the game's option in step with the page ({@link #sync}).</li>
 *   <li>Options › Video Settings: the Fullscreen button names the bound key, "Fullscreen: OFF (F11)" (owner 2026-12-26).</li>
 *   <li>The Ctrl-sprint tip: Ctrl is the sprint key and W is forward, and Ctrl+W closes the tab (and the installed app). The first press of Ctrl
 *       in a window (before W) shows a toast. The page decides whether it may (client/smp-guard.js section 12: a real
 *       key press on a PC, in a window, once per visit, three times ever, never after fullscreen was used).</li>
 *   <li>"Install app" in SMP Settings, there only while the browser offers it (section 13).</li>
 * </ul>
 */
final class SmpFullscreen {
	/** Four corners around a small window: the fullscreen sign. */
	private static final char[][] CORNERS = SmpHudKit.grid(new String[] {
		"................",
		".WWWW......WWWW.",
		".WL..........LW.",
		".W............W.",
		".W............W.",
		"................",
		".....GGGGGG.....",
		".....GggggG.....",
		".....GggggG.....",
		".....GGGGGG.....",
		"................",
		".W............W.",
		".W............W.",
		".WL..........LW.",
		".WWWW......WWWW.",
		"................",
	});

	private SmpFullscreen() {
	}

	static void install() {
		Options.webFullscreenLabel = on -> {
			Component state = on ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF;
			String key = keyName(Minecraft.getInstance());
			return key.isEmpty() || touchOnly() ? state : Component.empty().append(state).append(" (" + key + ")");
		};
	}

	/** The bound fullscreen key as the Controls screen names it, "" when unbound. */
	static String keyName(final Minecraft mc) {
		KeyMapping k = mc == null || mc.options == null ? null : mc.options.keyFullscreen;
		return k == null || k.isUnbound() ? "" : k.getTranslatedKeyMessage().getString();
	}

	private static boolean known, was;
	private static double apartSince = -1;

	/**
	 * The game goes by its own option, and only heard of LEAVING fullscreen. Fullscreen that the page began (F11 while loading, smp-guard.js
	 * section 14) left the two apart, and the next F11 would do nothing. A change counts at once; without one the game gets two seconds,
	 * its own request may be on the way (the option is saved: after a reload in fullscreen it goes back there, if the browser lets it).
	 */
	private static void sync(final Minecraft mc) {
		boolean is = isFull(), said = mc.options.fullscreen().get();
		double now = SmpCarNet.now();
		boolean changed = known ? is != was : is;
		known = true;
		was = is;
		if (is == said) {
			apartSince = -1;
		} else if (changed || apartSince >= 0 && now - apartSince > 2) {
			apartSince = -1;
			mc.fullscreenStateChanged(is);
		} else if (apartSince < 0) {
			apartSince = now;
		}
	}

	@JSBody(script = "return !!document.fullscreenElement;")
	static native boolean isFull();

	/** From the first call on the fullscreen key is the game's, not the page's. */
	@JSBody(params = "key", script = "if (window.__smpF11 !== key) { window.__smpF11 = key; }")
	private static native void keyIs(String key);

	/** Every frame: a Ctrl press the page saw, while Ctrl is the sprint key and the player is in the world. */
	static void frame() {
		if (Minecraft.getInstance() != null && Minecraft.getInstance().options != null && Minecraft.getInstance().getWindow() != null) {
			keyIs(Minecraft.getInstance().options.keyFullscreen.saveString());
			sync(Minecraft.getInstance());
		}
		if (SmpCarDebug.HERE && Minecraft.getInstance().gui.screen() instanceof net.minecraft.client.gui.screens.options.VideoSettingsScreen v) {
			net.minecraft.client.gui.components.OptionsList list = net.minecraft.client.gui.screens.options.SmpOptionsAccess.list(v);
			net.minecraft.client.gui.components.AbstractWidget w = list == null ? null : list.findOption(Minecraft.getInstance().options.fullscreen());
			label(w == null ? "" : w.getMessage().getString());
		}
		if (!ctrlPressed()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null || mc.gui.screen() != null) {
			return;
		}
		String sprint = mc.options.keySprint.saveString();
		if (!sprint.equals("key.keyboard.left.control") && !sprint.equals("key.keyboard.right.control")) {
			return;
		}
		String kind = mayTip();
		if (kind.isEmpty()) {
			return;
		}
		String key = keyName(mc);
		String[] lines = kind.equals("lock")
			? new String[] {"sprinting with ctrl?", "ctrl+w closes the game. safe in fullscreen: "
				+ (key.isEmpty() ? "options, video settings" : "press " + key)}
			: new String[] {"sprinting with ctrl?", "ctrl+w closes the game. pick another sprint key: options, controls"};
		SmpToasts.offer(lines, CORNERS, 9000, false);
		shown(String.join("\n", lines));
	}

	/** True once per real Ctrl key press (not a repeat, not a synthetic key). */
	@JSBody(script = "var t = window.__smpTip; return !!(t && t.pressed());")
	private static native boolean ctrlPressed();

	/** "" = no tip now, "lock" = fullscreen keeps the keys, "nolock" = this browser has no keyboard lock. Counts the tip. */
	@JSBody(script = "var t = window.__smpTip; return t ? t.take() : '';")
	private static native String mayTip();

	/** Tests: what the Fullscreen button says while Video Settings is open. */
	@JSBody(params = "s", script = "window.__smpFullscreenLabel = s;")
	private static native void label(String s);

	@JSBody(params = "s", script = "window.__smpTipShown = s;")
	private static native void shown(String s);

	@JSBody(script = "try { return matchMedia('(pointer: coarse)').matches && !matchMedia('(any-pointer: fine)').matches; } catch (e) { return false; }")
	static native boolean touchOnly();

	/** The browser offers to install the game as an app right now. */
	@JSBody(script = "var i = window.__smpInstall; return !!(i && i.ready());")
	static native boolean canInstall();

	@JSBody(script = "var i = window.__smpInstall; if (i) { i.ask(); }")
	static native void askInstall();
}
