// SMP: the minimap (owner 2026-12-10, Xaero-style but fair). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;

/**
 * A north-up map of the surface around you, top-right: vanilla map colours of the top block with height shading
 * (darker going down to the north, like paper maps), one pixel per block, repainted a few rows per frame from the
 * chunks your client has loaded. Fair (owner: "make sure players can't use the minimap as ESP"): it reads only the top
 * block of each column (the WORLD_SURFACE heightmap: what a vanilla map or a look from the sky shows) and, in water, how
 * deep the water goes; never a block under the surface, never an entity. No cave view: where the dimension has a
 * ceiling (the nether) it says "no map here". No players or mobs on it (the locator bar is off for the same reason).
 * Transparent tops (glass roofs) stay dark rather than showing what's under them. Your arrow and your waypoints only,
 * plus the one exception the server makes (friends who don't hide: SmpFriends draws the positions it sent, DECISIONS § Friends).
 */
public final class SmpMinimap {
	static final int TEX = 128;
	private static final Identifier ID = Identifier.fromNamespaceAndPath("smp", "minimap");
	private static final int VOID = 0xFF101214;
	private static NativeImage img;
	private static DynamicTexture tex;
	private static int cx = Integer.MIN_VALUE, cz, row, painted;
	private static String dim = "";
	private static boolean ceiling;
	static boolean shown;
	private static int tick;

	private SmpMinimap() {
	}

	static boolean shown() {
		return shown;
	}

	static void frame(final Minecraft mc) {
		ceiling = mc.level.dimensionType().hasCeiling();
		if (ceiling) {
			return;
		}
		if (tex == null) {
			img = new NativeImage(TEX, TEX, true);
			img.fillRect(0, 0, TEX, TEX, VOID);
			tex = new DynamicTexture(() -> "smp minimap", img);
			mc.getTextureManager().register(ID, tex);
		}
		int px = mc.player.getBlockX(), pz = mc.player.getBlockZ();
		String d = mc.level.dimension().identifier().toString();
		// re-centre before the shown square (size s) reaches the texture's edge: big sizes re-centre sooner (review CMAP-2)
		int slack = Math.max(4, Math.min(24, (TEX - SmpHud.size) / 2));
		if (!d.equals(dim)) {                                               // another dimension: a full repaint follows
			dim = d;
			cx = px;
			cz = pz;
			row = 0;
			painted = 0;
		} else if (Math.abs(px - cx) > slack || Math.abs(pz - cz) > slack) {
			shift(mc, px - cx, pz - cz);                                    // keep what's painted, paint only the new edge
			cx = px;
			cz = pz;
		}
		if (++tick % 2 != 0) {                                            // every other frame: cheap on slow devices
			return;
		}
		for (int n = 0; n < 8; n++) {                                     // 8 rows each time: the whole map in 32 frames
			int z = cz - TEX / 2 + row;
			for (int col = 0; col < TEX; col++) {
				img.setPixel(col, row, color(mc, cx - TEX / 2 + col, z));
			}
			row = (row + 1) % TEX;
			painted = Math.min(TEX, painted + 1);
		}
		tex.upload();
	}

	private static int color(final Minecraft mc, final int x, final int z) {
		if (!mc.level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
			return VOID;
		}
		int p = packed(mc, x, z);
		return p == 0 ? VOID : MapColor.getColorFromPackedId(p);
	}

	/**
	 * What a column looks like from above as a vanilla map byte (colour id × 4 + shade; 0 = nothing to show). The chunk
	 * must be loaded. The only place the map code reads blocks: the minimap and the world map (SmpWorldMap) both use it.
	 */
	private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos(), DEPTH = new BlockPos.MutableBlockPos();

	static int packed(final Minecraft mc, final int x, final int z) {
		int top = mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
		if (top < mc.level.getMinY()) {
			return 0;
		}
		BlockPos.MutableBlockPos p = POS.set(x, top, z);                  // one reused position: ~1000 columns a frame
		BlockState s = mc.level.getBlockState(p);
		MapColor c = s.getMapColor(mc.level, p);
		if (c == MapColor.NONE) {
			return 0;
		}
		MapColor.Brightness b;
		FluidState fl = s.getFluidState();
		if (!fl.isEmpty()) {                                               // water: deeper is darker, like vanilla maps
			int depth = 0;
			BlockPos.MutableBlockPos q = DEPTH.set(x, top, z);
			while (depth < 10 && !mc.level.getBlockState(q.move(0, -1, 0)).getFluidState().isEmpty()) {
				depth++;
			}
			b = depth < 2 ? MapColor.Brightness.HIGH : depth < 5 ? MapColor.Brightness.NORMAL : MapColor.Brightness.LOW;
		} else {
			int north = mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z - 1) - 1;
			b = top > north ? MapColor.Brightness.HIGH : top < north ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
		}
		return c.getPackedId(b) & 0xFF;
	}

	/** Moves the picture by (dx, dz) blocks and paints the strips that came into view. */
	private static void shift(final Minecraft mc, final int dx, final int dz) {
		if (Math.abs(dx) >= TEX || Math.abs(dz) >= TEX) {
			row = 0;
			painted = 0;
			return;
		}
		int[] old = new int[TEX * TEX];
		for (int r = 0; r < TEX; r++) {
			for (int c = 0; c < TEX; c++) {
				old[r * TEX + c] = img.getPixel(c, r);
			}
		}
		int ncx = cx + dx, ncz = cz + dz;
		for (int r = 0; r < TEX; r++) {
			int or = r + dz;
			for (int c = 0; c < TEX; c++) {
				int oc = c + dx;
				if (or >= 0 && or < TEX && oc >= 0 && oc < TEX) {
					img.setPixel(c, r, old[or * TEX + oc]);
				} else {
					img.setPixel(c, r, color(mc, ncx - TEX / 2 + c, ncz - TEX / 2 + r));
				}
			}
		}
		tex.upload();
	}

	static int shownSize;

	static boolean draw(final GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		// never more than a third of the screen's height: a 128 map on a phone's short GUI covered half of it (CMAP-15)
		int s = Math.min(SmpHud.size, Math.max(32, Math.min(g.guiHeight() / 3, SmpHud.minimapRoom(g.guiWidth(), g.guiHeight()))));
		shownSize = s;
		int x0 = g.guiWidth() - s - 4, y0 = 4 + SmpHud.effectRows(mc);
		x0 += (int) Math.round((s + 12) * SmpReel.mapAway(g.guiWidth(), x0, y0 + s + 14));   // a lucky block's strip needs the corner: it slides out and back
		g.fill(x0 - 1, y0 - 1, x0 + s + 1, y0 + s + 1, 0xC0050607);
		shown = true;
		if (ceiling || tex == null) {
			g.centeredText(mc.font, ceiling ? "no map here" : "…", x0 + s / 2, y0 + s / 2 - 4, -6250336);
			return false;
		}
		int px = mc.player.getBlockX(), pz = mc.player.getBlockZ();
		float u = px - cx + TEX / 2F - s / 2F, v = pz - cz + TEX / 2F - s / 2F;
		g.blit(RenderPipelines.GUI_TEXTURED, ID, x0, y0, u, v, s, s, TEX, TEX);
		SmpWaypoints.drawOnMap(g, x0, y0, s, px, pz);
		SmpShopMarkers.drawOnMap(g, x0, y0, s, px, pz);       // chest shops (under the pings and your arrow)
		SmpCarOwn.drawOnMap(g, x0, y0, s, px, pz);
		SmpFriends.drawOnMap(g, x0, y0, s, px, pz);                         // only what the server sent (see there)
		SmpPings.drawOnMap(g, x0, y0, s, px, pz);
		float yaw = mc.player.getYRot();
		g.pose().pushMatrix();
		g.pose().translate(x0 + s / 2F, y0 + s / 2F);
		g.pose().rotate((float) Math.toRadians(yaw + 180F));
		g.fill(-1, -4, 1, 3, 0xFFFFFFFF);                                  // the arrow: a shaft and a head, pointing up
		g.fill(-3, -2, 3, -1, 0xFFFFFFFF);
		g.fill(-2, -3, 2, -2, 0xFFFFFFFF);
		g.pose().popMatrix();
		g.centeredText(mc.font, "N", x0 + s / 2, y0 + 2, -6250336);
		String xyz = px + " " + mc.player.getBlockY() + " " + pz;
		int half = mc.font.width(xyz) / 2;           // a long line stays on screen (centred under the map when it fits)
		g.centeredText(mc.font, xyz, Math.min(x0 + s / 2, g.guiWidth() - 2 - half + Math.max(0, x0 + s + 4 - g.guiWidth()) * 3), y0 + s + 3, -1);
		return true;
	}

	/** The map pixel for a world column (tests: what the map shows there), or 0 outside the painted area. */
	static int at(final int x, final int z) {
		int col = x - cx + TEX / 2, r = z - cz + TEX / 2;
		return img == null || col < 0 || r < 0 || col >= TEX || r >= TEX ? 0 : img.getPixel(col, r);
	}

	static String state() {
		Minecraft mc0 = Minecraft.getInstance();
		return "{\"ceiling\":" + ceiling + ",\"painted\":" + painted + ",\"centre\":[" + cx + "," + cz + "],\"shown\":" + shown
			+ ",\"top\":" + (4 + (mc0.player == null ? 0 : SmpHud.effectRows(mc0)))
			+ ",\"under\":" + (img == null ? 0 : img.getPixel(TEX / 2, TEX / 2)) + ",\"size\":" + shownSize
			+ ",\"guiH\":" + mc0.getWindow().getGuiScaledHeight() + "}";
	}
}
