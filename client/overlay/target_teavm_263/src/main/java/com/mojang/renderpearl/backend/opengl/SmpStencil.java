// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package com.mojang.renderpearl.backend.opengl;

import net.minecraft.client.renderer.rendertype.PreparedRenderType;

/**
 * Stencil for the first-person hand (gun optics, docs/GUNS-PLAN.md § Attachments). 26.3's pipelines carry no stencil
 * state, so a render type says what it wants in its name, "smp_stencil/&lt;step&gt;/&lt;ref&gt;", and GlCommandEncoder calls
 * apply() right after it bound the pipeline. Only between begin() and end(), i.e. while the hand is drawn into the
 * depth+stencil target; the steps and their order are TaCZ's (BedrockAttachmentModel.renderScope / renderSight).
 */
public final class SmpStencil {
	public static final String PREFIX = "smp_stencil/";
	private static final int TEST = 2960, KEEP = 7680, REPLACE = 7681, INVERT = 5386;
	private static final int NEVER = 512, EQUAL = 514, GREATER = 516, GEQUAL = 518, ALWAYS = 519;

	private static final int CONSTANT_ALPHA = 32771, ONE_MINUS_CONSTANT_ALPHA = 32772;
	private static final float GLASS = 0.22f;      // how much of the glass' own colour shows

	private static boolean active, scope, cleared, thermalMask, hole;
	private static String applied;

	private SmpStencil() {
	}

	/** The hand pass starts; `magnified`: gun and arms stay out of the open lens (TaCZ: GREATER 127). */
	public static void begin(final boolean magnified) {
		active = true;
		scope = magnified;
		cleared = false;
		applied = "";
	}

	public static void end() {
		if (active) {
			active = false;
			SmpLens.off();
			GlApi.glStencilMask(255);
			GlApi.glDisable(TEST);
		}
	}

	/** SmpThermal: its mask pass draws heat sources over the world's depth (the outline pipelines have no depth test). */
	public static void thermalMask(final boolean on) {
		thermalMask = on;
	}

	/** GlCommandEncoder: this draw wants another stencil state than the last one (the pipeline may be the same). */
	static boolean changed() {
		if (!active) {
			return isHole() != hole;             // a TV hole in the world pass (SmpTv), or the first draw after one
		}
		return !want().equals(applied);
	}

	/** GlCommandEncoder, after every draw. A TV hole under a shader pack was drawn with the colour writes off (apply):
	 *  they go back on here. Left to the next pipeline bind, they stayed off through the pack's own passes whenever the
	 *  hole was the last thing drawn before them (another player in view was enough): the whole world went black. */
	static void afterDraw() {
		if (hole && holeMasked) {
			holeMasked = false;
			GlStateManager._colorMaskAll(true, true, true, true);
		}
	}

	private static boolean holeMasked;

	private static boolean isHole() {
		return net.minecraft.client.renderer.rendertype.SmpRenderTypes.SmpStencil_HOLE.equals(PreparedRenderType.webDrawing);
	}

	private static String want() {
		String name = PreparedRenderType.webDrawing;
		if (name != null && name.startsWith("text")) {     // an optic's own display: not part of the gun, never cut by its lens
			return PREFIX + "always/0";
		}
		return name != null && name.startsWith(PREFIX) ? name : "other";
	}

	static void apply() {
		if (thermalMask) {                         // TaCZ: LEQUAL with a -1/-2 bias, no depth writes; our depth is reversed
			GlStateManager._enableDepthTest();
			GlStateManager._depthFunc(GEQUAL);
			GlStateManager._depthMask(false);
			GlStateManager._polygonOffset(1, 2);
			GlStateManager._enablePolygonOffset();
			GlStateManager._disableBlend(0);
			return;
		}
		if (!active) {
			hole = isHole();
			if (hole) {                          // colour and alpha 0 (depth as the pipeline says): the canvas shows through
				if (net.minecraft.client.web.shaderpack.ShaderPacks.isActive()) {
					// a pack: depth only (SmpTvHole punches the hole after its passes). Its program may compute NaN for a
					// corner near the eye, and blending NaN by zero is still NaN in its float buffers: MakeUp went black
					GlStateManager._colorMaskAll(false, false, false, false);
					holeMasked = true;
				} else {
					GlStateManager._enableBlend(0);
					GlStateManager._blendFuncSeparate(0, 0, 0, 0);
				}
			}
			return;
		}
		String w = want();
		applied = w;
		if (!cleared) {
			cleared = true;
			GlApi.glStencilMask(255);
			GlApi.glClearStencil(0);
			GlStateManager._clear(1024);
			SmpLens.copy();
		}
		GlApi.glEnable(TEST);
		if (w.equals("other")) {                   // the gun, arms, flash, other attachments
			GlApi.glStencilFunc(scope ? GREATER : ALWAYS, scope ? 127 : 0, 255);
			GlApi.glStencilOp(KEEP, KEEP, KEEP);
			return;
		}
		int slash = w.lastIndexOf('/');
		int ref = Integer.parseInt(w.substring(slash + 1));
		switch (w.substring(PREFIX.length(), slash)) {
			case "mark" -> {                       // an eyepiece into the stencil, nothing visible
				GlApi.glStencilFunc(GREATER, ref, 255);
				GlApi.glStencilOp(KEEP, KEEP, REPLACE);
				hide();
			}
			case "circle" -> {                     // the open part of a scope's eyepiece: its bits flip
				GlApi.glStencilFunc(EQUAL, ref, 255);
				GlApi.glStencilOp(KEEP, KEEP, INVERT);
				hide();
				GlStateManager._depthFunc(ALWAYS);
			}
			case "equal" -> {
				GlApi.glStencilFunc(EQUAL, ref, 255);
				GlApi.glStencilOp(KEEP, KEEP, KEEP);
			}
			case "view" -> {                       // what the glass shows (both halves: not yet and already open)
				for (int i = 0; i < 8; i++) {
					GlStateManager._disableBlend(i);
				}
				GlStateManager._depthFunc(ALWAYS);
				GlStateManager._depthMask(false);
				GlApi.glStencilOp(KEEP, KEEP, KEEP);
				SmpLens.paint(ref);                    // both halves of the glass (the lens sets its own stencil tests)
				// a TV behind: the eyepiece covers it (alpha 1), because its picture is a moved, magnified copy of the
				// screen and the player behind the canvas can't follow that. Fully sighted in nothing is moved: the copy
				// keeps the hole's alpha, so the TV plays through the scope (it was a black lens; the 8x a black screen)
				if (!SmpLens.straightThrough()) {
					GlApi.glStencilFunc(EQUAL, ref, 255);
					SmpTvHole.lensOpaque();
					GlApi.glStencilFunc(EQUAL, ~ref & 255, 255);
					SmpTvHole.lensOpaque();
				}
				GlApi.glStencilFunc(NEVER, 0, 255);     // the draw that brought us here has nothing to add
				hide();
			}
			case "glass" -> {                      // a scope's glass, not (fully) open: a light tint over the world. It writes
				GlApi.glStencilFunc(EQUAL, ref, 255);  // depth, so the gun behind it stays out and a hand in front covers it;
				GlApi.glStencilOp(KEEP, KEEP, 0);      // ZERO: its pieces overlap, each pixel is tinted once
				GlStateManager._enableBlend(0);
				GlStateManager._blendFuncSeparate(CONSTANT_ALPHA, ONE_MINUS_CONSTANT_ALPHA, 0, 1);
				GlApi.glBlendColor(0, 0, 0, GLASS);
				if (SmpLens.sensor()) {                 // a sensor's screen: no glass colour over it, the depth still counts
					GlStateManager._colorMask(0);
				}
			}
			case "over" -> {                       // a red dot on its glass, over what stands behind it (a front post)
				GlApi.glStencilFunc(EQUAL, ref, 255);
				GlApi.glStencilOp(KEEP, KEEP, KEEP);
				GlStateManager._depthFunc(ALWAYS);
				GlStateManager._depthMask(false);
			}
			default -> {
				GlApi.glStencilFunc(ALWAYS, 0, 255);
				GlApi.glStencilOp(KEEP, KEEP, KEEP);
			}
		}
	}

	/** Neither colour nor depth (the next pipeline bind sets both again; changed() makes sure there is one). */
	private static void hide() {
		GlStateManager._colorMask(0);
		GlStateManager._depthMask(false);
	}
}
