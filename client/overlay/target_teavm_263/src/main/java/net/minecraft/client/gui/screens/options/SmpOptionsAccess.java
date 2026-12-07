// SMP: the screen an options sub-screen returns to (protected lastScreen). Smp overlay, not upstream.

package net.minecraft.client.gui.screens.options;

import net.minecraft.client.gui.screens.Screen;

public final class SmpOptionsAccess {
	private SmpOptionsAccess() {
	}

	public static Screen parent(final OptionsSubScreen screen) {
		return screen.lastScreen;
	}
}
