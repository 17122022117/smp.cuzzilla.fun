// SMP: one item of somebody's open menu, ready to be drawn many times a second. Smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

/**
 * Ten players with full inventories are 270 items a frame. A flat item is two pictures and an edge of up to a hundred little
 * faces, one per pixel of its outline; on the panel that edge is a hundredth of a block thick, so it is left out. Worked out
 * once, when the slot changes.
 */
final class SmpLiveItem {
	private record Layer(Matrix4f at, int[] tints, ItemQuads quads, ItemStackRenderState.FoilType foil) {
	}

	private final ItemStackRenderState whole = new ItemStackRenderState();
	private final Layer[] layers;                                 // null: a chest, shield, head...: the model draws itself

	SmpLiveItem(final ItemStack it, final int seed) {
		Minecraft mc = Minecraft.getInstance();
		mc.getItemModelResolver().updateForTopItem(whole, it, ItemDisplayContext.GUI, mc.level, null, seed);
		Listener l = new Listener();
		whole.submit(new PoseStack(), l, 0, OverlayTexture.NO_OVERLAY, 0);
		layers = l.other ? null : l.layers.toArray(new Layer[0]);
	}

	void submit(final PoseStack ps, final SubmitNodeCollector to, final int light) {
		if (layers == null) {
			whole.submit(ps, to, light, OverlayTexture.NO_OVERLAY, 0);
			return;
		}
		for (Layer l : layers) {
			ps.pushPose();
			ps.mulPose(l.at);
			to.submitItem(ps, ItemDisplayContext.GUI, light, OverlayTexture.NO_OVERLAY, 0, l.tints, l.quads, l.foil);
			ps.popPose();
		}
	}

	/** Hears what the item would draw. Thrown away afterwards, with whatever a self-drawing model put into it. */
	private static final class Listener extends SubmitNodeStorage {
		final List<Layer> layers = new ArrayList<>();
		boolean other;

		@Override
		public SubmitNodeCollection order(final int order) {
			other = true;
			return super.order(order);
		}

		@Override
		public void submitItem(final PoseStack ps, final ItemDisplayContext context, final int light, final int overlay, final int outline, final int[] tints,
				final ItemQuads quads, final ItemStackRenderState.FoilType foil) {
			if (!quads.isEmpty()) {
				layers.add(new Layer(new Matrix4f(ps.last().pose()), tints, faces(quads), foil));
			}
		}
	}

	/** A flat item's two pictures without its edge; any other model as it is. */
	private static ItemQuads faces(final ItemQuads all) {
		List<BakedQuad> out = new ArrayList<>();
		for (BakedQuad q : all.all()) {
			if (q.direction() == Direction.NORTH || q.direction() == Direction.SOUTH) {
				for (int i = 0; i < 4; i++) {
					float x = q.position(i).x(), y = q.position(i).y();
					if (Math.min(Math.abs(x), Math.abs(x - 1)) > 0.001f || Math.min(Math.abs(y), Math.abs(y - 1)) > 0.001f) {
						return all;                                   // built from boxes
					}
				}
				if (Math.abs(q.position(0).z() - 0.5f) > 0.1f) {
					return all;                                       // a block
				}
				out.add(q);
			}
		}
		return out.isEmpty() || out.size() == all.all().size() ? all : ItemQuads.split(out);
	}
}
