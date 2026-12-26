// SMP: the fullscreen key on its button. Part of the smp overlay, not upstream.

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
 *   <li>Options › Video Settings: the Fullscreen button names the bound key, "Fullscreen: OFF (F11)" (owner 2026-12-26).</li>
 * </ul>
 */
final class SmpFullscreen {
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

	/** Every frame. */
	static void frame() {
		if (SmpCarDebug.HERE && Minecraft.getInstance().gui.screen() instanceof net.minecraft.client.gui.screens.options.VideoSettingsScreen v) {
			net.minecraft.client.gui.components.OptionsList list = net.minecraft.client.gui.screens.options.SmpOptionsAccess.list(v);
			net.minecraft.client.gui.components.AbstractWidget w = list == null ? null : list.findOption(Minecraft.getInstance().options.fullscreen());
			label(w == null ? "" : w.getMessage().getString());
		}
	}

	/** Tests: what the Fullscreen button says while Video Settings is open. */
	@JSBody(params = "s", script = "window.__smpFullscreenLabel = s;")
	private static native void label(String s);

	@JSBody(script = "try { return matchMedia('(pointer: coarse)').matches && !matchMedia('(any-pointer: fine)').matches; } catch (e) { return false; }")
	static native boolean touchOnly();
}
