// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.renderer.texture.AbstractTexture;

/**
 * A car texture with mip levels, the way vanilla does terrain: nearest up close (the pixel look is the plain texture's),
 * nearest mip levels further off, at most 4 below the full size (vanilla's limit), so a car 40 blocks away doesn't
 * shimmer. The packs' textures are atlases of UV islands with clear gaps between them: each smaller level is an
 * alpha-weighted average, so the clear gaps never darken or tint an island's edge.
 */
final class SmpCarTexture extends AbstractTexture {
	static final int MIPS = 4;

	SmpCarTexture(final String label, final NativeImage img) {
		this(label, img, FilterMode.NEAREST);
	}

	SmpCarTexture(final String label, final NativeImage img, final FilterMode filter) {
		int w = img.getWidth(), h = img.getHeight(), levels = 1;
		while (levels <= MIPS && (w >> levels) > 0 && (h >> levels) > 0) {
			levels++;
		}
		GpuDevice dev = RenderSystem.getDevice();
		this.texture = dev.createTexture(() -> label, 5, GpuFormat.RGBA8_UNORM, w, h, 1, levels);
		this.textureView = dev.createTextureView(this.texture);
		this.sampler = RenderSystem.getSamplerCache().getRepeat(filter, true);
		var enc = dev.createCommandEncoder();
		NativeImage cur = img;
		enc.writeToTexture(this.texture, cur, 0, 0, 0, 0);
		for (int level = 1; level < levels; level++) {
			NativeImage next = half(cur);
			enc.writeToTexture(this.texture, next, level, 0, 0, 0);
			if (cur != img) {
				cur.close();
			}
			cur = next;
		}
		if (cur != img) {
			cur.close();
		}
		img.close();
	}

	/** Half the size: each texel the alpha-weighted mean of four (alpha is the top byte whatever the channel order). */
	static NativeImage half(final NativeImage src) {
		int w = src.getWidth(), h = src.getHeight(), w2 = Math.max(1, w >> 1), h2 = Math.max(1, h >> 1);
		NativeImage out = new NativeImage(w2, h2, false);
		for (int y = 0; y < h2; y++) {
			for (int x = 0; x < w2; x++) {
				out.setPixel(x, y, mean(src.getPixel(2 * x, 2 * y), src.getPixel(Math.min(w - 1, 2 * x + 1), 2 * y),
					src.getPixel(2 * x, Math.min(h - 1, 2 * y + 1)), src.getPixel(Math.min(w - 1, 2 * x + 1), Math.min(h - 1, 2 * y + 1))));
			}
		}
		return out;
	}

	/** The cut-out: the car shaders discard texels below this alpha (0.1). */
	static final int CUT = 26;

	/**
	 * One coarser texel from four, keeping what the cut-out draws: drawn (alpha at the cut or more) when at least two of
	 * the four were drawn, with their mean alpha and their alpha-weighted colour; otherwise kept under the cut (a
	 * blended overlay keeps its faint alpha, a cut-out draws nothing). A plain mean would draw a texel where one of four
	 * was drawn (0.25 over the cut) and bleed a window frame's colour across the see-through pane far away.
	 */
	static int mean(final int... px) {
		int solid = 0;
		for (int p : px) {
			if (p >>> 24 >= CUT) {
				solid++;
			}
		}
		long a = 0, c0 = 0, c1 = 0, c2 = 0, all = 0;
		long p0 = 0, p1 = 0, p2 = 0;
		int used = 0;
		for (int p : px) {
			int al = p >>> 24;
			all += al;
			if (solid >= 2 && al < CUT) {
				continue;                                  // drawn: the drawn ones speak
			}
			used++;
			a += al;
			c0 += (long) (p >> 16 & 255) * al;
			c1 += (long) (p >> 8 & 255) * al;
			c2 += (long) (p & 255) * al;
			p0 += p >> 16 & 255;
			p1 += p >> 8 & 255;
			p2 += p & 255;
		}
		long r, g, b;
		if (a > 0) {
			r = (c0 + a / 2) / a;
			g = (c1 + a / 2) / a;
			b = (c2 + a / 2) / a;
		} else {
			r = (p0 + used / 2) / used;
			g = (p1 + used / 2) / used;
			b = (p2 + used / 2) / used;
		}
		int n = px.length;
		long alpha = solid >= 2 ? (a + used / 2) / used : Math.min(CUT - 1, (all + n / 2) / n);
		return (int) alpha << 24 | (int) r << 16 | (int) g << 8 | (int) b;
	}
}
