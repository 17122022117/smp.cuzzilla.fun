// SMP: the turning player on the Skins screen. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.SkinTextureDownloader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.teavm.jso.JSBody;

/**
 * One skin of the library on the game's own player model (both layers), drawn by the game's skin renderer
 * (GuiGraphicsExtractor.skin, what PlayerSkinWidget uses). It turns slowly by itself; a drag (mouse or finger) turns it by
 * hand, and it goes on by itself a moment later. The screen keeps one view over its rebuilds and frees it on close:
 * exactly one texture exists while a skin is shown.
 */
final class SmpSkinView {
	private static final float SPIN = 24F;                 // degrees per second
	private static final long REST_MS = 1800;              // after a drag
	private static int serial, live;
	private static String published = "";

	private final Model.Simple wide, slim;
	private Identifier texture;
	private String file;
	private float rotX = -5F, rotY = 30F;
	private double dragX, dragY;
	private long lastMs, heldAt = -REST_MS;

	SmpSkinView(final Minecraft mc) {
		this.wide = new Model.Simple(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER), RenderTypes::entityTranslucent);
		this.slim = new Model.Simple(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER_SLIM), RenderTypes::entityTranslucent);
	}

	/** Shows this library file (null = nothing). The old texture goes first. */
	void show(final String next) {
		if (!java.util.Objects.equals(next, this.file)) {
			this.show(next, next == null ? null : SmpSkins.read(next));
		}
	}

	/** Shows these bytes under a name of its own (a skin that isn't in the library: SmpBrowseSkins). */
	void show(final String next, final byte[] png) {
		this.free();
		this.file = next;
		if (png == null) {
			return;
		}
		NativeImage image = null;
		try {
			image = SkinTextureDownloader.processLegacySkin(NativeImage.read(png), "skin preview");
			NativeImage registered = image;
			Identifier id = Identifier.fromNamespaceAndPath("smp", "skin_view/" + ++serial);
			Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "smp skin preview", registered));
			this.texture = id;
			live++;
		} catch (Throwable t) {
			System.out.println("[smp] skin preview: " + t);
			if (image != null) {
				image.close();
			}
		}
	}

	void free() {
		if (this.texture != null) {
			Minecraft.getInstance().getTextureManager().release(this.texture);
			this.texture = null;
			live--;
		}
		this.file = null;
		publish("{\"file\":null,\"textures\":" + live + "}");
	}

	AbstractWidget widget(final int x, final int y, final int w, final int h, final boolean slimArms) {
		return new Stage(x, y, w, h, slimArms);
	}

	private final class Stage extends AbstractWidget {
		private final boolean slimArms;

		Stage(final int x, final int y, final int w, final int h, final boolean slimArms) {
			super(x, y, w, h, Component.literal("Skin preview"));
			this.slimArms = slimArms;
		}

		@Override
		protected void extractWidgetRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
			SmpSkinView v = SmpSkinView.this;
			long now = System.currentTimeMillis();
			float dt = Math.min(0.1F, (now - v.lastMs) / 1000F);
			v.lastMs = now;
			if (now - v.heldAt >= REST_MS) {
				v.rotY = (v.rotY + SPIN * dt) % 360F;
			}
			SmpHudKit.panel(g, this.getX(), this.getY(), this.getRight(), this.getBottom());
			if (v.texture == null) {
				return;
			}
			int pad = 6, room = this.getHeight() - 2 * pad;
			// 2.125 blocks tall; turned sideways the arms reach 1 block, so a narrow stage limits the size too
			float scale = Math.min(room / 2.125F, (this.getWidth() - 2 * pad) / 1.2F);
			// the renderer fits the model to the height of its box (PlayerSkinWidget: 0.97 of it), so the box is the model's own
			// height, centred on the stage
			int box = Math.round(scale * 2.125F / 0.97F), top = this.getY() + (this.getHeight() - box) / 2;
			g.skin(this.slimArms ? v.slim : v.wide, v.texture, scale, v.rotX, v.rotY, -1.0625F,
				this.getX() + 1, top, this.getRight() - 1, top + box);
			if (SmpCarDebug.HERE) {
				publish("{\"file\":" + SmpHud.json(v.file) + ",\"slim\":" + this.slimArms + ",\"rotX\":" + v.rotX + ",\"rotY\":" + v.rotY
					+ ",\"textures\":" + live + ",\"box\":[" + this.getX() + ',' + this.getY() + ',' + this.getWidth() + ',' + this.getHeight() + "]}");
			}
		}

		@Override
		protected void onDrag(final MouseButtonEvent event, final double dx, final double dy) {
			SmpSkinView v = SmpSkinView.this;
			v.heldAt = System.currentTimeMillis();
			// from where the drag was last, not dx / dy: a finger's first one counts the way from the tap before it
			v.rotX = Mth.clamp(v.rotX - (float) (event.y() - v.dragY) * 2.5F, -50F, 50F);
			v.rotY += (float) (event.x() - v.dragX) * 2.5F;
			v.dragX = event.x();
			v.dragY = event.y();
		}

		@Override
		public void onClick(final MouseButtonEvent event, final boolean doubleClick) {
			SmpSkinView v = SmpSkinView.this;
			v.heldAt = System.currentTimeMillis();
			v.dragX = event.x();
			v.dragY = event.y();
		}

		@Override
		public void playDownSound(final net.minecraft.client.sounds.SoundManager sounds) {
		}

		@Override
		protected void updateWidgetNarration(final NarrationElementOutput output) {
		}

		@Override
		public ComponentPath nextFocusPath(final FocusNavigationEvent event) {
			return null;
		}
	}

	private static void publish(final String s) {
		if (SmpCarDebug.HERE && !s.equals(published)) {
			published = s;
			setState(s);
		}
	}

	@JSBody(params = "s", script = "window.__smpSkinView = s;")
	private static native void setState(String s);
}
