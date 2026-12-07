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
		{"LB / RB", "hotbar"},
		{"Start / Back", "pause / chat"},
		{"D-pad up", "camera view"},
		{"D-pad down", "pick block (hold: list)"},
		{"D-pad left", "screenshot"},
		{"D-pad right", "swap offhand"},
	};
	static final String[][] MENUS = {
		{"In menus", null},
		{"Left stick", "cursor"},
		{"D-pad", "slot to slot"},
		{"A", "click (hold: drag)"},
		{"X", "move stack across"},
		{"Y", "right-click (half)"},
		{"B / Start", "back"},
		{"Right stick", "scroll"},
		{"In chat", "keyboard on screen"},
	};
	private static final int ROW = 11, GAP = 6, SPLIT = 18;

	private final Screen parent;

	public SmpControlsScreen(final Screen parent) {
		super(Component.literal("Controller"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 10, -1);
		int lw = Math.max(this.labelWidth(WORLD), this.labelWidth(MENUS));
		int cw = lw + GAP + Math.max(this.actionWidth(WORLD), this.actionWidth(MENUS));
		int blockW = cw * 2 + SPLIT, blockH = WORLD.length * ROW + 2 * ROW;     // + the "plug it in" line
		int top = 24, bottom = this.height - 34;                                 // under the title, above Done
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
		this.column(graphics, MENUS, cw + SPLIT, 2 * ROW, lw);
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
