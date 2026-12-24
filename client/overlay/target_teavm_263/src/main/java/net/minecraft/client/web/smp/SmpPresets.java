// SMP: browser-tuned graphics presets (owner 12-23). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Options;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.server.level.ParticleStatus;

/**
 * Vanilla's presets are tuned for desktop PCs (Fast 8 chunks, Fancy 16, Fabulous! 32 + Improved Transparency). Ours keep
 * the slider and its slots but read Low / Medium / High (Options caption patch) with values a browser holds smoothly
 * (measured: docs/DECISIONS.md § Graphics presets). Low is exactly webcraft's first-run "fast defaults", so a new player
 * starts on a named preset. High is 12 chunks: the smp's normal per-player view distance (view-distance branch:
 * floor 8, normal 12, ceiling 16; the side servers send 6-8), within what the browser holds (DECISIONS). Runs right after vanilla applied its own values (Options.webAfterPreset, under its preset guard: the label
 * stays), on every preset change and at every boot (Minecraft applies the saved preset in its constructor).
 * The Render Distance slider itself is unchanged; presets only set starting values.
 */
public final class SmpPresets {
	private SmpPresets() {
	}

	public static void install() {
		Options.webAfterPreset = SmpPresets::apply;
		SmpHeavy.install();   // a phone asks before High or a shader pack (owner 12-24)
	}

	static void apply(final Options o) {
		GraphicsPreset p = o.graphicsPreset().get();
		switch (p) {
			case FAST -> set(o, 4, 5, false, CloudStatus.OFF, 64, ParticleStatus.MINIMAL, 1, false, 0.5, 0, false, 5, 0);
			case FANCY -> set(o, 6, 6, true, CloudStatus.FAST, 64, ParticleStatus.DECREASED, 2, true, 0.75, 2, true, 7, 1);
			case FABULOUS -> set(o, 12, 6, true, CloudStatus.FANCY, 64, ParticleStatus.ALL, 4, true, 1.0, 5, true, 10, 2);
			default -> {
			}
		}
		SmpLock.forced(o);   // V-Sync, chunk priority
	}

	private static void set(final Options o, final int view, final int simulation, final boolean ao, final CloudStatus clouds,
			final int cloudRange, final ParticleStatus particles, final int mipmaps, final boolean shadows, final double entityDistance,
			final int menuBlur, final boolean cutoutLeaves, final int weatherRadius, final int biomeBlend) {
		put(o.renderDistance(), view);
		put(o.simulationDistance(), simulation);
		put(o.ambientOcclusion(), ao);
		put(o.cloudStatus(), clouds);
		put(o.cloudRange(), cloudRange);
		put(o.particles(), particles);
		put(o.mipmapLevels(), mipmaps);
		put(o.entityShadows(), shadows);
		put(o.entityDistanceScaling(), entityDistance);
		put(o.menuBackgroundBlurriness(), menuBlur);
		put(o.cutoutLeaves(), cutoutLeaves);
		put(o.improvedTransparency(), false);   // never from a preset: heavy in a browser (and hidden)
		put(o.weatherRadius(), weatherRadius);
		put(o.maxAnisotropyBit(), 1);
		put(o.textureFiltering(), TextureFilteringMethod.RGSS);
		put(o.biomeBlendRadius(), biomeBlend);
	}

	/** Like vanilla's GraphicsPreset.set: the open Video Settings screen's widget shows the new value too (else its
	 *  slider keeps vanilla's value and writes it back when the screen closes: Custom, 32 chunks). */
	static <T> void put(final net.minecraft.client.OptionInstance<T> option, final T value) {
		SmpHeavy.quietly(() -> option.set(value));   // ours, never the player's: never asks (SmpHeavy)
		net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
		if (mc != null && mc.gui != null && mc.gui.screen() instanceof net.minecraft.client.gui.screens.options.OptionsSubScreen screen) {
			screen.resetOption(option);
		}
	}
}
