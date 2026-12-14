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

	/** Row width: 310 at most, the screen's width on small GUIs (phones, GUI scale 4: review CMAP-15). */
	private int rowW() {
		return Math.max(120, Math.min(310, this.width - 10));
	}

	/** x of a column that sits at {@code a} in the 310 px design, scaled to the row width. */
	private int sx(final int a) {
		return this.width / 2 - rowW() / 2 + a * rowW() / 310;
	}

	/** Width of a design-width {@code w} widget starting at {@code a}, scaled the same way. */
	private int sw(final int a, final int w) {
		return sx(a + w) - sx(a);
	}

	/** The key hints are one line on a wide screen, two on a narrow one (then the rows start lower). */
	private boolean twoLineHints() {
		return this.font.width(hints()) > this.width - 10;
	}

	@Override
	protected void init() {
		int y = twoLineHints() ? 40 : 30;
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Minimap", SmpHud.minimap)), b -> { SmpHud.minimap = !SmpHud.minimap; done(); })
			.bounds(sx(0), y, sw(0, 100), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Waypoints", SmpHud.waypoints)), b -> { SmpHud.waypoints = !SmpHud.waypoints; done(); })
			.bounds(sx(105), y, sw(105, 100), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Map size: " + SmpHud.size), b -> {
			SmpHud.size = SmpHud.size >= 128 ? 48 : SmpHud.size + 16;
			done();
		}).bounds(sx(210), y, sw(210, 100), 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Look-at panel", SmpHud.lookAt)), b -> { SmpHud.lookAt = !SmpHud.lookAt; done(); })
			.bounds(sx(0), y, sw(0, 152), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Food bar extras", SmpHud.food)), b -> { SmpHud.food = !SmpHud.food; done(); })
			.bounds(sx(158), y, sw(158, 152), 20).build());
		y += 30;
		List<SmpWaypoints.Wp> l = SmpWaypoints.list();
		int per = Math.max(1, Math.min(5, (this.height - y - 60) / 22));
		int pages = Math.max(1, (l.size() + per - 1) / per);
		this.page = Math.min(this.page, pages - 1);
		for (int i = this.page * per; i < Math.min(l.size(), this.page * per + per); i++) {
			SmpWaypoints.Wp w = l.get(i);
			EditBox name = new EditBox(this.font, sx(0), y, sw(0, 150), 20, Component.literal("name"));
			name.setMaxLength(32);
			name.setValue(w.name);
			name.setResponder(v -> { w.name = v.isBlank() ? "waypoint" : v; SmpWaypoints.save(); });
			this.addRenderableWidget(name);
			this.addRenderableWidget(Button.builder(Component.literal(w.on ? "Hide" : "Show"), b -> { w.on = !w.on; SmpWaypoints.save(); this.rebuild(); })
				.bounds(sx(154), y, sw(154, 50), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Delete"), b -> { SmpWaypoints.delete(w); this.rebuild(); })
				.bounds(sx(208), y, sw(208, 50), 20).build());
			y += 22;
		}
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("‹"), b -> { this.page = (this.page + pages - 1) % pages; this.rebuild(); })
				.bounds(sx(262), y - 22, sw(262, 22), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("›"), b -> { this.page = (this.page + 1) % pages; this.rebuild(); })
				.bounds(sx(288), y - 22, sw(288, 22), 20).build());
		}
		this.addRenderableWidget(Button.builder(Component.literal("Add a waypoint here"), b -> { SmpWaypoints.addHere(null); this.rebuild(); })
			.bounds(sx(0), this.height - 50, sw(0, 150), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Open the world map (J)"), b -> this.minecraft.gui.setScreen(new SmpMapScreen(this)))
			.bounds(sx(160), this.height - 50, sw(160, 150), 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - Math.min(100, rowW() / 2), this.height - 26, Math.min(200, rowW()), 20).build());
	}

	private String hints() {
		return "keys: " + SmpHud.keyName(SmpHud.keyWaypoint) + " add waypoint · " + SmpHud.keyName(SmpHud.keyScreen)
			+ " this screen · " + SmpHud.keyName(SmpHud.keyMinimap) + " minimap · " + SmpHud.keyName(SmpHud.keyWorldMap)
			+ " world map · " + SmpHud.keyName(this.minecraft.options.keyZoom) + " zoom";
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
		if (twoLineHints()) {
			g.centeredText(this.font, Component.literal("keys: " + SmpHud.keyName(SmpHud.keyWaypoint) + " add waypoint · "
				+ SmpHud.keyName(SmpHud.keyScreen) + " this screen"), this.width / 2, 19, GREY);
			g.centeredText(this.font, Component.literal(SmpHud.keyName(SmpHud.keyMinimap) + " minimap · " + SmpHud.keyName(SmpHud.keyWorldMap)
				+ " world map · " + SmpHud.keyName(this.minecraft.options.keyZoom) + " zoom"), this.width / 2, 28, GREY);
		} else {
			g.centeredText(this.font, Component.literal(hints()), this.width / 2, 19, GREY);
		}
		if (SmpWaypoints.list().isEmpty()) {
			g.centeredText(this.font, Component.literal("no waypoints here yet: press B where you want one"), this.width / 2, 92, GREY);
		}
	}
}
