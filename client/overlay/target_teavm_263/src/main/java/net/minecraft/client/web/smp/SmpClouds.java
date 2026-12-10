// SMP: vanilla clouds under a shader pack (WebGL). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.GameRenderer;

/**
 * 26.3's vanilla clouds are a vertex-less pipeline; webcraft's WebGL shader-pack runtime can't route them through the
 * pack's gbuffers_clouds (how packs hide or restyle them), so they'd be drawn raw into the pack's buffers: a flat grey,
 * flickering plane on top of the pack's own clouds, at extra cost. While a pack is active on WebGL, the frame's copy
 * of the option reads OFF; the saved option is untouched, so turning the pack off brings vanilla clouds back.
 * The WebGPU runtime routes clouds to gbuffers_clouds itself, so it is left alone.
 */
public final class SmpClouds {
	private SmpClouds() {
	}

	public static void install() {
		GameRenderer.webCloudFilter = SmpClouds::filter;
	}

	static CloudStatus filter(CloudStatus chosen) {
		if (chosen != CloudStatus.OFF && net.minecraft.client.web.shaderpack.ShaderPacks.isActive()
			&& !com.mojang.blaze3d.webgpu.WebGpuBackend.live()) {
			return CloudStatus.OFF;
		}
		return chosen;
	}

	private static int handTick;

	/**
	 * Dynamic lights (owner 2026-12-10): packs with handheld lighting (Complementary, Miniature: they read
	 * heldBlockLightValue) light this player's own torch themselves; the page reports it with the input badge
	 * (smp-guard /input "handlight") so the server doesn't send this player its fake light for their own hand too.
	 */
	public static void handLightFrame() {
		if (++handTick % 60 != 0) {
			return;
		}
		String sel = net.minecraft.client.web.shaderpack.ShaderPacks.selected();
		boolean on = net.minecraft.client.web.shaderpack.ShaderPacks.isActive() && sel != null
			&& (sel.startsWith("Complementary") || sel.toLowerCase(java.util.Locale.ROOT).startsWith("miniature"));
		setHandLight(on);
	}

	@org.teavm.jso.JSBody(params = "on", script = "window.__smpHandLight = !!on;")
	private static native void setHandLight(boolean on);
}
