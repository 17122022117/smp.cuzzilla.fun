// SMP: a base border's walls (BaseBorder) let the water behind them through.
// Part of the smp overlay, not upstream.
package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import org.joml.Matrix4f;
import org.teavm.jso.JSBody;

/**
 * The walls are text displays: only their background shows, as high as the world. Vanilla draws text backgrounds before the
 * water and writes their depth, so all water, ice and glass behind a wall was left out. A wall tints and writes no depth.
 */
public final class SmpWalls {
	/** Blocks. A wall is as high as the world (256 or 384); the highest text on our server is about 3 (test_border_water.py). */
	static final float HIGH = 64;

	private static int drawn;

	private SmpWalls() {
	}

	/** Any other text background is left to vanilla: false. */
	public static boolean draw(final SubmitNodeCollection to, final PoseStack ps, final float x0, final float y0, final float x1, final float y1,
			final int color, final int light) {
		Matrix4f m = ps.last().pose();
		float up = (float) Math.sqrt(m.m10() * m.m10() + m.m11() * m.m11() + m.m12() * m.m12());
		if (up * Math.abs(y1 - y0) < HIGH) {
			return false;
		}
		to.submitCustomGeometry(ps, SmpRenderTypes.wall(SmpCarPack.white()), (pose, vc) -> {        // the corners in vanilla's order: seen from the front only
			vc.addVertex(pose, x0, y0, 0).setColor(color).setUv(0.5f, 0.5f).setLight(light);
			vc.addVertex(pose, x0, y1, 0).setColor(color).setUv(0.5f, 0.5f).setLight(light);
			vc.addVertex(pose, x1, y1, 0).setColor(color).setUv(0.5f, 0.5f).setLight(light);
			vc.addVertex(pose, x1, y0, 0).setColor(color).setUv(0.5f, 0.5f).setLight(light);
		});
		publish(++drawn);
		return true;
	}

	/** Tests: how many walls were drawn so far. */
	@JSBody(params = "n", script = "window.__smpWalls = n;")
	private static native void publish(int n);
}
