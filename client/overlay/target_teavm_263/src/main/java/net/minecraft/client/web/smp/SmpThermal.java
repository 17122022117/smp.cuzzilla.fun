// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.mojang.renderpearl.backend.opengl.SmpStencil;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Vector4f;

/**
 * Thermal sights (TaCZ ScopeThermalRenderer + the thermal half of its scope_lens shader; docs/GUNS-PLAN.md § Attachments).
 * While a thermal optic is held, every heat source (TaCZ ThermalImagingHelper: a living thing, not an armour stand,
 * alive, visible, not the player themselves) is drawn a second time as a white silhouette into a screen-sized mask,
 * tested against the world's depth so walls hide it. The eyepiece then shows the sensor picture: SmpLens paints the
 * world there with the optic's palette (white hot, black hot, ironbow), the mask making the living things hot.
 *
 * The silhouettes ride on 26.3's outline machinery: EntityRenderer marks a heat source in the alpha byte of its outline
 * colour (webHeat), SubmitNodeCollection sends those submits to its own phase, and LevelRenderer has it drawn here right
 * after the glowing outlines, with the world's depth still in place.
 *
 * Ours, not TaCZ's: the glass shows the sensor picture at the hip too (TaCZ's glass is dark until you aim, so its mask
 * is only drawn while aiming). A thermal device's screen is a screen: a normal picture there would turn into heat
 * colours halfway through raising the gun.
 */
public final class SmpThermal {
	/** TaCZ ScopeVisionMode, in its order: the shader's VisionMode. */
	static final String[] MODES = {"NORMAL", "NIGHT_VISION_GREEN", "NIGHT_VISION_WHITE", "THERMAL_WHITE_HOT", "THERMAL_BLACK_HOT",
		"THERMAL_IRONBOW"};
	private static int armed, seen;     // the thermal mode the mask is drawn for this frame / the optic drawn last frame
	private static boolean ready;
	private static TextureTarget target;

	private SmpThermal() {
	}

	static void install() {
		EntityRenderer.webHeat = SmpThermal::heat;
	}

	static int mode(final String name) {
		for (int i = 0; i < MODES.length; i++) {
			if (MODES[i].equals(name)) {
				return i;
			}
		}
		return 0;                                  // unknown or null: the ordinary lens (ScopeLensConfig)
	}

	/** SmpGunParts, drawing a first-person optic: its vision mode (the mask is drawn from the next frame on). */
	static void seen(final int mode) {
		seen = Math.max(seen, mode);
	}

	private static boolean heat(final Entity e) {
		if (armed < 3 || !(e instanceof LivingEntity) || e instanceof net.minecraft.world.entity.decoration.ArmorStand) {
			return false;
		}
		return e.isAlive() && !e.isInvisible() && !e.isSpectator() && e != Minecraft.getInstance().getCameraEntity();
	}

	/** LevelRenderer, after the outlines (the world's depth is complete): the heat sources into the mask. */
	public static void drawMask(final FeatureRenderDispatcher.PreparedFrame frame, final RenderTarget main) {
		ready = false;
		try {
			if (armed >= 3 && main.getDepthTextureView() != null) {
				if (target == null) {
					target = new TextureTarget("smp_thermal", main.width, main.height, GpuFormat.RGBA8_UNORM, null);
				} else if (target.width != main.width || target.height != main.height) {
					target.resize(main.width, main.height);
				}
				SmpStencil.thermalMask(true);
				try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "SMP thermal mask",
						target.getColorTextureView(), Optional.of(new Vector4f(0)), main.getDepthTextureView(), OptionalDouble.empty())) {
					RenderSystem.bindDefaultUniforms(pass);
					frame.webExecuteThermal(pass);
				} finally {
					SmpStencil.thermalMask(false);
				}
				ready = true;
			}
		} finally {
			armed = seen;
			seen = 0;
		}
	}

	/** The mask's GL texture, 0 while there is none this frame (the optic then shows its ordinary lens, as TaCZ's). */
	static int mask() {
		return ready && target != null && target.getColorTexture() instanceof GlTexture t ? t.glId() : 0;
	}
}
