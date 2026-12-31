// SMP cars: drift together (docs/DRIFT-PLAN.md § Drift together). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * The others on a shared drift map: over each car, above its driver's name, what the slide it is in is worth right now, in the colour the
 * same number has on its driver's own screen; banked points stay a moment in gold, lost ones just go. The numbers are the server's
 * (smp:qol 24, RaceGame), a few times a second. Only the number: the line of hype is the driver's own.
 */
final class SmpDriftOthers {
	private static final double FAR = 90, BANKED = 1.2, FORGET = 3;
	private static final int GOLD = 0xFFD75E;

	private static final class Over {
		int points, rgb;
		boolean sliding;
		double at, bankedAt = Double.NEGATIVE_INFINITY;
		/** The text as it was laid out last. */
		int laid = -1, width;
		FormattedCharSequence text;
	}

	private static final Map<Integer, Over> OVER = new HashMap<>();
	/** For the tests: car, points drawn last frame. */
	static String drawn = "{}";

	private SmpDriftOthers() {
	}

	static void reset() {
		OVER.clear();
	}

	static void gone(final int car) {
		OVER.remove(car);
	}

	/** byte n, n × (int car, int points, int colour, byte flags: 1 sliding, 2 just banked; 0 = nothing over it). */
	static void received(final DataInputStream in) throws IOException {
		double now = SmpCarNet.now();
		for (int n = in.readByte(); n > 0; n--) {
			int car = in.readInt(), points = in.readInt(), rgb = in.readInt(), flags = in.readByte();
			if (flags == 0) {
				OVER.remove(car);
				continue;
			}
			Over o = OVER.computeIfAbsent(car, k -> new Over());
			o.points = points;
			o.sliding = (flags & 1) != 0;
			o.rgb = o.sliding ? rgb : GOLD;
			o.at = now;
			if (!o.sliding) {
				o.bankedAt = now;
			}
		}
	}

	/** After the cars, once a frame. */
	static void submit(final SubmitNodeCollector to, final CameraRenderState cam, final int own) {
		if (OVER.isEmpty()) {
			drawn = "{}";
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		double now = SmpCarNet.now();
		OVER.values().removeIf(o -> o.sliding ? now - o.at > FORGET : now - o.bankedAt > BANKED);
		StringBuilder sb = SmpCarDebug.HERE ? new StringBuilder("{") : null;
		if (!mc.gui.hud.isHidden()) {
			for (Map.Entry<Integer, Over> e : OVER.entrySet()) {
				SmpCars.Car c = e.getKey() == own ? null : SmpCars.get(e.getKey());
				Over o = e.getValue();
				if (c == null || c.def() == null || o.points < 1) {
					continue;
				}
				double x = c.x - cam.pos.x, y = c.y + c.def().max[1] + 1.35 - cam.pos.y, z = c.z - cam.pos.z, away = Math.sqrt(x * x + y * y + z * z);
				if (away > FAR) {
					continue;
				}
				Font font = mc.font;
				if (o.laid != o.points) {
					o.laid = o.points;
					o.text = Component.literal(String.format(Locale.ROOT, "%,d", o.points)).getVisualOrderText();
					o.width = font.width(o.text);
				}
				PoseStack pose = new PoseStack();
				pose.translate(x, y, z);
				pose.rotate(cam.orientation);
				// (a little larger with the distance: still to be read from the other end of a bend)
				float k = 0.04F * (float) Math.max(1, Math.min(3, away / 14));
				pose.scale(k, -k, k);
				to.submitTextBackground(pose, -o.width / 2.0F - 2, -10, o.width / 2.0F + 2, 1, 0x50000000, Font.DisplayMode.NORMAL, 15728880);
				to.submitText(pose, -o.width / 2.0F, -9, o.text, false, Font.DisplayMode.POLYGON_OFFSET, 15728880, 0xFF000000 | o.rgb, 0, 0);
				if (sb != null) {
					sb.append(sb.length() > 1 ? "," : "").append('"').append(e.getKey()).append("\":{\"points\":").append(o.points).append(",\"sliding\":").append(o.sliding).append('}');
				}
			}
		}
		if (sb != null) {
			drawn = sb.append('}').toString();
		}
	}
}
