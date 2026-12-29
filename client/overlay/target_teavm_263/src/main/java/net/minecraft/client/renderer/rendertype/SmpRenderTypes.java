// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.renderer.rendertype;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** entityCutoutCull (what TaCZ draws with) under a name that carries a stencil step, see SmpStencil. RenderType.create
 *  isn't public: hence this package. Same pipeline as vanilla's, so nothing new to compile. */
public final class SmpRenderTypes {
	private static final Map<String, RenderType> CACHE = new HashMap<>();

	private SmpRenderTypes() {
	}

	/** A TV screen's hole in the world (SmpTv): drawn with the entities, depth tested, colour + alpha 0 (SmpStencil). */
	public static RenderType tvHole() {
		return CACHE.computeIfAbsent(SmpStencil_HOLE, k -> RenderType.create(SmpStencil_HOLE,
			RenderSetup.builder(RenderPipelines.ENTITY_CUTOUT)
				.withTexture("Sampler0", net.minecraft.resources.Identifier.withDefaultNamespace("textures/block/white_concrete.png"))
				.useLightmap().useOverlay().createRenderSetup()));
	}

	public static final String SmpStencil_HOLE = "smp_tv/hole";

	/** A base border's wall (SmpWalls): vanilla's text pipeline without writing depth. */
	public static RenderType wall(final Identifier white) {
		return CACHE.computeIfAbsent("smp_text_wall", k -> RenderType.create(k, RenderSetup.builder(RenderPipeline.builder()
				.withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
				.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0)
				.withBindGroupLayout(BindGroupLayouts.FOG).withBindGroupLayout(BindGroupLayouts.SAMPLER2)
				.withVertexShader("core/text").withFragmentShader("core/text")
				.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_LIGHTMAP_COLOR).withPrimitiveTopology(PrimitiveTopology.QUADS)
				.withLocation("pipeline/" + k).withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
				.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).build())
			.withTexture("Sampler0", white).useLightmap().createRenderSetup()));
	}

	/** step: mark, circle, equal, always. */
	public static RenderType stencil(final String step, final int ref, final Identifier texture) {
		String name = "smp_stencil/" + step + "/" + ref;
		return CACHE.computeIfAbsent(name + " " + texture, k -> RenderType.create(name,
			RenderSetup.builder(RenderPipelines.ENTITY_CUTOUT_CULL).withTexture("Sampler0", texture).useLightmap().useOverlay()
				.createRenderSetup()));
	}

	// ------------------------------------------------------------------------------------------------ cars (SmpCars)
	/** Car paint and parts: cut-out like entityCutoutCull; layer k > 0 = a decal, pulled towards the eye with polygon offset
	 *  (depth is reversed here: positive is nearer). */
	public static final int CAR_CUTOUT = 0;
	/** Blended over the car (mud, frost, the glass over a lamp). */
	public static final int CAR_TRANSLUCENT = 1;
	/** A lit lamp: full bright, over the lamp it belongs to. */
	public static final int CAR_LIT = 2;
	/** Flares and beams: added to what is behind them, no depth written, seen from both sides. */
	public static final int CAR_GLOW = 3;
	private static final Map<String, RenderPipeline> CAR_PIPELINES = new HashMap<>();
	private static final Map<Identifier, RenderType[]> CAR_TYPES = new HashMap<>();
	private static final int CAR_LAYERS = 10;       // a gauge has up to 8 pieces

	public static RenderType car(final int kind, final int layer, final Identifier texture) {
		RenderType[] have = CAR_TYPES.computeIfAbsent(texture, k -> new RenderType[4 * CAR_LAYERS]);
		int at = kind * CAR_LAYERS + Math.min(layer, CAR_LAYERS - 1);
		if (have[at] == null) {
			have[at] = carType(kind, at % CAR_LAYERS, texture);
		}
		return have[at];
	}

	private static RenderType carType(final int kind, final int layer, final Identifier texture) {
		// webcraft's shader pack runtime picks the pack's program by the pipeline's name: "translucent" and "eyes" count
		String name = "smp_car_" + new String[] {"cutout", "translucent", "eyes_lit", "eyes_glow"}[kind] + (layer > 0 ? "_" + layer : "");
		RenderPipeline p = kind == CAR_CUTOUT && layer == 0 ? RenderPipelines.ENTITY_CUTOUT_CULL
			: CAR_PIPELINES.computeIfAbsent(name, k -> carPipeline(k, kind, layer));
		RenderSetup.RenderSetupBuilder b = RenderSetup.builder(p).withTexture("Sampler0", texture);
		if (kind <= CAR_TRANSLUCENT) {
			b.useLightmap().useOverlay();
		}
		if (kind == CAR_TRANSLUCENT) {
			b.setOitPipelines(RenderPipelines.OIT_ENTITY_CULL).sortOnUpload();
		} else if (kind >= CAR_LIT) {
			b.setOitPipelines(RenderPipelines.OIT_EYES);
		}
		return RenderType.create(name, b.createRenderSetup());
	}

	/** Vanilla's entity_cutout_cull / entity_translucent_cull / eyes (RenderPipelines' snippets are private), with an offset. */
	private static RenderPipeline carPipeline(final String name, final int kind, final int layer) {
		RenderPipeline.Builder b = RenderPipeline.builder()
			.withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.FOG)
			.withVertexShader("core/entity").withFragmentShader("core/entity")
			.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
			.withVertexBinding(0, DefaultVertexFormat.ENTITY).withPrimitiveTopology(PrimitiveTopology.QUADS)
			.withLocation("pipeline/" + name)
			.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, kind == CAR_CUTOUT, layer, layer));
		if (kind <= CAR_TRANSLUCENT) {
			b.withBindGroupLayout(BindGroupLayouts.LIGHTING).withBindGroupLayout(BindGroupLayouts.SAMPLER2)
				.withShaderDefine("ALPHA_CUTOUT", 0.1F).withBindGroupLayout(BindGroupLayouts.SAMPLER1);
		} else {
			b.withShaderDefine("EMISSIVE").withShaderDefine("NO_OVERLAY").withShaderDefine("NO_CARDINAL_LIGHTING");
		}
		if (kind == CAR_GLOW) {
			b.withCull(false);
		}
		return b.withColorTargetState(kind == CAR_CUTOUT ? ColorTargetState.DEFAULT
			: new ColorTargetState(kind == CAR_GLOW ? BlendFunction.LIGHTNING : BlendFunction.TRANSLUCENT)).build();
	}
}
