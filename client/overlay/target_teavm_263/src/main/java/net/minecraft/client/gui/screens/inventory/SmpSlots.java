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
		if (!(screen instanceof AbstractContainerScreen<?> c)) {
			return null;
		}
		int n = 0;
		for (Slot s : c.menu.slots) {
			if (s.isActive()) {
				n++;
			}
		}
		int[] out = new int[n * 2];
		int i = 0;
		for (Slot s : c.menu.slots) {
			if (s.isActive()) {
				out[i++] = c.leftPos + s.x + 8;
				out[i++] = c.topPos + s.y + 8;
			}
		}
		return out;
	}
}
