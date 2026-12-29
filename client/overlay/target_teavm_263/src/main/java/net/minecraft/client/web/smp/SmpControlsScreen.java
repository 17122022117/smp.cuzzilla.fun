// SMP: Options → Controls... → Controller...: every controller button, always findable (owner rule: features get a
// discovery path). Part of the smp overlay, not upstream. The mapping itself lives in SmpGamepad.

package net.minecraft.client.web.smp;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

public final class SmpControlsScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int GREEN = -7351906;    // brand glow #8fd19e

	/** {button, action}; a row with a null action is a heading. Keep in step with SmpGamepad's class comment. */
	static final String[][] WORLD = {
		{"In the world", null},
		{"Left stick", "move (click: sprint)"},
		{"Right stick", "look (hold click: talk)"},
		{"RT / LT", "break / use, place"},
		{"A / B", "jump / sneak"},
		{"X", "drop (hold: stack)"},
		{"Y", "inventory"},
		{"LB / RB", "hotbar (flying: speed)"},
		{"Start / Back", "pause / chat"},
		{"Hold Back", "quick menu"},
		{"D-pad up", "camera view (hold: ping)"},
		{"D-pad down", "pick block (hold: list)"},
		{"D-pad left", "screenshot"},
		{"D-pad right", "swap offhand"},
	};
	static final String[][] MENUS = {
		{"In menus", null},
		{"Left stick", "cursor"},
		{"D-pad", "slot to slot, buttons"},
		{"LB / RB", "creative tabs"},
		{"A", "click (hold: drag)"},
		{"X", "move stack across"},
		{"Y", "right-click (hold: spread)"},
		{"B / Start", "back"},
		{"Right stick", "scroll"},
		{"In chat", "keyboard on screen"},
	};
	static final String[][] CAR_AND_GUN = {
		{"At the wheel", null},
		{"RT / LT", "throttle / brake, reverse"},
		{"Left stick", "steer (click: horn)"},
		{"A / B", "handbrake / get out"},
		{"RB / LB", "gear up / down (manual)"},
		{"X", "car menu"},
		{"D-pad up", "headlights"},
		{"D-pad right", "camera view"},
		{"", ""},
		{"With a gun", null},
		{"RT / LT", "fire / aim"},
		{"X", "reload (hold: drop)"},
	};
	private static final int ROW = 11, GAP = 6, SPLIT = 18;

	private final Screen parent;

	public SmpControlsScreen(final Screen parent) {
		super(Component.literal("Controller"));
		this.parent = parent;
	}

	static final double[] LOOK = {0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 2.5};
	static final double[] DEAD = {0.08, 0.12, 0.18, 0.24, 0.30};

	@Override
	protected void init() {
		int bw = Math.min(130, (this.width - 24) / 3), x = this.width / 2 - (bw * 3 + 8) / 2, y = this.height - 52;
		this.addRenderableWidget(Button.builder(this.lookLabel(), b -> {
			SmpGamepad.setSetting("look", Double.toString(next(LOOK, SmpGamepad.lookSpeed)));
			SmpGamepad.lookSpeed = next(LOOK, SmpGamepad.lookSpeed);
			b.setMessage(this.lookLabel());
		}).bounds(x, y, bw, 20).build());
		this.addRenderableWidget(Button.builder(this.invertLabel(), b -> {
			SmpGamepad.invertY = !SmpGamepad.invertY;
			SmpGamepad.setSetting("invert", SmpGamepad.invertY ? "1" : "0");
			b.setMessage(this.invertLabel());
		}).bounds(x + bw + 4, y, bw, 20).build());
		this.addRenderableWidget(Button.builder(this.deadLabel(), b -> {
			SmpGamepad.DEADZONE = next(DEAD, SmpGamepad.DEADZONE);
			SmpGamepad.setSetting("dead", Double.toString(SmpGamepad.DEADZONE));
			b.setMessage(this.deadLabel());
		}).bounds(x + 2 * (bw + 4), y, bw, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());
	}

	/** The next value after `now` in `steps` (wrapping), for the cycling setting buttons. */
	static double next(final double[] steps, final double now) {
		for (double v : steps) {
			if (v > now + 1e-6) {
				return v;
			}
		}
		return steps[0];
	}

	private Component lookLabel() {
		return Component.literal("Look speed: " + Math.round(SmpGamepad.lookSpeed * 100) + "%");
	}

	private Component invertLabel() {
		return Component.literal("Invert look: " + (SmpGamepad.invertY ? "ON" : "OFF"));
	}

	private Component deadLabel() {
		return Component.literal("Deadzone: " + Math.round(SmpGamepad.DEADZONE * 100) + "%");
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 10, -1);
		int lw = Math.max(this.labelWidth(WORLD), Math.max(this.labelWidth(MENUS), this.labelWidth(CAR_AND_GUN)));
		int w1 = lw + GAP + this.actionWidth(WORLD), w2 = lw + GAP + this.actionWidth(MENUS), w3 = lw + GAP + this.actionWidth(CAR_AND_GUN);
		int blockW = w1 + w2 + w3 + SPLIT * 2, blockH = WORLD.length * ROW + 2 * ROW;     // + the "plug it in" line
		int top = 24, bottom = this.height - 58;                                 // under the title, above the settings
		float scale = Math.min(1.0F, Math.min((this.width - 20) / (float) blockW, (bottom - top) / (float) blockH));
		int pw = (int) Math.ceil(blockW * scale) + 16, ph = (int) Math.ceil(blockH * scale) + 12;
		int px = (this.width - pw) / 2;
		graphics.fill(px, top - 4, px + pw, top - 4 + ph, 0xD0101415);       // a solid panel: readable over any world
		graphics.fill(px, top - 4, px + 2, top - 4 + ph, GREEN);
		graphics.pose().pushMatrix();
		graphics.pose().translate((this.width - blockW * scale) / 2.0F, top + 2);
		graphics.pose().scale(scale, scale);
		graphics.text(this.font, "Xbox, PlayStation and most pads: plug in, press a button.", 0, 0, GREY);
		this.column(graphics, WORLD, 0, 2 * ROW, lw);
		this.column(graphics, MENUS, w1 + SPLIT, 2 * ROW, lw);
		this.column(graphics, CAR_AND_GUN, w1 + w2 + SPLIT * 2, 2 * ROW, lw);
		graphics.pose().popMatrix();
	}

	private int labelWidth(final String[][] rows) {
		int w = 0;
		for (String[] r : rows) {
			if (r[1] != null) {
				w = Math.max(w, this.font.width(r[0]));
			}
		}
		return w;
	}

	private int actionWidth(final String[][] rows) {
		int w = 0;
		for (String[] r : rows) {
			w = Math.max(w, r[1] == null ? this.font.width(r[0]) - this.labelWidth(rows) - GAP : this.font.width(r[1]));
		}
		return w;
	}

	private void column(final GuiGraphicsExtractor graphics, final String[][] rows, final int x, int y, final int lw) {
		for (String[] r : rows) {
			if (r[1] == null) {
				graphics.text(this.font, r[0], x, y, GREEN);
			} else {
				graphics.text(this.font, r[0], x, y, -1);
				graphics.text(this.font, r[1], x + lw + GAP, y, GREY);
			}
			y += ROW;
		}
	}
}
