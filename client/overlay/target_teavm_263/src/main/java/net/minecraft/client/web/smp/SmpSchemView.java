// SMP: the turning 3D preview on the Schematics screen. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.model.BlockDisplayContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.teavm.jso.JSBody;

/**
 * One schematic as real blocks: the game's own block models, tints, fluids and block entity models (chests, banners,
 * heads…), slowly turning; a drag (mouse, finger, the controller's cursor) turns it by hand.
 * <p>
 * The mesh is made once, a few ms per frame, and stays on the graphics card: only faces that can be seen from outside
 * (a flood fill from the box's edge finds the open cells; what is sealed in is left out). What a build will take is
 * counted first; over the budget (phones less) it is made at half, quarter or eighth detail (2×2×2 cells and so on as one
 * big block, the most common one in it) and the preview says so. {@link #free} gives everything back.
 */
final class SmpSchemView {
	private static final float SPIN = 24F;                 // degrees per second, as the skin preview
	private static final long REST_MS = 1800;              // after a drag
	private static final long SLICE_NS = 4_000_000;
	private static final int CHUNK_QUADS = 8192;           // per buffer: 16-bit indices, and at most ~1 MB waiting in the heap
	private static final int SECTION = 16;
	private static final int SORT_QUADS = 6000;            // see-through quads put in order again per frame
	private static final float SORT_COS = (float) Math.cos(Math.toRadians(8));
	/** Where the blocks pretend to be: past the world's border, so no cache keyed by position can mix them up with it. */
	private static final int FAR = 31_000_000;
	private static final int FULL_BRIGHT = 15728880;
	private static final BlockDisplayContext CONTEXT = BlockDisplayContext.create();
	private static int liveBuffers;
	private static long liveBytes;
	private static String published = "";

	private float pitch = 25F, yaw = 30F;
	private double dragX, dragY;
	private long lastMs, heldAt = -REST_MS;
	private SmpSchematics.@Nullable Schem shown;
	private @Nullable Mesh mesh;

	/** Shows this schematic (null = nothing). The old one's buffers go first. */
	void show(final SmpSchematics.@Nullable Schem next) {
		if (next == this.shown) {
			return;
		}
		this.free();
		this.shown = next;
		if (next != null) {
			this.mesh = new Mesh(next, SmpHeavy.lowMemory() ? 8L << 20 : 32L << 20);
		}
	}

	void free() {
		this.shown = null;
		if (this.mesh != null) {
			this.mesh.free();
			this.mesh = null;
		}
		if (Pip.instance != null) {
			Pip.instance.release();
		}
		this.publish(0, 0, 0, 0);
	}

	/** What the preview can't show exactly, for the player; "" = everything is there. */
	String note() {
		Mesh m = this.mesh;
		if (m == null || !m.counted) {
			return "";
		}
		String detail = switch (m.detail) {
			case 1 -> "";
			case 2 -> "big build · preview in half detail";
			case 4 -> "big build · preview in quarter detail";
			default -> "big build · only a rough preview";
		};
		return m.cut ? "too big to show all of it here" : detail;
	}

	/** 0..1 while the mesh is being made. */
	float part() { return this.mesh == null ? 1 : this.mesh.part(); }

	AbstractWidget widget(final int x, final int y, final int w, final int h) { return new Stage(x, y, w, h); }

	// ------------------------------------------------------------------ on the screen
	private final class Stage extends AbstractWidget {
		Stage(final int x, final int y, final int w, final int h) {
			super(x, y, w, h, Component.literal("Schematic preview"));
		}

		@Override
		protected void extractWidgetRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
			SmpSchemView v = SmpSchemView.this;
			long now = System.currentTimeMillis();
			float dt = Math.min(0.1F, (now - v.lastMs) / 1000F);
			v.lastMs = now;
			if (now - v.heldAt >= REST_MS) {
				v.yaw = (v.yaw + SPIN * dt) % 360F;
			}
			SmpHudKit.panel(g, this.getX(), this.getY(), this.getRight(), this.getBottom());
			Mesh m = v.mesh;
			if (m == null) {
				return;
			}
			m.step(System.nanoTime() + SLICE_NS);
			// the size line on top and a note at the bottom keep their room (SmpSchematicScreen.drawLibrary)
			int x0 = this.getX() + 2, y0 = this.getY() + 15, x1 = this.getRight() - 2, y1 = this.getBottom() - (v.note().isEmpty() ? 2 : 15);
			if (!m.meshes.isEmpty() && x1 - x0 > 8 && y1 - y0 > 8) {
				Minecraft.getInstance().gameRenderer.gameRenderState().guiRenderState.addPicturesInPictureState(
					new Picture(m, v.pitch, v.yaw, x0, y0, x1, y1, null));
			}
			v.publish(this.getX(), this.getY(), this.getWidth(), this.getHeight());
		}

		@Override
		protected void onDrag(final MouseButtonEvent event, final double dx, final double dy) {
			SmpSchemView v = SmpSchemView.this;
			v.heldAt = System.currentTimeMillis();
			// from where the drag was last, not dx / dy: a finger's first one counts the way from the tap before it
			v.pitch = Mth.clamp(v.pitch + (float) (event.y() - v.dragY) * 1.5F, -60F, 85F);
			v.yaw += (float) (event.x() - v.dragX) * 1.5F;
			v.dragX = event.x();
			v.dragY = event.y();
		}

		@Override
		public void onClick(final MouseButtonEvent event, final boolean doubleClick) {
			SmpSchemView v = SmpSchemView.this;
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

	private record Picture(Mesh mesh, float pitch, float yaw, int x0, int y0, int x1, int y1, @Nullable ScreenRectangle scissorArea,
			@Nullable ScreenRectangle bounds) implements PictureInPictureRenderState {
		Picture(final Mesh mesh, final float pitch, final float yaw, final int x0, final int y0, final int x1, final int y1,
				final @Nullable ScreenRectangle scissor) {
			this(mesh, pitch, yaw, x0, y0, x1, y1, scissor, PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissor));
		}

		@Override
		public float scale() {
			return 1F;
		}
	}

	/** Draws the mesh into a texture of its own and hands that to the GUI (registered in GameRenderer, apply_smp.py). */
	static final class Pip extends PictureInPictureRenderer<Picture> {
		private static @Nullable Pip instance;
		private final Projection projection = new Projection();
		private @Nullable ProjectionMatrixBuffer projectionBuffer;
		private @Nullable GpuTexture color, depth;
		private @Nullable GpuTextureView colorView, depthView;

		public Pip() {
			instance = this;
		}

		@Override
		public void prepare(final Picture p, final GuiRenderState gui, final FeatureRenderDispatcher dispatcher, final int guiScale) {
			Mesh m = p.mesh();
			if (m.freed) {
				return;
			}
			long t0 = System.nanoTime();
			int smooth = SmpHeavy.lowMemory() ? 1 : 2;       // twice the pixels, averaged: small blocks don't shimmer as it turns
			int w = (p.x1() - p.x0()) * guiScale, h = (p.y1() - p.y0()) * guiScale;
			if (Math.max(w, h) * smooth > 2048) {
				smooth = 1;
			}
			w *= smooth;
			h *= smooth;
			this.textures(w, h);
			GpuDevice device = RenderSystem.getDevice();
			device.createCommandEncoder().clearColorAndDepthTextures(this.color, GuiRenderer.CLEAR_COLOR, this.depth, 0.0);
			this.projection.setupOrtho(-1000F, 1000F, w, h, true);
			RenderSystem.setProjectionMatrix(this.projectionBuffer.getBuffer(this.projection), ProjectionType.ORTHOGRAPHIC);
			Minecraft.getInstance().gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
			// scaled to fit at every angle of the turn: the diagonal of what is really built (not of the file's box, which may be
			// half empty) wide, its height as the tilt shows it
			float bx = m.x1 - m.x0, by = m.y1 - m.y0, bz = m.z1 - m.z0, across = (float) Math.sqrt(bx * bx + bz * bz);
			double tilt = Math.toRadians(p.pitch());
			float tall = (float) (by * Math.cos(tilt) + across * Math.abs(Math.sin(tilt)));
			float scale = 0.94F * Math.min(w / across, h / tall);
			float reach = 0.5F * (float) Math.sqrt(across * across + by * by) + 2;
			Matrix4f rotate = new Matrix4f().rotateX((float) tilt).rotateY((float) Math.toRadians(p.yaw()));
			// towards the viewer, in the build's own axes: what see-through faces are ordered along
			float vx = rotate.m02(), vy = rotate.m12(), vz = rotate.m22();
			m.sort(vx, vy, vz);
			Matrix4fStack stack = RenderSystem.getModelViewStack();
			stack.pushMatrix();
			stack.translate(w / 2F, h / 2F, 0);
			stack.scale(scale, -scale, 950F / reach);
			stack.mul(rotate);
			stack.translate(-(m.x0 + m.x1) / 2F, -(m.y0 + m.y1) / 2F, -(m.z0 + m.z1) / 2F);
			stack.scale(m.detail);
			try {
				Map<RenderType, PreparedRenderType> ready = new HashMap<>();
				for (Part q : m.meshes) {
					ready.computeIfAbsent(q.type, RenderType::prepare);
				}
				for (Part q : m.clear) {
					ready.computeIfAbsent(q.type, RenderType::prepare);
				}
				RenderSystem.AutoStorageIndexBuffer quads = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
				quads.getBuffer(m.mostQuads * 6);
				try (RenderPass pass = device.createCommandEncoder().createRenderPass(() -> "Schematic preview", this.colorView,
						Optional.empty(), this.depthView, OptionalDouble.empty())) {
					for (Part q : m.meshes) {
						ready.get(q.type).drawFromBuffer(new StagedVertexBuffer.ExecuteInfo(q.vertices, null, quads.type(), 0, 0, q.quads * 6,
							PrimitiveTopology.QUADS), pass);
					}
					for (Part q : m.clear) {
						ready.get(q.type).drawFromBuffer(new StagedVertexBuffer.ExecuteInfo(q.vertices, q.order, q.orderType, 0, 0, q.quads * 6,
							PrimitiveTopology.QUADS), pass);
					}
				}
			} finally {
				stack.popMatrix();
			}
			gui.addBlitToCurrentLayer(new BlitRenderState(RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
				TextureSetup.singleTexture(this.colorView, RenderSystem.getSamplerCache().getClampToEdge(smooth > 1 ? FilterMode.LINEAR : FilterMode.NEAREST)),
				p.pose(), p.x0(), p.y0(), p.x1(), p.y1(), 0F, 1F, 1F, 0F, -1, p.scissorArea(), null));
			m.drawNs += System.nanoTime() - t0;
			m.draws++;
		}

		private void textures(final int w, final int h) {
			if (this.color != null && this.color.getWidth(0) == w && this.color.getHeight(0) == h) {
				return;
			}
			this.release();
			GpuDevice device = RenderSystem.getDevice();
			this.color = device.createTexture(() -> "Schematic preview", 13, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
			this.colorView = device.createTextureView(this.color);
			this.depth = device.createTexture(() -> "Schematic preview depth", 9, GpuFormat.D32_FLOAT, w, h, 1, 1);
			this.depthView = device.createTextureView(this.depth);
			this.projectionBuffer = new ProjectionMatrixBuffer("schematic preview");
			liveBytes += 8L * w * h;
		}

		void release() {
			if (this.color == null) {
				return;
			}
			liveBytes -= 8L * this.color.getWidth(0) * this.color.getHeight(0);
			this.colorView.close();
			this.color.close();
			this.depthView.close();
			this.depth.close();
			this.projectionBuffer.close();
			this.color = this.depth = null;
			this.colorView = this.depthView = null;
			this.projectionBuffer = null;
		}

		@Override
		public void close() {
			super.close();
			this.release();
		}

		@Override
		public Class<Picture> getRenderStateClass() {
			return Picture.class;
		}

		@Override
		protected void renderToTexture(final Picture p, final PoseStack pose, final SubmitNodeCollector out) {
		}

		@Override
		protected String getTextureLabel() {
			return "schematic preview";
		}
	}

	// ------------------------------------------------------------------ the mesh
	/** One buffer on the graphics card. See-through ones carry their quads' middles and an index buffer of their own. */
	private static final class Part {
		final RenderType type;
		final GpuBuffer vertices;
		final int quads;
		final long bytes;
		float[] mid;
		GpuBuffer order;
		IndexType orderType;
		float cx, cy, cz, depth;                           // the middle of them all, and how far towards the viewer
		float sx = 9, sy, sz;                              // the view they are sorted for (9: none yet)

		Part(final RenderType type, final GpuBuffer vertices, final int quads, final long bytes) {
			this.type = type;
			this.vertices = vertices;
			this.quads = quads;
			this.bytes = bytes;
		}
	}

	/** Quads of one render type on their way into a buffer. */
	private static final class Sink {
		final RenderType type;
		final ByteBufferBuilder bytes = new ByteBufferBuilder(64 * 1024);
		BufferBuilder out;
		int vertices;

		Sink(final RenderType type) {
			this.type = type;
		}

		BufferBuilder begin() {
			if (this.out == null) {
				this.out = new BufferBuilder(this.bytes, PrimitiveTopology.QUADS, this.type.format());
			}
			return this.out;
		}
	}

	/** The special model of a block entity's state, as quads to repeat at each such block. */
	private record Special(RenderType type, float[] v, int[] color) {
		int quads() { return this.color.length / 4; }
	}

	private static final class Mesh implements BlockAndTintGetter {
		final SmpSchematics.Schem src;
		private final long budget;
		final List<Part> meshes = new ArrayList<>(), clear = new ArrayList<>();
		int detail = 1, mostQuads = 1;
		boolean counted, cut, done, freed;
		long bytes, buildNs, worstSliceNs, startMs = System.currentTimeMillis(), wallMs, drawNs;
		int quads, slices, draws, failed, blocks;
		private int turn;
		/** The built part of the box, in the file's blocks. */
		int x0, y0, z0, x1 = 1, y1 = 1, z1 = 1;

		// the blocks at the current detail
		private int nx, ny, nz;
		private short[] cells;
		private final BlockState[] states;
		private final boolean[] solid, selfSkip, fluid;
		private final int[] faces, inner;                  // quads on the six sides / everywhere else (counted once per state)
		private final long[] specialBytes;
		private final Map<Integer, List<Special>> specials = new HashMap<>();

		// where the work is: 0 shrink, 1 flood, 2 count, 3 build
		private int stage = 1, at;
		private long[] open;                               // one bit per cell: air (or see-through) reachable from outside
		private IntArrayFIFOQueue queue;
		private long estimate;
		private final Map<RenderType, Sink> sinks = new LinkedHashMap<>();
		private final Sink water;

		private final BlockStateModelSet models;
		private final ModelBlockRenderer blockRenderer;
		private final FluidRenderer fluids;
		private final boolean fancyLeaves;
		private final @Nullable Biome plains;
		private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		private final Shifted shifted = new Shifted();

		Mesh(final SmpSchematics.Schem src, final long budget) {
			this.src = src;
			this.budget = budget;
			Minecraft mc = Minecraft.getInstance();
			ModelManager mm = mc.getModelManager();
			this.models = mm.getBlockStateModelSet();
			this.blockRenderer = new ModelBlockRenderer(true, true, mc.getBlockColors());
			this.fluids = new FluidRenderer(mm.getFluidStateModelSet());
			this.fancyLeaves = mc.options.cutoutLeaves().get();
			Biome b = null;
			try {
				b = mc.level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value();
			} catch (RuntimeException ignored) {           // (a server without it: untinted then)
			}
			this.plains = b;
			int n = src.palette.size();
			this.states = src.palette.toArray(new BlockState[0]);
			this.states[0] = Blocks.AIR.defaultBlockState();
			this.solid = new boolean[n];
			this.selfSkip = new boolean[n];
			this.fluid = new boolean[n];
			this.faces = new int[n];
			this.inner = new int[n];
			this.specialBytes = new long[n];
			Arrays.fill(this.faces, -1);
			for (int i = 1; i < n; i++) {
				BlockState s = this.states[i];
				this.solid[i] = s.isSolidRender();
				this.fluid[i] = !s.getFluidState().isEmpty();
				this.selfSkip[i] = s.skipRendering(s, Direction.UP) || this.fluid[i] && s.getRenderShape() != RenderShape.MODEL;
			}
			this.water = new Sink(RenderTypes.translucentMovingBlock());
			this.size(src.sx, src.sy, src.sz, src.cells);
		}

		private void size(final int x, final int y, final int z, final short[] c) {
			this.nx = x;
			this.ny = y;
			this.nz = z;
			this.cells = c;
			this.open = new long[(x * y * z >> 6) + 1];
		}

		float part() {
			if (this.done) {
				return 1;
			}
			float of = this.cells == null ? 0 : Math.min(1F, (float) this.at / Math.max(1, this.cells.length));
			return this.stage == 3 ? 0.2F + 0.8F * of : this.stage == 2 ? 0.1F + 0.1F * of : 0.05F;
		}

		/** Works until the deadline. */
		void step(final long until) {
			if (this.done || this.freed) {
				return;
			}
			long t0 = System.nanoTime();
			try {
				boolean more = true;
				while (more && System.nanoTime() < until) {
					more = switch (this.stage) {
						case 0 -> this.shrink(until);
						case 1 -> this.flood(until);
						case 2 -> this.count(until);
						default -> this.build(until);
					};
				}
			} catch (RuntimeException ex) {                 // never take the game down for a preview
				System.out.println("[smp] schematic preview: " + ex);
				this.cut = true;
				this.finish();
			}
			long took = System.nanoTime() - t0;
			this.buildNs += took;
			this.worstSliceNs = Math.max(this.worstSliceNs, took);
			this.slices++;
		}

		// ---- 0: 2×2×2 (4, 8) cells as one: the most common block, air only when fewer than two of eight are filled
		private short[] small;
		private int mx, my, mz;

		private boolean shrink(final long until) {
			int d = this.detail;
			SmpSchematics.Schem s = this.src;
			if (this.small == null) {
				this.mx = (s.sx + d - 1) / d;
				this.my = (s.sy + d - 1) / d;
				this.mz = (s.sz + d - 1) / d;
				this.small = new short[this.mx * this.my * this.mz];
				this.at = 0;
			}
			short[] seen = new short[d * d * d];
			while (this.at < this.small.length) {
				int i = this.at++;
				int x0 = i % this.mx * d, z0 = i / this.mx % this.mz * d, y0 = i / (this.mx * this.mz) * d, n = 0;
				for (int y = y0; y < Math.min(s.sy, y0 + d); y++) {
					for (int z = z0; z < Math.min(s.sz, z0 + d); z++) {
						for (int x = x0; x < Math.min(s.sx, x0 + d); x++) {
							short c = s.cells[(y * s.sz + z) * s.sx + x];
							if (c != 0) {
								seen[n++] = c;
							}
						}
					}
				}
				if (n * 4 >= d * d * d) {
					short best = 0;
					int bestN = 0;
					for (int a = 0; a < n && bestN < n - a; a++) {
						int k = 0;
						for (int b = a; b < n; b++) {
							if (seen[b] == seen[a]) {
								k++;
							}
						}
						if (k > bestN) {
							bestN = k;
							best = seen[a];
						}
					}
					this.small[i] = best;
				}
				if ((i & 255) == 0 && System.nanoTime() > until) {
					return false;
				}
			}
			this.size(this.mx, this.my, this.mz, this.small);
			this.small = null;
			this.stage = 1;
			this.at = 0;
			return true;
		}

		// ---- 1: which cells can be seen into from outside
		private boolean isOpen(final int i) { return (this.open[i >> 6] >>> (i & 63) & 1) != 0; }

		private void enter(final int i) {
			if (!this.solid[this.cells[i]] && !this.isOpen(i)) {
				this.open[i >> 6] |= 1L << (i & 63);
				this.queue.enqueue(i);
			}
		}

		private boolean flood(final long until) {
			int row = this.nx, layer = this.nx * this.nz;
			if (this.queue == null) {
				this.queue = new IntArrayFIFOQueue(4096);
				for (int y = 0; y < this.ny; y++) {
					for (int z = 0; z < this.nz; z++) {
						boolean edge = y == 0 || y == this.ny - 1 || z == 0 || z == this.nz - 1;
						for (int x = 0; x < this.nx; x += edge || this.nx == 1 ? 1 : this.nx - 1) {
							this.enter(y * layer + z * row + x);
						}
					}
				}
			}
			int n = 0;
			while (!this.queue.isEmpty()) {
				int i = this.queue.dequeueInt(), x = i % row, z = i / row % this.nz, y = i / layer;
				if (x > 0) {
					this.enter(i - 1);
				}
				if (x < row - 1) {
					this.enter(i + 1);
				}
				if (z > 0) {
					this.enter(i - row);
				}
				if (z < this.nz - 1) {
					this.enter(i + row);
				}
				if (y > 0) {
					this.enter(i - layer);
				}
				if (y < this.ny - 1) {
					this.enter(i + layer);
				}
				if ((++n & 1023) == 0 && System.nanoTime() > until) {
					return false;
				}
			}
			this.queue = null;
			this.stage = 2;
			this.at = 0;
			this.estimate = 0;
			return true;
		}

		// ---- 2: what it would take
		/** How many of a cell's six sides are open (outside the box, or an open cell; same = also not its own kind). */
		private int sides(final int i, final boolean same) {
			int x = i % this.nx, z = i / this.nx % this.nz, y = i / (this.nx * this.nz), layer = this.nx * this.nz;
			int c = same ? this.cells[i] : -1;
			return (x == 0 || this.side(i - 1, c) ? 1 : 0) + (x == this.nx - 1 || this.side(i + 1, c) ? 1 : 0)
				+ (z == 0 || this.side(i - this.nx, c) ? 1 : 0) + (z == this.nz - 1 || this.side(i + this.nx, c) ? 1 : 0)
				+ (y == 0 || this.side(i - layer, c) ? 1 : 0) + (y == this.ny - 1 || this.side(i + layer, c) ? 1 : 0);
		}

		private boolean side(final int i, final int c) { return this.isOpen(i) && this.cells[i] != c; }

		private void measure(final int c) {
			BlockState s = this.states[c];
			int outer = 0, inner = 0;
			if (s.getRenderShape() == RenderShape.MODEL) {
				List<BlockStateModelPart> parts = new ArrayList<>();
				this.models.get(s).collectParts(RandomSource.create(42L), parts);
				for (BlockStateModelPart p : parts) {
					for (Direction d : Direction.values()) {
						outer += p.getQuads(d).size();
					}
					inner += p.getQuads(null).size();
				}
			}
			this.faces[c] = outer;
			this.inner[c] = inner;
			if (s.hasBlockEntity()) {
				List<Special> l = capture(s);
				if (!l.isEmpty()) {
					this.specials.put(c, l);
					for (Special p : l) {
						this.specialBytes[c] += (long) p.color.length * p.type.format().getVertexSize();
					}
				}
			}
		}

		/** Grows the built part by this cell. */
		private void bound(final int i) {
			int d = this.detail, x = i % this.nx * d, z = i / this.nx % this.nz * d, y = i / (this.nx * this.nz) * d;
			this.x0 = Math.min(this.x0, x);
			this.y0 = Math.min(this.y0, y);
			this.z0 = Math.min(this.z0, z);
			this.x1 = Math.max(this.x1, x + d);
			this.y1 = Math.max(this.y1, y + d);
			this.z1 = Math.max(this.z1, z + d);
		}

		private boolean count(final long until) {
			if (this.at == 0) {
				this.x0 = this.y0 = this.z0 = Integer.MAX_VALUE;
				this.x1 = this.y1 = this.z1 = 0;
			}
			int quad = 4 * RenderTypes.solidMovingBlock().format().getVertexSize();
			while (this.at < this.cells.length) {
				int i = this.at++, c = this.cells[i];
				if ((i & 1023) == 0 && System.nanoTime() > until) {
					this.at--;
					return false;
				}
				if (c == 0 || !this.solid[c] && !this.isOpen(i)) {
					continue;
				}
				int sides = this.sides(i, this.selfSkip[c]);
				if (this.solid[c] && sides == 0) {
					continue;
				}
				this.bound(i);
				if (this.faces[c] < 0) {
					this.measure(c);
				}
				this.estimate += quad * (long) ((this.faces[c] * sides + 5) / 6 + this.inner[c] + (this.fluid[c] ? sides : 0)) + this.specialBytes[c];
			}
			this.at = 0;
			if (this.x1 == 0) {                             // nothing to see at all: the whole box, empty
				this.x0 = this.y0 = this.z0 = 0;
				this.x1 = this.y1 = this.z1 = 1;
			}
			if (this.estimate > this.budget && this.detail < 8) {
				this.detail *= 2;
				this.stage = 0;
				return true;
			}
			this.stage = 3;
			this.counted = true;
			return true;
		}

		// ---- 3: the game's own block, fluid and special models into buffers, section by section
		private boolean build(final long until) {
			int ax = (this.nx + SECTION - 1) / SECTION, ay = (this.ny + SECTION - 1) / SECTION, az = (this.nz + SECTION - 1) / SECTION;
			int all = ax * ay * az * SECTION * SECTION * SECTION, n = 0;
			while (this.at < all) {
				int s = this.at / 4096, in = this.at & 4095;
				this.at++;
				int x = s % ax * SECTION + (in & 15), z = s / ax % az * SECTION + (in >> 4 & 15), y = s / (ax * az) * SECTION + (in >> 8);
				if (x < this.nx && y < this.ny && z < this.nz) {
					int i = (y * this.nz + z) * this.nx + x, c = this.cells[i];
					if (c != 0 && (this.solid[c] ? this.sides(i, false) > 0 : this.isOpen(i))) {
						this.block(x, y, z, c);
						n += 16;
					}
				}
				if (in == 4095) {
					this.flushClear();
					if (this.bytes > this.budget * 5 / 4) {       // the count was too low (it shouldn't be): stop, and say so
						this.cut = true;
						break;
					}
				}
				if ((++n & 255) >= 240 && System.nanoTime() > until) {
					return false;
				}
			}
			this.finish();
			return false;
		}

		private void block(final int x, final int y, final int z, final int c) {
			BlockState s = this.states[c];
			this.blocks++;
			try {
				this.pos.set(x + FAR, y, z + FAR);
				if (this.fluid[c]) {
					this.shifted.dx = x & ~15;
					this.shifted.dy = y & ~15;
					this.shifted.dz = z & ~15;
					this.fluids.tesselate(this, this.pos, layer -> this.shifted.to(this.sink(layer)), s, s.getFluidState());
				}
				if (s.getRenderShape() == RenderShape.MODEL) {
					boolean opaque = ModelBlockRenderer.forceOpaque(this.fancyLeaves, s);
					this.blockRenderer.tesselateBlock((bx, by, bz, quad, instance) -> {
						Sink k = this.sink(opaque ? ChunkSectionLayer.SOLID : quad.materialInfo().layer());
						k.begin().putBlockBakedQuad(bx, by, bz, quad, instance);
						k.vertices += 4;
						this.full(k);
					}, x, y, z, this, this.pos, s, this.models.get(s), s.getSeed(this.pos));
				}
				List<Special> l = this.specials.get(c);
				if (l != null) {
					for (Special p : l) {
						Sink k = this.sinks.computeIfAbsent(p.type, Sink::new);
						BufferBuilder b = k.begin();
						for (int v = 0; v < p.color.length; v++) {
							int o = v * 8;
							b.addVertex(p.v[o] + x, p.v[o + 1] + y, p.v[o + 2] + z, p.color[v], p.v[o + 3], p.v[o + 4], OverlayTexture.NO_OVERLAY,
								FULL_BRIGHT, p.v[o + 5], p.v[o + 6], p.v[o + 7]);
						}
						k.vertices += p.color.length;
						this.full(k);
					}
				}
			} catch (RuntimeException ex) {
				if (this.failed++ == 0) {
					System.out.println("[smp] schematic preview, " + s + ": " + ex);
				}
			}
			for (Sink k : this.sinks.values()) {           // (fluids don't pass through full())
				this.full(k);
			}
		}

		private Sink sink(final ChunkSectionLayer layer) {
			return switch (layer) {
				case SOLID -> this.sinks.computeIfAbsent(RenderTypes.solidMovingBlock(), Sink::new);
				case CUTOUT -> this.sinks.computeIfAbsent(RenderTypes.cutoutMovingBlock(), Sink::new);
				case TRANSLUCENT -> this.water;
			};
		}

		private void full(final Sink k) {
			if (k != this.water && k.vertices >= CHUNK_QUADS * 4) {
				Part p = this.upload(k);
				if (p != null) {
					this.meshes.add(p);
				}
			}
		}

		private @Nullable Part upload(final Sink k) {
			if (k.out == null || k.vertices == 0) {
				return null;
			}
			BufferBuilder b = k.out;
			k.out = null;
			k.vertices = 0;
			try (MeshData data = b.build()) {
				if (data == null) {
					return null;
				}
				ByteBuffer v = data.vertexBuffer();
				int q = data.drawState().vertexCount() / 4;
				long size = v.remaining();
				float[] mid = k == this.water ? middles(v, q, data.drawState().format().getVertexSize()) : null;
				Part p = new Part(k.type, RenderSystem.getDevice().createBuffer(() -> "Schematic preview", GpuBuffer.USAGE_VERTEX, v), q, size);
				p.mid = mid;
				liveBuffers++;
				liveBytes += size;
				this.bytes += size;
				this.quads += q;
				if (mid == null) {
					this.mostQuads = Math.max(this.mostQuads, q);
				}
				return p;
			}
		}

		private static float[] middles(final ByteBuffer v, final int quads, final int stride) {
			float[] mid = new float[quads * 3];
			for (int q = 0; q < quads; q++) {
				int a = v.position() + q * 4 * stride, b = a + 2 * stride;        // two opposite corners; position comes first
				for (int k = 0; k < 3; k++) {
					mid[q * 3 + k] = (v.getFloat(a + k * 4) + v.getFloat(b + k * 4)) / 2;
				}
			}
			return mid;
		}

		/** The section's see-through quads: a buffer of their own, so they can be ordered back to front section by section. */
		private void flushClear() {
			Part p = this.upload(this.water);
			if (p == null) {
				return;
			}
			for (int q = 0; q < p.quads; q++) {
				p.cx += p.mid[q * 3] / p.quads;
				p.cy += p.mid[q * 3 + 1] / p.quads;
				p.cz += p.mid[q * 3 + 2] / p.quads;
			}
			p.orderType = p.quads * 4 > 65535 ? IndexType.INT : IndexType.SHORT;
			long size = (long) p.quads * 6 * p.orderType.bytes;
			p.order = RenderSystem.getDevice().createBuffer(() -> "Schematic preview order", GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
				(size + 3) & ~3L);
			liveBuffers++;
			liveBytes += size;
			this.bytes += size;
			this.clear.add(p);
		}

		private void finish() {
			this.flushClear();
			for (Sink k : this.sinks.values()) {
				Part p = this.upload(k);
				if (p != null) {
					this.meshes.add(p);
				}
			}
			this.meshes.sort((a, b) -> Boolean.compare(a.type.hasBlending(), b.type.hasBlending()));   // solid first, then the rest
			this.dropWork();
			this.done = true;
			this.wallMs = System.currentTimeMillis() - this.startMs;
		}

		/** What only the building needed: the open cells, the shrunk blocks, the byte buffers. */
		private void dropWork() {
			for (Sink k : this.sinks.values()) {
				k.bytes.close();
			}
			this.sinks.clear();
			this.water.bytes.close();
			this.cells = null;
			this.small = null;
			this.open = null;
			this.queue = null;
			this.specials.clear();
		}

		void free() {
			if (this.freed) {
				return;
			}
			this.freed = true;
			if (!this.done) {
				this.dropWork();
			}
			for (Part p : this.meshes) {
				p.vertices.close();
				liveBuffers--;
				liveBytes -= p.bytes;
			}
			for (Part p : this.clear) {
				p.vertices.close();
				p.order.close();
				liveBuffers -= 2;
				liveBytes -= p.bytes + (long) p.quads * 6 * p.orderType.bytes;
			}
			this.meshes.clear();
			this.clear.clear();
		}

		// ---- see-through faces, back to front as it turns
		void sort(final float vx, final float vy, final float vz) {
			int n = this.clear.size();
			if (n == 0) {
				return;
			}
			for (Part p : this.clear) {
				p.depth = p.cx * vx + p.cy * vy + p.cz * vz;
			}
			this.clear.sort((a, b) -> Float.compare(a.depth, b.depth));
			int left = SORT_QUADS;
			for (int pass = 0; pass < 2; pass++) {              // never sorted first, then the ones the turn has left behind
				for (int k = 0; k < n && left > 0; k++) {
					Part p = this.clear.get((this.turn + k) % n);
					if (pass == 0 ? p.sx == 9 : p.sx * vx + p.sy * vy + p.sz * vz < SORT_COS) {
						order(p, vx, vy, vz);
						left -= p.quads;
						if (pass == 1) {
							this.turn = (this.turn + k + 1) % n;
							k = -1;
						}
					}
				}
			}
		}

		private static void order(final Part p, final float vx, final float vy, final float vz) {
			int n = p.quads, bins = 1024;
			float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
			float[] d = new float[n];
			for (int q = 0; q < n; q++) {
				d[q] = p.mid[q * 3] * vx + p.mid[q * 3 + 1] * vy + p.mid[q * 3 + 2] * vz;
				lo = Math.min(lo, d[q]);
				hi = Math.max(hi, d[q]);
			}
			float f = hi > lo ? (bins - 1) / (hi - lo) : 0;
			int[] start = new int[bins + 1];
			for (int q = 0; q < n; q++) {
				start[(int) ((d[q] - lo) * f) + 1]++;
			}
			for (int b = 0; b < bins; b++) {
				start[b + 1] += start[b];
			}
			int[] sorted = new int[n];
			for (int q = 0; q < n; q++) {
				sorted[start[(int) ((d[q] - lo) * f)]++] = q;
			}
			boolean wide = p.orderType == IndexType.INT;
			ByteBuffer out = MemoryUtil.memAlloc(n * 6 * p.orderType.bytes + 3 & ~3);
			try {
				for (int q : sorted) {
					int v = q * 4;
					if (wide) {
						out.putInt(v).putInt(v + 1).putInt(v + 2).putInt(v + 2).putInt(v + 3).putInt(v);
					} else {
						out.putShort((short) v).putShort((short) (v + 1)).putShort((short) (v + 2)).putShort((short) (v + 2))
							.putShort((short) (v + 3)).putShort((short) v);
					}
				}
				out.clear();
				RenderSystem.getDevice().createCommandEncoder().writeToBuffer(p.order.slice(), out);
			} finally {
				MemoryUtil.memFree(out);
			}
			p.sx = vx;
			p.sy = vy;
			p.sz = vz;
		}

		// ---- the little world the models look at: full daylight, plains colours, sealed-in cells as stone
		@Override
		public BlockState getBlockState(final BlockPos p) {
			int x = p.getX() - FAR, y = p.getY(), z = p.getZ() - FAR;
			if (x < 0 || y < 0 || z < 0 || x >= this.nx || y >= this.ny || z >= this.nz) {
				return this.states[0];
			}
			int i = (y * this.nz + z) * this.nx + x, c = this.cells[i];
			return this.solid[c] || this.isOpen(i) ? this.states[c] : Blocks.STONE.defaultBlockState();
		}

		@Override
		public FluidState getFluidState(final BlockPos p) { return this.getBlockState(p).getFluidState(); }

		@Override
		public @Nullable BlockEntity getBlockEntity(final BlockPos p) { return null; }

		@Override
		public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }

		@Override
		public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }

		@Override
		public int getBrightness(final LightLayer layer, final BlockPos p) { return 15; }

		@Override
		public int getRawBrightness(final BlockPos p, final int darkening) { return 15; }

		@Override
		public int getBlockTint(final BlockPos p, final ColorResolver color) {
			return this.plains == null ? -1 : color.getColor(this.plains, 0, 0);
		}

		@Override
		public int getHeight() { return 512; }

		@Override
		public int getMinY() { return -64; }
	}

	// ------------------------------------------------------------------ fluids and block entities
	/** Fluid vertices come relative to their 16-block section: moved to where that section is, and counted. */
	private static final class Shifted implements VertexConsumer {
		float dx, dy, dz;
		private Sink sink;
		private VertexConsumer out;

		VertexConsumer to(final Sink s) {
			this.sink = s;
			this.out = s.begin();
			return this;
		}

		@Override
		public VertexConsumer addVertex(final float x, final float y, final float z) {
			this.sink.vertices++;
			this.out.addVertex(x + this.dx, y + this.dy, z + this.dz);
			return this;
		}

		@Override
		public VertexConsumer setColor(final int r, final int g, final int b, final int a) { this.out.setColor(r, g, b, a); return this; }
		@Override
		public VertexConsumer setColor(final int color) { this.out.setColor(color); return this; }
		@Override
		public VertexConsumer setUv(final float u, final float v) { this.out.setUv(u, v); return this; }
		@Override
		public VertexConsumer setUv1(final int u, final int v) { this.out.setUv1(u, v); return this; }
		@Override
		public VertexConsumer setUv2(final int u, final int v) { this.out.setUv2(u, v); return this; }
		@Override
		public VertexConsumer setUv3(final float u, final float v) { this.out.setUv3(u, v); return this; }
		@Override
		public VertexConsumer setNormal(final float x, final float y, final float z) { this.out.setNormal(x, y, z); return this; }
		@Override
		public VertexConsumer setLineWidth(final float w) { return this; }
	}

	/** What a block entity's state looks like without its data: closed chests, blank signs, plain banners, a default head. */
	private static List<Special> capture(final BlockState s) {
		Catcher c = new Catcher();
		try {
			BlockModelRenderState r = new BlockModelRenderState();
			new BlockModelResolver(Minecraft.getInstance().getModelManager()).update(r, s, CONTEXT);
			r.submit(new PoseStack(), c, FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0);
		} catch (RuntimeException ex) {
			System.out.println("[smp] schematic preview, " + s + ": " + ex);
		}
		return c.specials();
	}

	/** Collects the models a block entity submits (its ordinary block model comes the ordinary way) as plain quads. */
	private static final class Catcher implements SubmitNodeCollector, VertexConsumer {
		private final Map<RenderType, float[][]> got = new LinkedHashMap<>();
		private final Map<RenderType, int[]> colors = new HashMap<>();
		private float[] v = new float[0];
		private int[] color = new int[0];
		private int n;

		List<Special> specials() {
			List<Special> out = new ArrayList<>();
			this.got.forEach((type, d) -> out.add(new Special(type, d[0], this.colors.get(type))));
			return out;
		}

		private void open(final RenderType type) {
			float[][] have = this.got.get(type);
			this.v = have == null ? new float[0] : have[0];
			this.color = have == null ? new int[0] : this.colors.get(type);
			this.n = this.color.length;
		}

		private void close(final RenderType type) {
			int whole = this.n & ~3;
			if (whole > 0 && type.primitiveTopology() == PrimitiveTopology.QUADS) {
				this.got.put(type, new float[][] {Arrays.copyOf(this.v, whole * 8)});
				this.colors.put(type, Arrays.copyOf(this.color, whole));
			}
		}

		@Override
		public <S> void submitModel(final Model<? super S> model, final S state, final PoseStack pose, final RenderType type, final int light,
				final int overlay, final int tint, final @Nullable UvMapping uv, final int outline) {
			this.open(type);
			model.setupAnim(state);
			model.renderToBuffer(pose, uv == null ? this : uv.wrap(this), light, overlay, tint);
			this.close(type);
		}

		@Override
		public void submitCustomGeometry(final PoseStack pose, final RenderType type, final SubmitNodeCollector.CustomGeometryRenderer g) {
			this.open(type);
			g.render(pose.last(), this);
			this.close(type);
		}

		@Override
		public VertexConsumer addVertex(final float x, final float y, final float z) {
			if (this.n == this.color.length) {
				this.color = Arrays.copyOf(this.color, Math.max(96, this.n * 2));
				this.v = Arrays.copyOf(this.v, this.color.length * 8);
			}
			int o = this.n * 8;
			this.v[o] = x;
			this.v[o + 1] = y;
			this.v[o + 2] = z;
			this.color[this.n++] = -1;
			return this;
		}

		@Override
		public VertexConsumer setColor(final int r, final int g, final int b, final int a) {
			return this.setColor(a << 24 | r << 16 | g << 8 | b);
		}

		@Override
		public VertexConsumer setColor(final int c) {
			this.color[this.n - 1] = c;
			return this;
		}

		@Override
		public VertexConsumer setUv(final float a, final float b) {
			this.v[this.n * 8 - 5] = a;
			this.v[this.n * 8 - 4] = b;
			return this;
		}

		@Override
		public VertexConsumer setNormal(final float x, final float y, final float z) {
			this.v[this.n * 8 - 3] = x;
			this.v[this.n * 8 - 2] = y;
			this.v[this.n * 8 - 1] = z;
			return this;
		}

		@Override
		public VertexConsumer setUv1(final int u, final int w) { return this; }
		@Override
		public VertexConsumer setUv2(final int u, final int w) { return this; }
		@Override
		public VertexConsumer setUv3(final float u, final float w) { return this; }
		@Override
		public VertexConsumer setLineWidth(final float w) { return this; }

		@Override
		public net.minecraft.client.renderer.OrderedSubmitNodeCollector order(final int order) { return this; }
		@Override
		public void submitShadow(final PoseStack p, final float radius, final List<EntityRenderState.ShadowPiece> pieces) { }
		@Override
		public void submitNameTag(final PoseStack p, final @Nullable Vec3 at, final int offset, final Component name, final boolean through,
				final int light, final CameraRenderState camera) { }
		@Override
		public void submitText(final PoseStack p, final float x, final float y, final FormattedCharSequence s, final boolean shadow,
				final Font.DisplayMode mode, final int light, final int c, final int back, final int outline) { }
		@Override
		public void submitTextBackground(final PoseStack p, final float x0, final float y0, final float x1, final float y1, final int c,
				final Font.DisplayMode mode, final int light) { }
		@Override
		public void submitFlame(final PoseStack p, final EntityRenderState s, final Quaternionf r) { }
		@Override
		public void submitLeash(final PoseStack p, final EntityRenderState.LeashState s) { }
		@Override
		public <S> void submitCrumblingOverlay(final Model<? super S> model, final S state, final PoseStack p, final RenderType type, final int light,
				final int overlay, final int tint, final ModelFeatureRenderer.CrumblingOverlay o) { }
		@Override
		public void submitMovingBlock(final PoseStack p, final MovingBlockRenderState s, final int outline) { }
		@Override
		public void submitBlockModel(final PoseStack p, final RenderType type, final List<BlockStateModelPart> parts, final int[] tints,
				final int light, final int overlay, final int outline) { }
		@Override
		public void submitBreakingBlockModel(final PoseStack p, final List<BlockStateModelPart> parts, final int progress, final boolean clear) { }
		@Override
		public void submitShapeOutline(final PoseStack p, final VoxelShape shape, final RenderType type, final int c, final float w, final boolean after) { }
		@Override
		public void submitItem(final PoseStack p, final ItemDisplayContext c, final int light, final int overlay, final int outline, final int[] tints,
				final ItemQuads quads, final ItemStackRenderState.FoilType foil) { }
		@Override
		public void submitQuadParticleGroup(final QuadParticleRenderState particles) { }
		@Override
		public void submitGizmoPrimitives(final DrawableGizmoPrimitives.Group group, final CameraRenderState camera, final boolean top) { }
	}

	// ------------------------------------------------------------------ for the tests (local pages only, like SmpCarDebug)
	private void publish(final int x, final int y, final int w, final int h) {
		if (!SmpCarDebug.HERE) {
			return;
		}
		Mesh m = this.mesh;
		String s = "{\"name\":" + (this.shown == null ? "null" : SmpHud.json(this.shown.name)) + ",\"yaw\":" + this.yaw + ",\"pitch\":" + this.pitch
			+ ",\"box\":[" + x + ',' + y + ',' + w + ',' + h + "],\"liveBuffers\":" + liveBuffers + ",\"liveBytes\":" + liveBytes
			+ (m == null ? "" : ",\"done\":" + m.done + ",\"detail\":" + m.detail + ",\"cut\":" + m.cut + ",\"quads\":" + m.quads
				+ ",\"clear\":" + m.clear.size() + ",\"blocks\":" + m.blocks + ",\"failed\":" + m.failed + ",\"bytes\":" + m.bytes
				+ ",\"estimate\":" + m.estimate + ",\"cpuMs\":" + m.buildNs / 1e6 + ",\"wallMs\":" + m.wallMs + ",\"slices\":" + m.slices
				+ ",\"worstSliceMs\":" + m.worstSliceNs / 1e6 + ",\"drawMs\":" + (m.draws == 0 ? 0 : m.drawNs / 1e6 / m.draws)) + "}";
		if (!s.equals(published)) {
			published = s;
			setState(s);
		}
	}

	@JSBody(params = "s", script = "window.__smpSchemView = s;")
	private static native void setState(String s);
}
