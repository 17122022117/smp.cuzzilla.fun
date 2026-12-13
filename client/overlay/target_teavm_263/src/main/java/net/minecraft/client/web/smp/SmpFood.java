// SMP: AppleSkin-style food bar (owner 2026-12-10). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;

/**
 * Over vanilla's hunger icons (Hud.webFoodOverlay, right after extractFood, same layout: icon i at xRight - i*8 - 9):
 * your saturation as a gold frame around the icons it covers; holding a food, the hunger it would restore flashes in
 * and its saturation frame flashes too (capped at 20, like eating).
 */
public final class SmpFood {
	private static final Identifier FULL = Identifier.withDefaultNamespace("hud/food_full");
	private static final Identifier HALF = Identifier.withDefaultNamespace("hud/food_half");
	private static final int GOLD = 0xE8C030;
	private static float lastSat;
	private static int lastPreview;

	private SmpFood() {
	}

	static boolean draw(final GuiGraphicsExtractor g, final Player p, final int y, final int xRight) {
		int food = p.getFoodData().getFoodLevel();
		float sat = p.getFoodData().getSaturationLevel();
		lastSat = sat;
		FoodProperties f = held(p);
		if (f != null && food >= 20 && !f.canAlwaysEat()) {
			f = null;                                // full and it isn't always-edible: you can't eat it, nothing to preview (CMAP-9)
		}
		lastPreview = f == null ? 0 : Math.min(20, food + f.nutrition()) - food;
		long t = System.currentTimeMillis();
		int pulse = (int) (128 + 110 * Math.sin(t / 160.0));              // 18..238 alpha
		frame(g, xRight, y, sat, 0xFF000000 | GOLD);
		if (f != null) {
			int to = Math.min(20, food + f.nutrition());
			for (int i = 0; i < 10; i++) {
				int x = xRight - i * 8 - 9;
				int lo = i * 2, hi = i * 2 + 2;                                 // the points this icon shows
				if (hi <= food || lo >= to) {
					continue;
				}
				boolean whole = to >= hi;
				g.blitSprite(RenderPipelines.GUI_TEXTURED, whole ? FULL : HALF, x, y, 9, 9, (pulse << 24) | 0xFFFFFF);
			}
			float newSat = Math.min(to, sat + f.saturation());
			if (newSat > sat) {
				frame(g, xRight, y, newSat, (pulse << 24) | GOLD);
			}
			return true;                                                       // flashing: rebuild every tick
		}
		return false;
	}

	/** Gold frames around the icons covered by `sat` points (the last one partly: a shorter top edge). */
	private static void frame(final GuiGraphicsExtractor g, final int xRight, final int y, final float sat, final int color) {
		for (int i = 0; i < 10; i++) {
			float part = Math.min(2F, sat - i * 2) / 2F;
			if (part <= 0) {
				break;
			}
			int x = xRight - i * 8 - 9;
			int w = Math.max(1, Math.round(9 * part));
			g.fill(x + 9 - w, y, x + 9, y + 1, color);                       // top (from the right, like the bar fills)
			g.fill(x + 9 - w, y + 8, x + 9, y + 9, color);                   // bottom
			if (part >= 1F) {
				g.fill(x, y, x + 1, y + 9, color);
				g.fill(x + 8, y, x + 9, y + 9, color);
			}
		}
	}

	private static FoodProperties held(final Player p) {
		ItemStack m = p.getMainHandItem();
		FoodProperties f = m.get(DataComponents.FOOD);
		if (f == null) {
			f = p.getOffhandItem().get(DataComponents.FOOD);
		}
		return f;
	}

	static String state() {
		return "{\"sat\":" + lastSat + ",\"preview\":" + lastPreview + "}";
	}
}
