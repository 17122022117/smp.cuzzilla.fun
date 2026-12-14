// SMP: shulker box previews (owner 2026-12-10, mod-style pack). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import org.teavm.jso.JSBody;

/**
 * Hovering a shulker box (or any item carrying container contents, like a chest picked with its contents) shows what's
 * inside as a slot grid in the tooltip, instead of vanilla's "Diamond x3 / and 5 more..." lines. Hooked through
 * GuiGraphicsExtractor.webItemTooltipImage (client/apply_smp.py): our component goes where an item's tooltip image
 * goes, the matching vanilla text lines are taken out.
 */
public final class SmpTooltips {
	private static final int SLOT = 18;

	private SmpTooltips() {
	}

	public static void install() {
		GuiGraphicsExtractor.webItemTooltipImage = SmpTooltips::image;
		GuiGraphicsExtractor.webHoveredStack = net.minecraft.client.gui.screens.inventory.SmpSlots::hovered;
	}

	static ClientTooltipComponent image(final ItemStack stack, final List<Component> lines) {
		ItemContainerContents c = stack.get(DataComponents.CONTAINER);
		if (c == null || c == ItemContainerContents.EMPTY || c.nonEmptyItemCopyStream().findAny().isEmpty()) {
			return null;
		}
		boolean shulker = stack.getItem() instanceof BlockItem b && b.getBlock() instanceof ShulkerBoxBlock;
		int slots = shulker ? 27 : Math.min(54, Math.max(9, (c.size() + 8) / 9 * 9));
		NonNullList<ItemStack> items = NonNullList.withSize(slots, ItemStack.EMPTY);
		c.copyInto(items);
		try {                                                       // vanilla's text listing of the same contents goes
			List<Component> listed = new ArrayList<>();
			Minecraft mc = Minecraft.getInstance();
			c.addToTooltip(Item.TooltipContext.of(mc.level), listed::add, TooltipFlag.NORMAL, stack);
			lines.removeAll(listed);
		} catch (RuntimeException ignored) {
		}
		int n = 0;
		for (ItemStack s : items) {
			if (!s.isEmpty()) {
				n++;
			}
		}
		long more = c.nonEmptyItemCopyStream().count() - n;      // server-made containers past 54 slots (review COVL-14)
		if (more > 0) {
			lines.add(Component.literal("+" + more + " more").withStyle(net.minecraft.ChatFormatting.GRAY));
		}
		String d = slots + ":" + n;
		long now = System.currentTimeMillis();
		if (!d.equals(lastDebug) || now - lastDebugAt > 1000) {     // test probe: on a change (or once a second), not per frame
			lastDebug = d;
			lastDebugAt = now;
			debug(d);
		}
		return new Grid(items);
	}

	private static String lastDebug;
	private static long lastDebugAt;

	@JSBody(params = {"s"}, script = "window.__smpTooltip = s;")
	private static native void debug(String s);

	/** 9 columns of slots, items with their counts. */
	static final class Grid implements ClientTooltipComponent {
		private final List<ItemStack> items;

		Grid(final List<ItemStack> items) {
			this.items = items;
		}

		private int rows() {
			return (this.items.size() + 8) / 9;
		}

		@Override
		public int getHeight(final Font font) {
			return this.rows() * SLOT + 4;
		}

		@Override
		public int getWidth(final Font font) {
			return 9 * SLOT;
		}

		@Override
		public void extractImage(final Font font, final int x, final int y, final int w, final int h, final GuiGraphicsExtractor g) {
			for (int i = 0; i < this.items.size(); i++) {
				int sx = x + i % 9 * SLOT, sy = y + i / 9 * SLOT;
				g.fill(sx, sy, sx + SLOT - 1, sy + SLOT - 1, 0x40000000);
				g.fill(sx, sy, sx + SLOT - 1, sy + 1, 0x30FFFFFF);
				ItemStack s = this.items.get(i);
				if (!s.isEmpty()) {
					g.item(s, sx + 1, sy + 1);
					g.itemDecorations(font, s, sx + 1, sy + 1);
				}
			}
		}
	}
}
