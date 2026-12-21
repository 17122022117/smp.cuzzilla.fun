// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.renderer.rendertype;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** entityCutoutCull (what TaCZ draws with) under a name that carries a stencil step, see SmpStencil. RenderType.create
 *  isn't public: hence this package. Same pipeline as vanilla's, so nothing new to compile. */
public final class SmpRenderTypes {
	private static final Map<String, RenderType> CACHE = new HashMap<>();

	private SmpRenderTypes() {
	}

	/** step: mark, circle, equal, always. */
	public static RenderType stencil(final String step, final int ref, final Identifier texture) {
		String name = "smp_stencil/" + step + "/" + ref;
		return CACHE.computeIfAbsent(name + " " + texture, k -> RenderType.create(name,
			RenderSetup.builder(RenderPipelines.ENTITY_CUTOUT_CULL).withTexture("Sampler0", texture).useLightmap().useOverlay()
				.createRenderSetup()));
	}
}
