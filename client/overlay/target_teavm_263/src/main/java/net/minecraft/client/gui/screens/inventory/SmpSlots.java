// SMP: slot centres of an open container screen, for the controller cursor (smp overlay, not upstream). In this package
// because leftPos/topPos are protected.

package net.minecraft.client.gui.screens.inventory;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.inventory.Slot;

public final class SmpSlots {
	private SmpSlots() {
	}

	/** {x0, y0, x1, y1, ...} centres of the active slots in GUI pixels, or null when this isn't a container screen. */
	public static int[] centers(final Screen screen) {
		if (screen instanceof net.minecraft.client.web.smp.SmpCards cards) {
			return cards.centers();
		}
		if (screen instanceof net.minecraft.client.web.smp.SmpSchemDetail detail) {   // (a build looked at under Browse: its buttons)
			return detail.centers();
		}
		if (screen instanceof net.minecraft.client.web.smp.SmpBrowseSkins.Large skin) {
			return skin.centers();
		}
		if (!(screen instanceof AbstractContainerScreen<?> c)) {
			return null;
		}
		int n = 0;
		for (Slot s : c.menu.slots) {
			if (s.isActive()) {
				n++;
			}
		}
		int[] bar = SmpInvBar.centers(c);   // the inventory buttons (QoL batch 4): the cursor settles on them like on a slot
		int[] out = new int[n * 2 + bar.length];
		int i = 0;
		for (Slot s : c.menu.slots) {
			if (s.isActive()) {
				out[i++] = c.leftPos + s.x + 8;
				out[i++] = c.topPos + s.y + 8;
			}
		}
		System.arraycopy(bar, 0, out, i, bar.length);
		return out;
	}

	/**
	 * {x0, y0, ...} centres (GUI px) of the creative inventory's visible tabs, in vanilla's order, or null when this
	 * isn't the creative inventory. Same geometry as CreativeModeInventoryScreen.getTabX/getTabY (private there).
	 */
	public static int[] creativeTabs(final Screen screen) {
		if (screen instanceof net.minecraft.client.web.smp.SmpCards cards) {
			return cards.tabCenters();
		}
		int[] browse = net.minecraft.client.web.smp.SmpBrowseSkins.tabCenters(screen);   // (both Browse screens)
		if (browse != null) {
			return browse;
		}
		if (!(screen instanceof CreativeModeInventoryScreen c)) {
			return null;
		}
		java.util.List<net.minecraft.world.item.CreativeModeTab> tabs = new java.util.ArrayList<>();
		for (net.minecraft.world.item.CreativeModeTab t : net.minecraft.world.item.CreativeModeTabs.tabs()) {
			if (t.shouldDisplay()) {
				tabs.add(t);
			}
		}
		int[] out = new int[tabs.size() * 2];
		for (int i = 0; i < tabs.size(); i++) {
			net.minecraft.world.item.CreativeModeTab t = tabs.get(i);
			int x = 27 * t.column();
			if (t.isAlignedRight()) {
				x = c.imageWidth - 27 * (7 - t.column()) + 1;
			}
			int y = t.row() == net.minecraft.world.item.CreativeModeTab.Row.TOP ? -32 : c.imageHeight;
			out[i * 2] = c.leftPos + x + 13;
			out[i * 2 + 1] = c.topPos + y + 16;
		}
		return out;
	}

	/** The item under the mouse in an open container screen (shulker previews), or null. */
	public static net.minecraft.world.item.ItemStack hovered() {
		Screen s = net.minecraft.client.Minecraft.getInstance().gui.screen();
		if (!(s instanceof AbstractContainerScreen<?> c) || c.hoveredSlot == null || !c.hoveredSlot.hasItem()) {
			return null;
		}
		return c.hoveredSlot.getItem();
	}
}
