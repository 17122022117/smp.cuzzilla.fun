// SMP: the controller's quick menu (hold Back), for what has no button of its own: the controller's "…" (the touch
// layer has the same list). Part of the smp overlay, not upstream. Navigated like any screen: d-pad + A, or the cursor.

package net.minecraft.client.web.smp;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.SmpKeys;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

public final class SmpPadMenu extends Screen {
	public SmpPadMenu() {
		super(Component.literal("Quick menu"));
	}

	@Override
	protected void init() {
		int w = 150, gap = 4, x0 = this.width / 2 - w - gap / 2, x1 = this.width / 2 + gap / 2;
		int y = Math.max(32, this.height / 2 - 60);
		// a key binding is pressed back in the world: the menu closes first, the game handles the press on its tick
		this.addRenderableWidget(Button.builder(Component.literal("Hide HUD"), b -> this.thenPress(this.minecraft.options.keyToggleGui))
			.bounds(x0, y, w, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Coordinates (F3)"), b -> { this.onClose(); this.minecraft.debugEntries.toggleDebugOverlay(); })
			.bounds(x1, y, w, 20).build());
		y += 24;
		this.addRenderableWidget(Button.builder(Component.literal("Advancements"), b -> this.thenPress(this.minecraft.options.keyAdvancements))
			.bounds(x0, y, w, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("People nearby"),
			b -> this.minecraft.gui.setScreen(new SmpVoiceScreen.People(null))).bounds(x1, y, w, 20).build());
		y += 24;
		// no J / B keys on a controller (review DOC-19): the world map and a waypoint from here
		this.addRenderableWidget(Button.builder(Component.literal("World map"),
			b -> this.minecraft.gui.setScreen(new SmpMapScreen(null))).bounds(x0, y, w, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Waypoint here"), b -> { this.onClose(); SmpWaypoints.addHere(null); })
			.bounds(x1, y, w, 20).build());
		y += 24;
		this.addRenderableWidget(Button.builder(muteLabel(), b -> { toggleMute(); b.setMessage(muteLabel()); })
			.bounds(x0, y, w, 20).build());
		this.addRenderableWidget(Button.builder(deafenLabel(), b -> { toggleDeafen(); b.setMessage(deafenLabel()); })
			.bounds(x1, y, w, 20).build());
		y += 24;
		Button friends = this.addRenderableWidget(Button.builder(Component.literal("Friends"),
			b -> this.minecraft.gui.setScreen(new SmpFriendsScreen(null))).bounds(x0, y, w, 20).build());
		friends.active = SmpFriends.on();
		y += 32;
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - 100, y, 200, 20).build());
	}

	private void thenPress(final KeyMapping key) {
		this.onClose();
		SmpKeys.click(key);
	}

	private static Component muteLabel() {
		return Component.literal("Mute my mic: " + (muted() ? "ON" : "OFF"));
	}

	private static Component deafenLabel() {
		return Component.literal("Deafen: " + (deafened() ? "ON" : "OFF"));
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float partial) {
		super.extractRenderState(g, mouseX, mouseY, partial);
		g.centeredText(this.font, this.title, this.width / 2, Math.max(12, this.height / 2 - 80), -1);
	}

	@JSBody(script = "return !!(window.__smpVoice && window.__smpVoice.muted && window.__smpVoice.muted());")
	private static native boolean muted();

	@JSBody(script = "return !!(window.__smpVoice && window.__smpVoice.deafened && window.__smpVoice.deafened());")
	private static native boolean deafened();

	@JSBody(script = "if (window.__smpVoice && window.__smpVoice.toggleMute) { window.__smpVoice.toggleMute(); }")
	private static native void toggleMute();

	@JSBody(script = "if (window.__smpVoice && window.__smpVoice.toggleDeafen) { window.__smpVoice.toggleDeafen(); }")
	private static native void toggleDeafen();
}
