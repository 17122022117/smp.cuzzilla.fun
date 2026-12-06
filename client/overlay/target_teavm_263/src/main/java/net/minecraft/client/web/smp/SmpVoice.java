// SMP proximity voice for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.teavm.jso.JSBody;

/**
 * Proximity voice, game side (docs/QOL3-PLAN.md V). Everything audio lives in client/smp-voice.js (inlined into the
 * page): this class only tells it, every frame, where the camera is and where the other players' heads are (for 3D
 * panning and the icons over heads), and bridges the Options → Voice screen to its settings.
 * Called from WebMain's frame loop (client/apply_smp.py anchored edit).
 */
public final class SmpVoice {
	private static boolean inWorld;

	private SmpVoice() {
	}

	public static void frame() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.level == null || mc.player == null || mc.gameRenderer == null) {
			if (inWorld) {
				pose(null);
				inWorld = false;
			}
			return;
		}
		inWorld = true;
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 c = cam.position();
		StringBuilder sb = new StringBuilder(160 + 48 * mc.level.players().size());
		sb.append("{\"me\":\"").append(json(mc.player.getScoreboardName()))
			.append("\",\"x\":").append(r(c.x)).append(",\"y\":").append(r(c.y)).append(",\"z\":").append(r(c.z))
			.append(",\"yaw\":").append(r(cam.yRot())).append(",\"pitch\":").append(r(cam.xRot()))
			.append(",\"fov\":").append(mc.options.fov().get())
			.append(",\"hidden\":").append(mc.gui.hud.isHidden())
			.append(",\"screen\":").append(mc.gui.screen() != null)
			.append(",\"dead\":").append(mc.player.isDeadOrDying())
			.append(",\"p\":[");
		boolean first = true;
		for (AbstractClientPlayer p : mc.level.players()) {
			if (p == mc.player) {
				continue;
			}
			if (!first) {
				sb.append(',');
			}
			first = false;
			sb.append("[\"").append(json(p.getScoreboardName())).append("\",").append(r(p.getX())).append(',')
				.append(r(p.getY() + p.getBbHeight())).append(',').append(r(p.getZ())).append(']');
		}
		sb.append("]}");
		pose(sb.toString());
	}

	private static String r(final double v) {
		return Double.toString(Math.round(v * 100.0) / 100.0);
	}

	@JSBody(params = {"s"}, script = "if (window.__smpVoice) { window.__smpVoice.pose(s); }")
	private static native void pose(String s);

	// ------------------------------------------------------------------ settings bridge (SmpVoiceScreen)

	@JSBody(params = {"k"}, script = "try { var v = window.__smpVoice ? window.__smpVoice.get(k) : null;"
		+ " return v === null || v === undefined ? '' : String(v); } catch (e) { return ''; }")
	static native String get(String key);

	@JSBody(params = {"k", "v"}, script = "if (window.__smpVoice) { window.__smpVoice.set(k, v); }")
	static native void set(String key, String value);

	/** Mic input level 0..1 (for the activation threshold meter); 0 without a mic. */
	@JSBody(script = "return window.__smpVoice ? window.__smpVoice.level() : 0;")
	static native double level();

	/** "talking", "idle", "muted", "deafened", "nomic", "off". */
	@JSBody(script = "return window.__smpVoice ? window.__smpVoice.state() : 'off';")
	static native String state();

	/** Ask for the microphone now (a click in the screen is the user gesture browsers want). */
	@JSBody(script = "if (window.__smpVoice) { window.__smpVoice.askMic(); }")
	static native void askMic();

	/** Options: "Skins & Voice..." opens a small hub (one button slot in the vanilla Options grid). */
	public static LayoutElement optionsButton(final Screen parent) {
		return Button.builder(Component.literal("Skins & Voice..."),
			b -> Minecraft.getInstance().gui.setScreen(new SmpVoiceScreen.Hub(parent))).width(150).build();
	}

	/** A name inside a JSON string: quotes, backslashes and control characters escaped (an NPC can be called anything). */
	private static String json(final String s) {
		StringBuilder b = new StringBuilder(s.length() + 8);
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"' || c == '\\') {
				b.append('\\').append(c);
			} else if (c < 0x20) {
				b.append(String.format("\\u%04x", (int) c));
			} else {
				b.append(c);
			}
		}
		return b.toString();
	}
}
