// SMP: the fullscreen world map (J; owner 2026-12-10: "a fullscreen map key that shows their waypoints and stuff like
// xaeros"). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.material.MapColor;

/**
 * Xaero's-World-Map-style fullscreen map of what you've explored (SmpWorldMap): drag to move, scroll (or − / +) to
 * zoom around the cursor, Space or "Me" to come back to yourself, right-click to drop a waypoint there. Your
 * waypoints (name, colour; off-screen ones pinned to the edge pointing their way), your arrow, the coordinates under
 * the cursor. Same fairness as the minimap: it only shows what SmpWorldMap remembered (surface you've seen), no
 * players, no mobs, except friends whose position the server sent (SmpFriends). Not a pause screen (multiplayer never pauses anyway): close it with J or Esc.
 */
public final class SmpMapScreen extends Screen {
	private static final Identifier ID = Identifier.fromNamespaceAndPath("smp", "worldmap");
	private static final double[] ZOOMS = {0.125, 0.25, 0.5, 1, 2, 4, 8, 16};     // blocks per GUI pixel
	private static final int BG = 0xFF0B0D0F, GREY = -6250336;
	private static final int[] ABGR = new int[256];
	private static int zoomIdx = 3;                                                 // remembered while the page lives
	private final Screen parent;
	private NativeImage img;
	private DynamicTexture tex;
	private int tw, th, f;
	private double cx, cz;
	private boolean follow = true;
	private double paintedX = Double.NaN, paintedZ, paintedZoom;
	private int paintedVersion = -1, sinceVersion;
	private int mouseX, mouseY;

	static {
		for (int p = 4; p < 256; p++) {
			ABGR[p] = ARGB.toABGR(MapColor.getColorFromPackedId(p));
		}
	}

	public SmpMapScreen(final Screen parent) {
		super(Component.literal("Map"));
		this.parent = parent;
	}

	private static final int MARGIN = 18;

	private double zoom() {
		return ZOOMS[zoomIdx];
	}

	@Override
	protected void init() {
		if (this.minecraft.player != null && this.follow) {
			this.cx = this.minecraft.player.getX();
			this.cz = this.minecraft.player.getZ();
		}
		this.f = Math.max(1, (this.width + 479) / 480);                              // ≤ 480 texels across: cheap repaints
		// + MARGIN: room for the shift left after snapping (up to one block = 8 texels at 8:1, review CMAP-12)
		int w = this.width / this.f + MARGIN, h = this.height / this.f + MARGIN;
		if (this.img == null || w != this.tw || h != this.th) {
			this.release();
			this.tw = w;
			this.th = h;
			this.img = new NativeImage(w, h, true);
			this.tex = new DynamicTexture(() -> "smp world map", this.img);
			this.minecraft.getTextureManager().register(ID, this.tex);
			this.paintedX = Double.NaN;
		}
		int y = this.height - 24, x = this.width - 4;
		this.addRenderableWidget(Button.builder(Component.literal("Done"), b -> this.onClose()).bounds(x -= 50, y, 50, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Me"), b -> this.follow = true).bounds(x -= 34, y, 30, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("+"), b -> this.zoomAt(-1, this.width / 2.0, this.height / 2.0))
			.bounds(x -= 24, y, 20, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("−"), b -> this.zoomAt(1, this.width / 2.0, this.height / 2.0))
			.bounds(x -= 24, y, 20, 20).build());
	}

	private void release() {
		if (this.tex != null) {
			this.minecraft.getTextureManager().release(ID);                          // closes the texture + its image
			this.tex = null;
			this.img = null;
		}
	}

	@Override
	public void removed() {
		this.release();
		SmpWorldMap.save();
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	// ------------------------------------------------------------------ world <-> screen
	private double ox() {                                         // where the texture's centre is on screen (drawn at -pad)
		return this.tw / 2 * this.f - (MARGIN - 2) / 2 * this.f;
	}

	private double oy() {                                         // where the texture's centre is on screen (drawn at -pad)
		return this.th / 2 * this.f - (MARGIN - 2) / 2 * this.f;
	}

	private double worldX(final double sx) {
		return this.cx + (sx - this.ox()) * this.zoom();
	}

	private double worldZ(final double sy) {
		return this.cz + (sy - this.oy()) * this.zoom();
	}

	private double screenX(final double wx) {
		return this.ox() + (wx - this.cx) / this.zoom();
	}

	private double screenY(final double wz) {
		return this.oy() + (wz - this.cz) / this.zoom();
	}

	private void zoomAt(final int step, final double sx, final double sy) {
		int ni = Math.max(0, Math.min(ZOOMS.length - 1, zoomIdx + step));
		if (ni == zoomIdx) {
			return;
		}
		double wx = this.worldX(sx), wz = this.worldZ(sy);                          // keep the point under the cursor
		zoomIdx = ni;
		if (!this.follow) {
			this.cx = wx - (sx - this.ox()) * this.zoom();
			this.cz = wz - (sy - this.oy()) * this.zoom();
		}
	}

	// ------------------------------------------------------------------ input
	@Override
	public boolean mouseScrolled(final double x, final double y, final double sx, final double sy) {
		if (sy != 0) {
			this.zoomAt(sy > 0 ? -1 : 1, x, y);
		}
		return true;
	}

	@Override
	public boolean mouseDragged(final MouseButtonEvent e, final double dx, final double dy) {
		if (super.mouseDragged(e, dx, dy)) {
			return true;
		}
		if (e.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT) {
			this.follow = false;
			this.cx -= dx * this.zoom();
			this.cz -= dy * this.zoom();
		}
		return true;
	}

	private long askedAt;                      // touch: when (and where) the first long-press asked for a waypoint
	private double askedX, askedY;

	@Override
	public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
		if (super.mouseClicked(e, doubleClick)) {
			return true;
		}
		if (e.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT && this.minecraft.level != null && this.minecraft.player != null) {
			int x = (int) Math.floor(this.worldX(e.x())), z = (int) Math.floor(this.worldZ(e.y()));
			int y = this.minecraft.player.getBlockY();
			// under a roof (the Nether) the surface is the bedrock ceiling: keep your own height there
			if (!SmpWorldMap.ceiling() && this.minecraft.level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
				y = this.minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
			}
			// a still finger on a phone is a long-press = right click: there it takes a second one on the same spot, so
			// holding the map to look at it doesn't drop waypoints (review CMAP-17)
			if (SmpTouch.rightFromTouch()) {
				long now = System.currentTimeMillis();
				boolean again = this.askedAt > 0 && now - this.askedAt < 4000 && Math.abs(e.x() - this.askedX) <= 12 && Math.abs(e.y() - this.askedY) <= 12;
				if (!again) {
					this.askedAt = now;
					this.askedX = e.x();
					this.askedY = e.y();
					return true;
				}
				this.askedAt = 0;
			}
			SmpWaypoints.addAt(null, x, y, z);
			return true;
		}
		return true;
	}

	@Override
	public boolean keyPressed(final KeyEvent e) {
		if (SmpHud.keyWorldMap != null && SmpHud.keyWorldMap.matches(e)) {
			this.onClose();
			return true;
		}
		if (e.key() == com.mojang.blaze3d.platform.InputConstants.KEY_SPACE) {
			this.follow = true;
			return true;
		}
		return super.keyPressed(e);
	}

	// ------------------------------------------------------------------ drawing
	/** Paint the texture centred on (px, pz), a texel corner (snapped), so small moves only shift it. */
	private void paint(final double px, final double pz) {
		double bpt = this.zoom() * this.f;
		double x0 = px - this.tw / 2 * bpt, z0 = pz - this.th / 2 * bpt;
		int[] col = new int[this.tw];
		for (int i = 0; i < this.tw; i++) {
			col[i] = (int) Math.floor(x0 + (i + 0.5) * bpt);
		}
		for (int j = 0; j < this.th; j++) {
			int bz = (int) Math.floor(z0 + (j + 0.5) * bpt);
			for (int i = 0; i < this.tw; i++) {
				int p = SmpWorldMap.get(col[i], bz);
				this.img.setPixelABGR(i, j, p < 4 ? BG : ABGR[p]);
			}
		}
		this.tex.upload();
	}

	@Override
	public void extractBackground(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		g.fill(0, 0, this.width, this.height, BG);
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		this.mouseX = mouseX;
		this.mouseY = mouseY;
		net.minecraft.client.Minecraft mc = this.minecraft;
		if (mc.player == null || this.img == null) {
			super.extractRenderState(g, mouseX, mouseY, a);
			return;
		}
		if (this.follow) {
			this.cx = mc.player.getX();
			this.cz = mc.player.getZ();
		}
		// repaint at most once per block walked: at 4:1 / 8:1 a texel is a fraction of a block, and snapping to it
		// repainted the whole texture nearly every frame while you moved (the blit shift covers the rest)
		double step = Math.max(this.zoom() * this.f, 1.0);
		double snapX = Math.floor(this.cx / step) * step, snapZ = Math.floor(this.cz / step) * step;
		boolean moved = Double.isNaN(this.paintedX) || this.paintedZoom != this.zoom() || snapX != this.paintedX || snapZ != this.paintedZ;
		boolean news = SmpWorldMap.version != this.paintedVersion && ++this.sinceVersion >= 10;   // new terrain: ~3×/s
		if (moved || news) {
			this.paint(snapX, snapZ);
			this.paintedX = snapX;
			this.paintedZ = snapZ;
			this.paintedZoom = this.zoom();
			this.paintedVersion = SmpWorldMap.version;
			this.sinceVersion = 0;
		}
		// painted for the snapped centre: shift by what's left over (less than one texel)
		int sx = (int) Math.round((this.paintedX - this.cx) / this.zoom());
		int sy = (int) Math.round((this.paintedZ - this.cz) / this.zoom());
		int pad = (MARGIN - 2) / 2 * this.f;                                       // the extra margin, centred (as in ox/oy)
		g.blit(RenderPipelines.GUI_TEXTURED, ID, sx - pad, sy - pad, 0F, 0F, this.tw * this.f, this.th * this.f, this.tw, this.th, this.tw, this.th);
		if (SmpWorldMap.ceiling()) {
			g.centeredText(this.font, "no map here (the nether has a roof)", this.width / 2, this.height / 2 - 20, GREY);
		}
		// the Nether: your Overworld waypoints where a portal here would lead (x/8, z/8), dimmed (review CMAP-20)
		java.util.List<SmpWaypoints.Wp> over = SmpWaypoints.overworldInNether(mc);
		if (!over.isEmpty() && SmpWorldMap.ceiling()) {
			g.centeredText(this.font, "your Overworld waypoints, at their Nether spots", this.width / 2, this.height / 2 - 8, GREY);
		}
		for (SmpWaypoints.Wp w : over) {
			double wx = this.screenX(w.x + 0.5), wy = this.screenY(w.z + 0.5);
			if (wx < 6 || wy < 18 || wx > this.width - 6 || wy > this.height - 30) {
				continue;
			}
			int x = (int) wx, y = (int) wy, c = 0xA0000000 | w.color;
			g.fill(x - 3, y - 3, x + 4, y + 4, 0xA0050607);
			g.fill(x - 1, y - 1, x + 2, y + 2, c);
			String label = w.name + " (overworld)";
			int lw = this.font.width(label);
			g.fill(x - lw / 2 - 2, y - 15, x + lw / 2 + 2, y - 5, 0x80050607);
			g.centeredText(this.font, label, x, y - 14, 0xFFB0B0B0);
		}
		// waypoints: dot + name; off-screen ones pinned to the edge
		for (SmpWaypoints.Wp w : SmpWaypoints.list()) {
			if (!w.on) {
				continue;
			}
			double wx = this.screenX(w.x + 0.5), wy = this.screenY(w.z + 0.5);
			boolean inside = wx >= 6 && wy >= 18 && wx <= this.width - 6 && wy <= this.height - 30;
			int x = (int) Math.max(6, Math.min(this.width - 6, wx)), y = (int) Math.max(18, Math.min(this.height - 30, wy));
			int c = 0xFF000000 | w.color;
			g.fill(x - 3, y - 3, x + 4, y + 4, 0xFF050607);
			g.fill(x - 2, y - 2, x + 3, y + 3, c);
			if (inside) {
				String label = w.name;
				int lw = this.font.width(label);
				g.fill(x - lw / 2 - 2, y - 15, x + lw / 2 + 2, y - 5, 0xA0050607);
				g.centeredText(this.font, label, x, y - 14, c);
			}
		}
		SmpShopMarkers.drawOnWorldMap(g, this::screenX, this::screenY, this.width, this.height);    // chest shops
		// your own parked cars (only you are told where they are): a car mark + its name; off-screen ones at the edge
		for (fun.cuzzilla.smp.cars.net.CarCodec.Own c : SmpCarOwn.all()) {
			if (!SmpCarOwn.here(mc, c.world)) {
				continue;
			}
			double wx = this.screenX(c.x + 0.5), wy = this.screenY(c.z + 0.5);
			boolean inside = wx >= 6 && wy >= 18 && wx <= this.width - 6 && wy <= this.height - 30;
			int x = (int) Math.max(6, Math.min(this.width - 6, wx)), y = (int) Math.max(18, Math.min(this.height - 30, wy));
			SmpCarOwn.mark(g, x, y, c.flags);
			if (inside) {
				int lw = this.font.width(c.name);
				g.fill(x - lw / 2 - 2, y - 16, x + lw / 2 + 2, y - 6, 0xA0050607);
				g.centeredText(this.font, c.name, x, y - 15, 0xFFC8A24A);
			}
		}
		String friend = SmpFriends.drawOnWorldMap(g, this.font, this::screenX, this::screenY, this.width, this.height, mouseX, mouseY);
		SmpPings.drawOnWorldMap(g, this.font, this::screenX, this::screenY, this.width, this.height);   // QoL batch 4 #14
		// you: an arrow pointing where you look
		double px = this.screenX(mc.player.getX()), pz = this.screenY(mc.player.getZ());
		if (px >= 0 && pz >= 0 && px <= this.width && pz <= this.height) {
			g.pose().pushMatrix();
			g.pose().translate((float) px, (float) pz);
			g.pose().rotate((float) Math.toRadians(mc.player.getYRot() + 180F));
			g.pose().scale(1.5F, 1.5F);
			g.fill(-1, -4, 1, 3, 0xFFFFFFFF);
			g.fill(-3, -2, 3, -1, 0xFFFFFFFF);
			g.fill(-2, -3, 2, -2, 0xFFFFFFFF);
			g.pose().popMatrix();
		}
		// top: title + zoom; bottom: what's under the cursor + how it works
		g.fill(0, 0, this.width, 14, 0xA0050607);
		g.text(this.font, "map · " + mc.level.dimension().identifier().getPath().replace('_', ' '), 4, 3, -1);
		String z = this.zoom() >= 1 ? "1:" + (int) this.zoom() : (int) (1 / this.zoom()) + ":1";
		g.text(this.font, z, this.width - 4 - this.font.width(z), 3, GREY);
		g.centeredText(this.font, "N ↑", this.width / 2, 3, GREY);
		String hover = friend;
		for (SmpWaypoints.Wp w : SmpWaypoints.list()) {
			if (w.on && Math.abs(this.screenX(w.x + 0.5) - mouseX) <= 4 && Math.abs(this.screenY(w.z + 0.5) - mouseY) <= 4) {
				double d = Math.sqrt(Math.pow(w.x + 0.5 - mc.player.getX(), 2) + Math.pow(w.z + 0.5 - mc.player.getZ(), 2));
				hover = w.name + " · " + w.x + " " + w.y + " " + w.z + " · " + (int) d + " m";
			}
		}
		for (fun.cuzzilla.smp.cars.net.CarCodec.Own c : SmpCarOwn.all()) {
			if (SmpCarOwn.here(mc, c.world) && Math.abs(this.screenX(c.x + 0.5) - mouseX) <= 5 && Math.abs(this.screenY(c.z + 0.5) - mouseY) <= 5) {
				double d = Math.sqrt(Math.pow(c.x + 0.5 - mc.player.getX(), 2) + Math.pow(c.z + 0.5 - mc.player.getZ(), 2));
				hover = "your car: " + c.name + " · " + c.x + " " + c.y + " " + c.z + " · " + (int) d + " m"
					+ ((c.flags & fun.cuzzilla.smp.cars.net.Net.OWN_WRECKED) != 0 ? " · wrecked" : "")
					+ ((c.flags & fun.cuzzilla.smp.cars.net.Net.OWN_DRIVEN) != 0 ? " · someone is driving it" : "");
			}
		}
		if (hover == null) {
			hover = SmpShopMarkers.hover(this::screenX, this::screenY, mouseX, mouseY);
		}
		if (hover == null) {
			hover = (int) Math.floor(this.worldX(mouseX)) + "  " + (int) Math.floor(this.worldZ(mouseY));
		}
		if (this.askedAt > 0 && System.currentTimeMillis() - this.askedAt < 4000) {
			hover = "hold the same spot again to add a waypoint";
		}
		g.fill(0, this.height - 28, this.width, this.height, 0xA0050607);
		g.text(this.font, hover, 4, this.height - 24, -1);
		String help = SmpInput.text("drag: move · scroll: zoom · right-click: waypoint · space: back to you · "
			+ SmpHud.keyName(SmpHud.keyWorldMap) + ": close",
			"drag: move · + and −: zoom · hold a spot: waypoint", "A + stick: move · right stick: zoom · Y: waypoint · B: close");
		if (this.font.width(help) > this.width - 144) {
			help = SmpInput.text("drag · scroll · right-click: waypoint · " + SmpHud.keyName(SmpHud.keyWorldMap),
				"drag · hold: waypoint", "Y: waypoint · B: close");
		}
		g.text(this.font, help, 4, this.height - 12, GREY);
		super.extractRenderState(g, mouseX, mouseY, a);
	}

	/** Tests: what the screen shows. */
	String state() {
		return "{\"open\":true,\"follow\":" + this.follow + ",\"zoom\":" + this.zoom() + ",\"centre\":[" + (int) Math.floor(this.cx) + ","
			+ (int) Math.floor(this.cz) + "],\"texture\":[" + this.tw + "," + this.th + "],\"asked\":" + (this.askedAt > 0)
			+ ",\"over\":" + SmpWaypoints.overworldInNether(this.minecraft).size() + "}";
	}
}
