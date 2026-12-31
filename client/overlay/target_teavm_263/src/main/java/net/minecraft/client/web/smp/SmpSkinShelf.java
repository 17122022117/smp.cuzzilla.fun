// SMP: many turning players in one picture, for the Browse screen's cards. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Unit;
import org.jspecify.annotations.Nullable;

/**
 * The game draws one skin at a time into a picture of its own (GuiGraphicsExtractor.skin): a second one in the same frame would paint over
 * the first. This is the same model in the same light, but all skins of a page stand in one picture, each in a cell of its own, and a cell
 * is drawn again only when its skin turns: on a phone, where only the chosen one does, scrolling just puts the finished cells elsewhere
 * (drawing them all again was the largest part of a frame, measured 2026-12-31). A phone's cells are a little coarser ({@link #MOST}), and
 * the picture is given back when the screen closes.
 */
final class SmpSkinShelf {
	private static final int MOST = 1_200_000;
	private final Model.Simple wide, slim;
	private List<Doll> dolls = new ArrayList<>();

	SmpSkinShelf(final Minecraft mc) {
		this.wide = new Model.Simple(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER), RenderTypes::entityTranslucent);
		this.slim = new Model.Simple(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER_SLIM), RenderTypes::entityTranslucent);
	}

	/** One player in its box ({@code w} x {@code h} from {@code x}, {@code y}), GUI pixels, degrees. */
	private record Doll(Model.Simple model, Identifier texture, int x, int y, int w, int h, float turn) {
		float size() {
			return Math.min((this.h - 8) / 2.125F, (this.w - 8) / 1.2F);   // GUI pixels per block
		}

		/** How wide its cell is: the box is wider than a player, however it is turned. Odd or even like the box: the middle stays the middle. */
		int cellW() {
			int c = Math.min(this.w, (int) Math.ceil(this.size() * 1.2F) + 4);
			return c + (this.w - c) % 2;
		}
	}

	/** Puts a skin into this box, on the next {@link #draw}. All boxes of a page are of one size. */
	void add(final Identifier texture, final boolean slimArms, final int x, final int y, final int w, final int h, final float turn) {
		this.dolls.add(new Doll(slimArms ? this.slim : this.wide, texture, x, y, w, h, turn));
	}

	/** All of them, cut off at the page's edges. {@code room}: how many can be in sight at once. */
	void draw(final int width, final int y0, final int y1, final int room) {
		if (!this.dolls.isEmpty()) {
			Minecraft.getInstance().gameRenderer.gameRenderState().guiRenderState.addPicturesInPictureState(
				new Page(this.dolls, room, 0, y0, width, y1, new ScreenRectangle(0, y0, width, y1 - y0)));
			this.dolls = new ArrayList<>();
		}
	}

	static void free() {
		if (Pip.instance != null) {
			Pip.instance.release();
		}
	}

	private record Page(List<Doll> dolls, int room, int x0, int y0, int x1, int y1, @Nullable ScreenRectangle bounds) implements PictureInPictureRenderState {
		@Override
		public float scale() {
			return 1F;
		}

		@Override
		public @Nullable ScreenRectangle scissorArea() {
			return null;
		}
	}

	/** Registered in GameRenderer (apply_smp.py). */
	static final class Pip extends PictureInPictureRenderer<Page> {
		private static @Nullable Pip instance;
		private static final float TILT = -5F;

		/** Where a skin stands in the picture, and how it was turned when it was drawn. */
		private static final class Cell {
			Identifier texture;
			Model.Simple model;
			float turn;
			long seen;
		}

		private final Projection projection = new Projection();
		private final SubmitNodeStorage nodes = new SubmitNodeStorage();
		private @Nullable ProjectionMatrixBuffer projectionBuffer;
		private @Nullable GpuTexture color, depth;
		private @Nullable GpuTextureView colorView, depthView;
		private Cell[] cells = new Cell[0];
		private int perRow, cellW, cellH;                       // pixels
		private long frame;
		/** For the tests: how many skins were drawn, ever. */
		static long drawn;

		Pip() {
			instance = this;
		}

		@Override
		public void prepare(final Page p, final GuiRenderState gui, final FeatureRenderDispatcher dispatcher, final int guiScale) {
			Doll first = p.dolls().get(0);
			int gw = first.cellW(), gh = first.h();
			double k = guiScale, area = k * k * (p.x1() - p.x0()) * (p.y1() - p.y0());
			if (SmpHeavy.lowMemory() && area > MOST) {
				k *= Math.sqrt(MOST / area);
			}
			this.textures(Math.max(1, (int) Math.round(gw * k)), Math.max(1, (int) Math.round(gh * k)), Math.max(p.room(), p.dolls().size()));
			this.frame++;
			int n = p.dolls().size();
			int[] at = new int[n];
			List<Integer> stale = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				at[i] = this.cellOf(p.dolls().get(i));
			}
			for (int i = 0; i < n; i++) {
				Doll d = p.dolls().get(i);
				if (at[i] < 0) {
					at[i] = this.free();
				}
				Cell c = this.cells[at[i]];
				if (c.texture != d.texture() || c.model != d.model() || c.turn != d.turn()) {
					stale.add(i);
				}
				c.texture = d.texture();
				c.model = d.model();
				c.turn = d.turn();
				c.seen = this.frame;
			}
			if (!stale.isEmpty()) {
				this.paint(p.dolls(), at, stale, dispatcher, k);
			}
			int w = this.color.getWidth(0), h = this.color.getHeight(0);
			TextureSetup setup = TextureSetup.singleTexture(this.colorView,
				RenderSystem.getSamplerCache().getClampToEdge(k < guiScale ? FilterMode.LINEAR : FilterMode.NEAREST));
			for (int i = 0; i < n; i++) {
				Doll d = p.dolls().get(i);
				int cx = at[i] % this.perRow * this.cellW, cy = at[i] / this.perRow * this.cellH, x = d.x() + (d.w() - gw) / 2;
				gui.addBlitToCurrentLayer(new BlitRenderState(RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA, setup, p.pose(), x, d.y(), x + gw, d.y() + gh,
					(float) cx / w, (float) (cx + this.cellW) / w, 1F - (float) cy / h, 1F - (float) (cy + this.cellH) / h, -1, p.bounds(), null));
			}
		}

		/** The cell this skin already has, or -1. */
		private int cellOf(final Doll d) {
			for (int i = 0; i < this.cells.length; i++) {
				if (d.texture() == this.cells[i].texture) {
					this.cells[i].seen = this.frame;
					return i;
				}
			}
			return -1;
		}

		/** The cell nobody has looked at for longest. */
		private int free() {
			int best = 0;
			for (int i = 1; i < this.cells.length; i++) {
				if (this.cells[i].seen < this.cells[best].seen) {
					best = i;
				}
			}
			return best;
		}

		private void paint(final List<Doll> dolls, final int[] at, final List<Integer> stale, final FeatureRenderDispatcher dispatcher, final double k) {
			int w = this.color.getWidth(0), h = this.color.getHeight(0);
			GpuDevice device = RenderSystem.getDevice();
			if (stale.size() == dolls.size()) {                     // all of them (a computer): one clearing for the whole picture
				for (Cell c : this.cells) {
					if (c.seen < this.frame) {
						c.texture = null;
					}
				}
				device.createCommandEncoder().clearColorAndDepthTextures(this.color, GuiRenderer.CLEAR_COLOR, this.depth, 0.0);
			} else {
				for (int i : stale) {                               // (counted from the picture's lower edge)
					device.createCommandEncoder().clearColorAndDepthTextures(this.color, GuiRenderer.CLEAR_COLOR, this.depth, 0.0,
						at[i] % this.perRow * this.cellW, h - (at[i] / this.perRow + 1) * this.cellH, this.cellW, this.cellH, 0);
				}
			}
			this.projection.setupOrtho(-1000F, 1000F, w, h, true);
			RenderSystem.setProjectionMatrix(this.projectionBuffer.getBuffer(this.projection), ProjectionType.ORTHOGRAPHIC);
			Minecraft.getInstance().gameRenderer.lighting().setupFor(Lighting.Entry.PLAYER_SKIN);
			PoseStack pose = new PoseStack();
			for (int i : stale) {
				Doll d = dolls.get(i);
				float s = (float) (d.size() * k);
				pose.pushPose();
				// as GuiSkinRenderer: the model hangs 1.601 above its feet, and it is turned around its middle, 1.0625 above them
				pose.translate((at[i] % this.perRow + 0.5F) * this.cellW, (at[i] / this.perRow + 0.5F) * this.cellH, 0F);
				pose.scale(s, s, -s);
				pose.rotateDegrees(Axis.XP, -TILT);
				pose.rotateDegrees(Axis.YP, -d.turn());
				pose.translate(0F, 1.0625F - 1.601F, 0F);
				this.nodes.submitModel(d.model(), Unit.INSTANCE, pose, d.texture(), 15728880, OverlayTexture.NO_OVERLAY, 0);
				pose.popPose();
				drawn++;
			}
			try (FeatureRenderDispatcher.PreparedFrame prepared = dispatcher.prepareFrame(this.nodes);
					RenderPass pass = device.createCommandEncoder().createRenderPass(() -> "Skins to browse", this.colorView, Optional.empty(),
						this.depthView, OptionalDouble.empty())) {
				RenderSystem.bindDefaultUniforms(pass);
				FeatureRenderDispatcher.renderAllFeatures(pass, prepared);
			}
		}

		/** A picture with room for this many cells; what is in it stays as long as nothing changes. */
		private void textures(final int w, final int h, final int room) {
			if (this.color != null && this.cellW == w && this.cellH == h && this.cells.length >= room) {
				return;
			}
			this.release();
			this.cellW = w;
			this.cellH = h;
			this.perRow = Math.max(1, Math.min(room, (int) Math.ceil(Math.sqrt((double) room * h / w))));
			int rows = (room + this.perRow - 1) / this.perRow;
			this.cells = new Cell[this.perRow * rows];
			for (int i = 0; i < this.cells.length; i++) {
				this.cells[i] = new Cell();
			}
			GpuDevice device = RenderSystem.getDevice();
			this.color = device.createTexture(() -> "Skins to browse", 13, GpuFormat.RGBA8_UNORM, this.perRow * w, rows * h, 1, 1);
			this.colorView = device.createTextureView(this.color);
			this.depth = device.createTexture(() -> "Skins to browse depth", 9, GpuFormat.D32_FLOAT, this.perRow * w, rows * h, 1, 1);
			this.depthView = device.createTextureView(this.depth);
			this.projectionBuffer = new ProjectionMatrixBuffer("skins to browse");
		}

		void release() {
			if (this.color == null) {
				return;
			}
			this.colorView.close();
			this.color.close();
			this.depthView.close();
			this.depth.close();
			this.projectionBuffer.close();
			this.color = this.depth = null;
			this.colorView = this.depthView = null;
			this.projectionBuffer = null;
			this.cells = new Cell[0];
		}

		@Override
		public void close() {
			super.close();
			this.release();
		}

		@Override
		public Class<Page> getRenderStateClass() {
			return Page.class;
		}

		@Override
		protected void renderToTexture(final Page p, final PoseStack pose, final SubmitNodeCollector out) {
		}

		@Override
		protected String getTextureLabel() {
			return "skins to browse";
		}
	}
}
