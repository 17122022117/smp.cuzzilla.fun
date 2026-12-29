// SMP: "Map, waypoints & HUD" (U, or Options › SMP Settings). Part of the smp overlay, not upstream.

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
	private int listTop, sharedTop;
	private long askedAll;
	private final java.util.List<SmpWaypoints.Wp> rows = new java.util.ArrayList<>();

	public SmpHudScreen(final Screen parent) {
		super(Component.literal("Map, waypoints & HUD"));
		this.parent = parent;
		SmpWorldMap.measure();                    // the storage readout (review CMAP-20)
	}

	@Override
	public void tick() {
		if (this.askedAll != 0 && System.currentTimeMillis() - this.askedAll >= 4000) {
			this.askedAll = 0;
			this.rebuild();                       // "Sure?" times out
		}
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
			.bounds(sx(0), y, sw(0, 100), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Pickup feed", SmpHud.pickups)), b -> { SmpHud.pickups = !SmpHud.pickups; done(); })
			.bounds(sx(105), y, sw(105, 100), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Car shake", SmpHud.carShake)), b -> { SmpHud.carShake = !SmpHud.carShake; done(); })
			.tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal("The view trembles a little when a car nears its top speed.")))
			.bounds(sx(210), y, sw(210, 100), 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Food bar extras", SmpHud.food)), b -> { SmpHud.food = !SmpHud.food; done(); })
			.bounds(sx(0), y, sw(0, 152), 20).build());
		// one switch for both directions: whoever reads along can be read, or only reads, or neither
		this.addRenderableWidget(Button.builder(Component.literal("Typing bubbles: " + new String[] {"ON", "READ", "OFF"}[SmpTyping.mode]),
				b -> { SmpTyping.setMode((SmpTyping.mode + 1) % 3); done(); })
			.tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(switch (SmpTyping.mode) {
				case 0 -> "Players within 32 blocks see your chat line above your head while you type it, and you see theirs. Commands never show.";
				case 1 -> "You see what others type. Yours stays with you until you send it.";
				default -> "No bubbles: you don't see them, and yours stays with you until you send it.";
			}))).bounds(sx(158), y, sw(158, 152), 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal(onOff("Lucky block reel", SmpReel.on)), b -> { SmpReel.on = !SmpReel.on; SmpReel.tellServer(); done(); })
			.tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(SmpReel.on
				? "Opening a lucky block rolls a strip of items past a marker. " + SmpHud.keyName(SmpReel.keySkip) + ", a tap on it or d-pad down skips it."
				: "The block just spins and opens. What's inside and the odds are the same."))).bounds(sx(0), y, sw(0, 152), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Live activity: " + new String[] {"ON", "READ", "OFF"}[SmpLive.mode]),
				b -> { SmpLive.setMode((SmpLive.mode + 1) % 3); done(); })
			.tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(switch (SmpLive.mode) {
				case 0 -> "Players nearby see the menu you have open and your hands on it. What's in it: only friends.";
				case 1 -> "You see what others are doing. Nothing of yours is shown.";
				default -> "You don't see what others are doing, and nothing of yours is shown.";
			}))).bounds(sx(158), y, sw(158, 152), 20).build());
		y += 30;
		this.listTop = y;
		// nearest first (review CMAP-20); the order is taken when the screen is built, so rows don't jump while you type
		List<SmpWaypoints.Wp> l = SmpWaypoints.byDistance(this.minecraft);
		List<SmpWaypoints.Shared> sh = SmpWaypoints.shared();
		int sharedRows = Math.min(2, sh.size());
		int per = Math.max(1, Math.min(5, (this.height - y - 110 - sharedRows * 22) / 22));   // + paging row, readout
		int pages = Math.max(1, (l.size() + per - 1) / per);
		this.page = Math.min(this.page, pages - 1);
		this.rows.clear();
		for (int i = this.page * per; i < Math.min(l.size(), this.page * per + per); i++) {
			SmpWaypoints.Wp w = l.get(i);
			this.rows.add(w);
			EditBox name = new EditBox(this.font, sx(0), y, sw(0, 96), 20, Component.literal("name"));
			name.setMaxLength(32);
			name.setValue(w.name);
			name.setResponder(v -> { w.name = v.isBlank() ? "waypoint" : v; SmpWaypoints.save(); });
			this.addRenderableWidget(name);
			// (the distance is drawn in 100..142)
			this.addRenderableWidget(Button.builder(Component.literal(w.on ? "Hide" : "Show"), b -> { w.on = !w.on; SmpWaypoints.save(); this.rebuild(); })
				.bounds(sx(144), y, sw(144, 38), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(w.range == 0 ? "any m" : "≤" + w.range), b -> { SmpWaypoints.nextRange(w); this.rebuild(); })
				.bounds(sx(184), y, sw(184, 40), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Share"), b -> { SmpWaypoints.share(w); this.onClose(); })
				.bounds(sx(226), y, sw(226, 40), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Del"), b -> { SmpWaypoints.delete(w); this.rebuild(); })
				.bounds(sx(268), y, sw(268, 42), 20).build());
			y += 22;
		}
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("‹"), b -> { this.page = (this.page + pages - 1) % pages; this.rebuild(); })
				.bounds(sx(0), y, sw(0, 22), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("›"), b -> { this.page = (this.page + 1) % pages; this.rebuild(); })
				.bounds(sx(24), y, sw(24, 22), 20).build());
		}
		// waypoints shared in chat by others: Add puts one in your list (same dimension only)
		int sy = this.height - 88 - sharedRows * 22;
		this.sharedTop = sy;
		for (int i = 0; i < sharedRows; i++) {
			SmpWaypoints.Shared w = sh.get(i);
			boolean here = this.minecraft.level != null && SmpWaypoints.dimName(this.minecraft).equals(w.dim());
			Button add = Button.builder(Component.literal(here ? "Add" : "in the " + w.dim()), b -> { SmpWaypoints.addShared(w); this.rebuild(); })
				.bounds(sx(226), sy, sw(226, 84), 20).build();
			add.active = here;
			this.addRenderableWidget(add);
			sy += 22;
		}
		this.addRenderableWidget(Button.builder(Component.literal("Forget map here"), b -> { SmpWorldMap.forget(this.minecraft, false); this.rebuild(); })
			.bounds(sx(0), this.height - 74, sw(0, 150), 20).build());
		boolean sure = System.currentTimeMillis() - this.askedAll < 4000;
		this.addRenderableWidget(Button.builder(Component.literal(sure ? "Sure? Click again" : "Forget this world's map"), b -> {
			if (System.currentTimeMillis() - this.askedAll < 4000) {
				SmpWorldMap.forget(this.minecraft, true);
				this.askedAll = 0;
			} else {
				this.askedAll = System.currentTimeMillis();
			}
			this.rebuild();
		}).bounds(sx(160), this.height - 74, sw(160, 150), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Add a waypoint here"), b -> { SmpWaypoints.addHere(null); this.rebuild(); })
			.bounds(sx(0), this.height - 50, sw(0, 150), 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Open the world map" + SmpInput.text(" (" + SmpHud.keyName(SmpHud.keyWorldMap) + ")", "", "")), b -> this.minecraft.gui.setScreen(new SmpMapScreen(this)))
			.bounds(sx(160), this.height - 50, sw(160, 150), 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - Math.min(100, rowW() / 2), this.height - 26, Math.min(200, rowW()), 20).build());
	}

	private String hints() {
		return SmpInput.text("keys: " + SmpHud.keyName(SmpHud.keyWaypoint) + " add waypoint · " + SmpHud.keyName(SmpHud.keyScreen)
			+ " this screen · " + SmpHud.keyName(SmpHud.keyMinimap) + " minimap · " + SmpHud.keyName(SmpHud.keyWorldMap)
			+ " world map · " + SmpHud.keyName(this.minecraft.options.keyZoom) + " zoom",
			"world map and new waypoints: the … button in the game", "world map and new waypoints: hold Back in the game");
	}

	private static String dist(final double d) {
		return d >= 10_000 ? Math.round(d / 1000) + " km" : Math.round(d) + " m";
	}

	private static String mb(final double bytes) {
		return bytes < 1_000_000 ? Math.round(bytes / 1000) + " KB" : SmpLookAt.one(bytes / 1_000_000) + " MB";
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
			String all = hints();                                      // cut at the dot nearest the middle
			int cut = -1;
			for (int i = all.indexOf(" · "); i >= 0; i = all.indexOf(" · ", i + 1)) {
				if (cut < 0 || Math.abs(i - all.length() / 2) < Math.abs(cut - all.length() / 2)) {
					cut = i;
				}
			}
			g.centeredText(this.font, Component.literal(cut < 0 ? all : all.substring(0, cut)), this.width / 2, 19, GREY);
			g.centeredText(this.font, Component.literal(cut < 0 ? "" : all.substring(cut + 3)), this.width / 2, 28, GREY);
		} else {
			g.centeredText(this.font, Component.literal(hints()), this.width / 2, 19, GREY);
		}
		if (SmpWaypoints.list().isEmpty()) {
			g.centeredText(this.font, Component.literal("no waypoints here yet: " + SmpInput.text(
				"press " + SmpHud.keyName(SmpHud.keyWaypoint) + " where you want one", "the … button, Waypoint here", "hold Back, Waypoint here")), this.width / 2, this.listTop + 6, GREY);
		}
		for (int i = 0; i < this.rows.size(); i++) {               // each row's distance, between the name and the buttons
			String d = dist(SmpWaypoints.distance(this.minecraft, this.rows.get(i)));
			g.text(this.font, d, sx(142) - 2 - this.font.width(d), this.listTop + i * 22 + 6, GREY);
		}
		List<SmpWaypoints.Shared> sh = SmpWaypoints.shared();
		for (int i = 0; i < Math.min(2, sh.size()); i++) {
			SmpWaypoints.Shared w = sh.get(i);
			String t = this.font.plainSubstrByWidth("shared: " + w.name() + " · " + w.x() + " " + w.y() + " " + w.z(), sw(0, 220));
			g.text(this.font, t, sx(0), this.sharedTop + i * 22 + 6, -1);
		}
		double bytes = SmpWorldMap.storedBytes();
		if (bytes >= 0) {
			g.centeredText(this.font, Component.literal("world map: " + mb(bytes) + " in this browser"), this.width / 2, this.height - 84, GREY);
		}
	}
}
