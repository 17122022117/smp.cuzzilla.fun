// SMP: "Map, waypoints & HUD" (U, or Options › Skins & Voice). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The client mods' switches (U) (minimap, waypoints, look-at panel, food bar, minimap size) and your waypoints here: rename,
 * hide/show, delete, add one where you stand. Keys: Options › Controls (smp.cuzzilla.fun); zoom is vanilla's key (C).
 */
public final class SmpHudScreen extends Screen {
	private static final int GREY = -6250336;
	private final Screen parent;
	private int page;

	public SmpHudScreen(final Screen parent) {
		super(Component.literal("Map, waypoints & HUD"));
		this.parent = parent;
	}

	private static String onOff(final String what, final boolean on) {
		return what + ": " + (on ? "ON" : "OFF");
	}

	@Override
	protected void init() {
		int left = this.width / 2 - 155, y = 30;
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Minimap", SmpHud.minimap)), b -> { SmpHud.minimap = !SmpHud.minimap; done(); })
			.bounds(left, y, 100, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Waypoints", SmpHud.waypoints)), b -> { SmpHud.waypoints = !SmpHud.waypoints; done(); })
			.bounds(left + 105, y, 100, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Map size: " + SmpHud.size), b -> {
			SmpHud.size = SmpHud.size >= 128 ? 48 : SmpHud.size + 16;
			done();
		}).bounds(left + 210, y, 100, 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Look-at panel", SmpHud.lookAt)), b -> { SmpHud.lookAt = !SmpHud.lookAt; done(); })
			.bounds(left, y, 152, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Food bar extras", SmpHud.food)), b -> { SmpHud.food = !SmpHud.food; done(); })
			.bounds(left + 158, y, 152, 20).build());
		y += 30;
		List<SmpWaypoints.Wp> l = SmpWaypoints.list();
		int per = Math.max(1, Math.min(5, (this.height - y - 60) / 22));
		int pages = Math.max(1, (l.size() + per - 1) / per);
		this.page = Math.min(this.page, pages - 1);
		for (int i = this.page * per; i < Math.min(l.size(), this.page * per + per); i++) {
			SmpWaypoints.Wp w = l.get(i);
			EditBox name = new EditBox(this.font, left, y, 150, 20, Component.literal("name"));
			name.setMaxLength(32);
			name.setValue(w.name);
			name.setResponder(v -> { w.name = v.isBlank() ? "waypoint" : v; SmpWaypoints.save(); });
			this.addRenderableWidget(name);
			this.addRenderableWidget(Button.builder(Component.literal(w.on ? "Hide" : "Show"), b -> { w.on = !w.on; SmpWaypoints.save(); this.rebuild(); })
				.bounds(left + 154, y, 50, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Delete"), b -> { SmpWaypoints.delete(w); this.rebuild(); })
				.bounds(left + 208, y, 50, 20).build());
			y += 22;
		}
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("‹"), b -> { this.page = (this.page + pages - 1) % pages; this.rebuild(); })
				.bounds(left + 262, y - 22, 22, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("›"), b -> { this.page = (this.page + 1) % pages; this.rebuild(); })
				.bounds(left + 288, y - 22, 22, 20).build());
		}
		this.addRenderableWidget(Button.builder(Component.literal("Add a waypoint here"), b -> { SmpWaypoints.addHere(null); this.rebuild(); })
			.bounds(left, this.height - 50, 150, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Open the world map (J)"), b -> this.minecraft.gui.setScreen(new SmpMapScreen(this)))
			.bounds(left + 160, this.height - 50, 150, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - 100, this.height - 26, 200, 20).build());
	}

	private void done() {
		SmpHud.save();
		this.rebuild();
	}

	private void rebuild() {
		this.rebuildWidgets();
	}

	@Override
	protected void rebuildWidgets() {
		super.rebuildWidgets();
		SmpHud.unfocusLater(this);
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		g.fill(0, 0, this.width, this.height, 0xB0050607);
		super.extractRenderState(g, mouseX, mouseY, a);
		g.centeredText(this.font, this.title, this.width / 2, 10, -1);
		g.centeredText(this.font, Component.literal("keys: " + SmpHud.keyName(SmpHud.keyWaypoint) + " add waypoint · " + SmpHud.keyName(SmpHud.keyScreen)
			+ " this screen · " + SmpHud.keyName(SmpHud.keyMinimap) + " minimap · " + SmpHud.keyName(SmpHud.keyWorldMap)
			+ " world map · " + SmpHud.keyName(this.minecraft.options.keyZoom) + " zoom"),
			this.width / 2, 19, GREY);
		if (SmpWaypoints.list().isEmpty()) {
			g.centeredText(this.font, Component.literal("no waypoints here yet: press B where you want one"), this.width / 2, 92, GREY);
		}
	}
}
