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
 * holding a food you can eat, the hunger it would restore flashes in, and the saturation you would GAIN flashes as a gold
 * outline hugging the icons it adds to (AppleSkin-style, client/icons/make_saturation.py), capped at 20 like eating. The
 * saturation you already have is never drawn (owner 2026-12-26: "i only want it to show what eating will give you back").
 */
public final class SmpFood {
	private static final Identifier FULL = Identifier.withDefaultNamespace("hud/food_full");
	private static final Identifier HALF = Identifier.withDefaultNamespace("hud/food_half");
	private static final Identifier SAT_FULL = Identifier.fromNamespaceAndPath("smp", "hud/saturation_full");
	private static final Identifier SAT_HALF = Identifier.fromNamespaceAndPath("smp", "hud/saturation_half");
	private static float lastSat;
	private static int lastPreview;
	/** What was drawn in gold last: "from", "to" (saturation points) and the icons ("3:half"), "null" for nothing. */
	private static String lastGold = "null";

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
		lastGold = "null";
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
			gained(g, xRight, y, sat, newSat, (pulse << 24) | 0xFFFFFF);
			return true;                                                       // flashing: rebuild every tick
		}
		return false;
	}

	/** Gold outlines on the icons that would show more saturation than now; one already half covered comes up as a whole one. */
	private static void gained(final GuiGraphicsExtractor g, final int xRight, final int y, final float from, final float to, final int color) {
		StringBuilder icons = new StringBuilder();
		for (int i = 0; i < 10; i++) {
			int now = cover(from, i), then = cover(to, i);
			if (then <= now) {
				continue;
			}
			g.blitSprite(RenderPipelines.GUI_TEXTURED, then == 2 ? SAT_FULL : SAT_HALF, xRight - i * 8 - 9, y, 9, 9, color);
			icons.append(icons.isEmpty() ? "\"" : ",\"").append(i).append(then == 2 ? ":full\"" : ":half\"");
		}
		if (!icons.isEmpty()) {
			lastGold = "{\"from\":" + from + ",\"to\":" + to + ",\"icons\":[" + icons + "]}";
		}
	}

	/** How much of icon i (2 points each) this much saturation covers: 0, 1 (half) or 2 (whole). */
	private static int cover(final float sat, final int i) {
		float part = sat - i * 2;
		return part >= 1.5F ? 2 : part >= 0.5F ? 1 : 0;
	}

	private static FoodProperties held(final Player p) {
		ItemStack m = p.getMainHandItem();
		FoodProperties f = m.get(DataComponents.FOOD);
		if (f == null) {
			f = p.getOffhandItem().get(DataComponents.FOOD);
		}
		return f;
	}

	/** window.__smpHud.food: "sat" = the real saturation, "gold" = what is drawn. */
	static String state() {
		return "{\"sat\":" + lastSat + ",\"preview\":" + lastPreview + ",\"gold\":" + lastGold + "}";
	}
}
