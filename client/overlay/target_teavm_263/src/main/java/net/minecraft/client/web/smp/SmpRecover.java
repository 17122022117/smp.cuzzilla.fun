// SMP: no setting may freeze the game (owner 12-23). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.network.chat.Component;

/**
 * The frame loop's safety net. When a frame throws, webcraft's WebMain logs it and tries the next one, so a setting that
 * breaks rendering froze the picture while sound and clicks still worked (Fabulous! next to water, 12-23), and a
 * persisted choice came back after a reload. Here, once frames fail {@link #STREAK} times in a row, the last thing that
 * changed is rolled back, persisted, and the player gets one calm chat line:
 * <ol>
 *   <li>the video options and the active shader pack go back to the last state that drew {@link #GOOD_FRAMES} frames
 *       in a row (what the player just changed: a preset, a slider, F3+X, a pack switch);</li>
 *   <li>if that changed nothing or didn't help: the shader pack is switched off (also a pack that fails at boot);</li>
 *   <li>then the Fast preset (no improved transparency, short distances).</li>
 * </ol>
 * Each step waits for another streak, so one transient failure never changes anything. A run of good frames resets it.
 */
public final class SmpRecover {
	static final int STREAK = 3;            // failed frames in a row before a step
	static final int GOOD_FRAMES = 90;      // frames in a row that make the current settings "known good"
	private static final int LAST_STEP = 3;

	private static final Map<String, Object> good = new HashMap<>();
	private static final Map<String, OptionInstance<?>> handles = new LinkedHashMap<>();
	private static String goodPack;
	private static boolean haveGood;
	private static int okStreak, failStreak, step;

	private SmpRecover() {
	}

	/** WebMain: a frame finished. */
	public static void frameOk() {
		failStreak = 0;
		SmpCrashRecover.frame();   // a memory kill has no failed frames: undone at the next boot (and SmpHeavy's question)
		if (++okStreak % GOOD_FRAMES == 0) {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.options != null && mc.level != null) {
				snapshot(mc.options);
				step = 0;
			}
		}
	}

	/** WebMain: a frame threw (`inARow` failures in a row, this one included). */
	public static void frameFailed(final int inARow, final Throwable e) {
		okStreak = 0;
		if (inARow == 1) {
			System.out.println("[smp] frame failed: " + causes(e));   // the cause, not just "Render Frame"
		}
		if (++failStreak < STREAK || step >= LAST_STEP) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null || mc.level == null) {
			return;
		}
		failStreak = 0;
		try {
			while (step < LAST_STEP) {
				step++;
				String said = switch (step) {
					case 1 -> rollBack(mc);
					case 2 -> packOff();
					default -> safePreset(mc);
				};
				if (said != null) {
					System.out.println("[smp] recover step " + step + ": " + said);
					mc.options.save();
					tell(mc, said);
					return;
				}
			}
		} catch (Throwable t) {
			System.out.println("[smp] recover step " + step + " failed: " + t);
		}
	}

	static String causes(final Throwable e) {
		StringBuilder b = new StringBuilder();
		Throwable c = e;
		for (int depth = 0; c != null && depth < 6; depth++, c = c.getCause()) {
			if (depth > 0) {
				b.append(" <- ");
			}
			b.append(c.getClass().getName()).append(": ").append(c.getMessage());
			for (Throwable s : c.getSuppressed()) {
				b.append(" [suppressed ").append(s.getClass().getName()).append(": ").append(s.getMessage()).append(']');
			}
		}
		return b.toString();
	}

	private static void snapshot(final Options options) {
		good.clear();
		options.webVisitVideo((name, option) -> {
			handles.put(name, option);
			good.put(name, option.get());
		});
		goodPack = activePack();
		haveGood = true;
	}

	private static String activePack() {
		return net.minecraft.client.web.shaderpack.ShaderPacks.isActive() ? net.minecraft.client.web.shaderpack.ShaderPacks.selected() : null;
	}

	/** Step 1: back to the last state that drew. Null when nothing differs. */
	private static String rollBack(final Minecraft mc) {
		if (!haveGood) {
			return null;
		}
		String pack = net.minecraft.client.web.shaderpack.ShaderPacks.selected();
		boolean packChanged = !Objects.equals(pack, goodPack);
		Map<String, Object> changed = new LinkedHashMap<>();
		for (Map.Entry<String, OptionInstance<?>> h : handles.entrySet()) {
			Object was = good.get(h.getKey());
			if (!h.getKey().equals("graphicsPreset") && !Objects.equals(h.getValue().get(), was)) {
				changed.put(h.getKey(), was);
			}
		}
		Object goodPreset = good.get("graphicsPreset");
		boolean presetChanged = !Objects.equals(mc.options.graphicsPreset().get(), goodPreset);
		if (!packChanged && changed.isEmpty() && !presetChanged) {
			return null;
		}
		System.out.println("[smp] recover: rolling back " + changed.keySet() + (presetChanged ? " preset" : "")
			+ (packChanged ? " pack " + pack + " -> " + goodPack : ""));
		if (packChanged) {
			SmpHeavy.quietly(() -> net.minecraft.client.web.shaderpack.ShaderPacks.select(goodPack));
		}
		boolean textures = false;
		for (Map.Entry<String, Object> c : changed.entrySet()) {
			setRaw(handles.get(c.getKey()), c.getValue());
			textures |= c.getKey().equals("mipmapLevels") || c.getKey().equals("maxAnisotropyBit") || c.getKey().equals("textureFiltering");
		}
		// the label last: setting it applies that preset again, which is what drew under that label (and
		// Options.webAfterPreset keeps our forced values); a Custom label applies nothing
		if (!Objects.equals(mc.options.graphicsPreset().get(), goodPreset)) {
			setRaw(mc.options.graphicsPreset(), goodPreset);
		}
		if (textures) {
			mc.updateMaxMipLevel(mc.options.mipmapLevels().get());
			mc.delayTextureReload();
		}
		if (!changed.isEmpty() || presetChanged) {
			return "Your last video change couldn't run in the browser, so it was undone.";
		}
		if (pack == null) {
			return "The game couldn't draw without the shader pack here, so " + stripZip(goodPack) + " is back on.";
		}
		if (goodPack == null) {
			return "The shader pack " + stripZip(pack) + " couldn't run here, so it was switched off.";
		}
		return "The shader pack " + stripZip(pack) + " couldn't run here, so " + stripZip(goodPack) + " is back.";
	}

	/** Step 2: no shader pack. */
	private static String packOff() {
		String pack = net.minecraft.client.web.shaderpack.ShaderPacks.selected();
		if (pack == null) {
			return null;
		}
		net.minecraft.client.web.shaderpack.ShaderPacks.select(null);
		goodPack = null;
		return "The shader pack " + stripZip(pack) + " couldn't run here, so it was switched off.";
	}

	/** Step 3: the Fast preset. */
	private static String safePreset(final Minecraft mc) {
		if (mc.options.graphicsPreset().get() == GraphicsPreset.FAST && !mc.options.improvedTransparency().get()) {
			return null;
		}
		mc.options.graphicsPreset().set(GraphicsPreset.FAST);   // applies the preset: no improved transparency (and webAfterPreset)
		return "Video settings went back to Low to keep the game running.";
	}

	@SuppressWarnings("unchecked")
	private static <T> void setRaw(final OptionInstance<T> option, final Object value) {
		if (option != null && value != null) {
			SmpPresets.put(option, (T) value);   // an open options screen's widget follows
		}
	}

	static String stripZip(final String file) {
		return file.toLowerCase(java.util.Locale.ROOT).endsWith(".zip") ? file.substring(0, file.length() - 4) : file;
	}

	private static void tell(final Minecraft mc, final String line) {
		mc.gui.hud.getChat().addClientSystemMessage(Component.literal(line).withColor(0x9AA3A8));
	}
}
