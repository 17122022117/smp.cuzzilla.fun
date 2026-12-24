// SMP: heavy settings ask first on a phone (owner 12-24). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.web.shaderpack.ShaderPackScreen;
import net.minecraft.client.web.shaderpack.ShaderPacks;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

/**
 * Before a player turns on a shader pack or the High preset on a device with little memory (a phone or tablet, or what
 * webcraft treats as constrained: 4 GB or less, 4 cores or less, a weak GPU), one short question: it may crash here,
 * use it anyway? The owner's iPhone ran out of memory with High and a heavy pack (12-24) and Safari killed the tab.
 * Asked once per page load and kind (pack / High); a strong desktop is never asked. Only a player's own choice in Video
 * Settings or Shader Packs is asked about: a saved preset at boot, our presets, SmpRecover and tests are not.
 */
public final class SmpHeavy {
	private static GraphicsPreset lastPreset;   // the label that was applied before the one being applied now
	private static boolean askedHigh, askedPack, okHigh, okPack;
	private static int bypass;                  // our own changes (put, rollback) never ask
	private static Runnable pending;            // the question opens on the next frame, over whatever screen is then open
	private static Boolean low;

	private SmpHeavy() {
	}

	public static void install() {
		Options.webPresetGate = SmpHeavy::presetGate;
		ShaderPacks.webSelectGate = SmpHeavy::packGate;
	}

	/** Phones, tablets and webcraft's constrained-memory path. */
	public static boolean lowMemory() {
		if (low == null) {
			low = "true".equals(System.getProperty("web263.constrainedMemory")) || mobile();
		}
		return low;
	}

	@JSBody(script = "try { var ua = navigator.userAgent || '';"
		+ " return /iPhone|iPad|iPod|Android|Mobile/.test(ua) || (/Macintosh/.test(ua) && (navigator.maxTouchPoints | 0) > 1)"
		+ " || !!(window.matchMedia && matchMedia('(pointer: coarse)').matches && !matchMedia('(hover: hover)').matches);"
		+ " } catch (e) { return false; }")
	private static native boolean mobile();

	static void quietly(final Runnable change) {
		bypass++;
		try {
			change.run();
		} finally {
			bypass--;
		}
	}

	/** Every frame (SmpRecover.frameOk): open a waiting question; keep the label that is in effect. */
	static void frame(final Minecraft mc) {
		if (pending != null) {
			Runnable r = pending;
			pending = null;
			r.run();
		}
		if (mc.options != null && !(mc.gui.screen() instanceof VideoSettingsScreen)) {
			lastPreset = mc.options.graphicsPreset().get();
		}
	}

	// ---------------------------------------------------------------- High

	private static boolean presetGate(final GraphicsPreset value) {
		GraphicsPreset prev = lastPreset;
		Minecraft mc = Minecraft.getInstance();
		if (value != GraphicsPreset.FABULOUS || bypass > 0 || okHigh || prev == null || prev == GraphicsPreset.FABULOUS
				|| mc == null || mc.options == null || !(mc.gui.screen() instanceof VideoSettingsScreen) || !lowMemory()) {
			lastPreset = value;
			return true;
		}
		// not yet: the label goes back without applying anything (the preset before it is still what's in effect)
		Options o = mc.options;
		o.webQuietly(() -> SmpPresets.put(o.graphicsPreset(), prev));   // (put: the slider shows it too)
		if (!askedHigh) {
			askedHigh = true;
			pending = () -> ask(mc, Component.literal("▚ High may crash on this device"),
				Component.literal("phones and devices with little memory can run out of it on High, and then the game closes by"
					+ " itself · if that happens, it goes back to what worked"),
				Component.literal("use High anyway"), Component.literal("keep it as it is"),
				() -> {
					okHigh = true;
					SmpPresets.put(o.graphicsPreset(), GraphicsPreset.FABULOUS);
					o.save();
				}, () -> askedHigh = false);
		}
		System.out.println("[smp] heavy: High asks first on this device");
		return false;
	}

	// ---------------------------------------------------------------- shader packs

	private static boolean packGate(final String name, final Runnable yes) {
		Minecraft mc = Minecraft.getInstance();
		if (bypass > 0 || okPack || mc == null || !(mc.gui.screen() instanceof ShaderPackScreen) || !lowMemory()) {
			return true;
		}
		if (!askedPack) {
			askedPack = true;
			pending = () -> ask(mc, Component.literal("▚ shader packs may crash on this device"),
				Component.literal(SmpRecover.stripZip(name) + " needs a lot of memory · on a phone the game can close by itself"
					+ " · if that happens, the pack is switched off again"),
				Component.literal("turn it on anyway"), Component.literal("not now"),
				() -> {
					okPack = true;
					yes.run();
				}, () -> askedPack = false);
		}
		System.out.println("[smp] heavy: shader pack " + name + " asks first on this device");
		return false;
	}

	private static void ask(final Minecraft mc, final Component title, final Component text, final Component yesLabel,
			final Component noLabel, final Runnable yes, final Runnable after) {
		Screen back = mc.gui.screen();
		mc.gui.setScreen(new ConfirmScreen(ok -> {
			after.run();
			if (ok) {
				try {
					yes.run();
				} catch (Throwable t) {
					System.out.println("[smp] heavy: " + t);
				}
			}
			System.out.println("[smp] heavy: " + (ok ? "yes" : "no"));
			if (mc.gui.screen() instanceof ConfirmScreen) {   // (Apply & Reload may have moved on already)
				mc.gui.setScreen(back);
				// a screen shown again keeps its widgets: the preset slider must show what is in effect now, or it writes
				// its stale value back when Video Settings closes
				if (back instanceof net.minecraft.client.gui.screens.options.OptionsSubScreen s) {
					s.resetOption(mc.options.graphicsPreset());
				}
			}
		}, title, text, yesLabel, noLabel));
	}
}
