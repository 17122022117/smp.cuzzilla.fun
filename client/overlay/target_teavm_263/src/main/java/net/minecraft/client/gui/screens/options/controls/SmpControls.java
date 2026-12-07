// SMP: vanilla Options → Controls with one more entry, "Controller..." (the controller page, owner: it belongs with
// the controls). Swapped in for ControlsScreen by SmpLock.filter. Smp overlay, not upstream.

package net.minecraft.client.gui.screens.options.controls;

import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class SmpControls extends ControlsScreen {
	public SmpControls(final Screen parent, final Options options) {
		super(parent, options);
	}

	@Override
	protected void addOptions() {
		super.addOptions();
		this.list.addSmall(java.util.List.of(Button.builder(Component.literal("Controller..."),
			b -> this.minecraft.gui.setScreen(new net.minecraft.client.web.smp.SmpControlsScreen(this))).build()));
	}
}
