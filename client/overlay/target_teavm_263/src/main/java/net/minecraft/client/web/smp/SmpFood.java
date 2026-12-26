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
 * your saturation as a gold outline hugging the icons it covers (AppleSkin-style, client/icons/make_saturation.py; the
 * owner found the old square frames ugly, 2026-12-15); holding a food, the hunger it would restore flashes in and its
 * saturation outline flashes too (capped at 20, like eating).
 */
public final class SmpFood {
	private static final Identifier FULL = Identifier.withDefaultNamespace("hud/food_full");
	private static final Identifier HALF = Identifier.withDefaultNamespace("hud/food_half");
	private static final Identifier SAT_FULL = Identifier.fromNamespaceAndPath("smp", "hud/saturation_full");
	private static final Identifier SAT_HALF = Identifier.fromNamespaceAndPath("smp", "hud/saturation_half");
	private static float lastSat;
	private static int lastPreview;
	private static boolean lastHidden;
	/** At this much food (4 of 10 icons) the row is back in a car too: sprinting stops at 6. */
	private static final int LOW = 8;

	private SmpFood() {
	}

	/**
	 * Hud.webHideFood: no food row in one of our cars, driver or passenger (owner 2026-12-26: "hunger saturation bar shows
	 * while in car?"). It comes back when hunger is low or the player holds food. The air bubbles then take its row.
	 */
	static boolean hidden(final Player p) {
		boolean hide = p != null && p == net.minecraft.client.Minecraft.getInstance().player && p.isPassenger()
			&& SmpCarNet.myCar != 0 && p.getFoodData().getFoodLevel() > LOW && held(p) == null;
		lastHidden = hide;
		return hide;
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
		frame(g, xRight, y, sat, 0xFFFFFFFF);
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
				frame(g, xRight, y, newSat, (pulse << 24) | 0xFFFFFF);
			}
			return true;                                                       // flashing: rebuild every tick
		}
		return false;
	}

	/** Gold outlines on the icons covered by `sat` points (a half outline on the last one when it covers 1 point). */
	private static void frame(final GuiGraphicsExtractor g, final int xRight, final int y, final float sat, final int color) {
		for (int i = 0; i < 10; i++) {
			float part = Math.min(2F, sat - i * 2);
			if (part < 0.5F) {
				break;
			}
			int x = xRight - i * 8 - 9;
			g.blitSprite(RenderPipelines.GUI_TEXTURED, part >= 1.5F ? SAT_FULL : SAT_HALF, x, y, 9, 9, color);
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
		return "{\"sat\":" + lastSat + ",\"preview\":" + lastPreview + ",\"hidden\":" + lastHidden + "}";
	}
}
