// SMP: the schematics screen (owner 2026-12-10; the files and their 3D preview moved in from the website 2026-12-27).
// Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;

/**
 * Options › SMP Settings › Schematics…, two views. <b>Your schematics</b>, like the Skins screen: the list on the left,
 * the picked one turning in 3D on the right, add a file, place it here, save it as a file, delete it. <b>The building
 * guide</b> of the placed one: move, rotate, mirror, layers, hide, and the materials (needed, carried, missing). It opens
 * on the guide while something is placed. A building guide only (see SmpSchematics).
 */
public final class SmpSchematicScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int GREEN = -7351906;    // brand glow #8fd19e
	private static final int RED = -4173747;      // brand blood #c0504d
	private static final int ROWS = 12, TOP = 28, GAP = 8, LIST_MIN = 150, LIST_MAX = 210, VIEW_MAX = 320;
	private final Screen parent;
	private boolean guide, confirm, sharing, opened;
	private int page, rows, listX, listW, viewX, viewW, viewH;
	private String pageText = "", reveal;
	private SmpSchemView view;

	public SmpSchematicScreen(final Screen parent) {
		super(Component.literal("Schematics"));
		this.parent = parent;
		this.guide = SmpSchematics.schem != null && SmpSchematics.origin != null;
	}

	@Override
	protected void init() {
		if (!this.opened) {                                       // once per opening, not on every rebuild
			this.opened = true;
			SmpSchematics.say("", false);
			SmpSchematics.refreshList();
			this.reveal = SmpSchematics.selected != null ? SmpSchematics.selected : SmpSchematics.loadedId;
			SmpSchematics.select(this.reveal);
		}
		if (SmpSchematics.schem == null) {
			this.guide = false;
		}
		if (this.guide) {
			this.dropView();
			this.guideView();
		} else {
			this.libraryView();
		}
		this.seen = this.state();
	}

	// ------------------------------------------------------------------ your schematics
	private void libraryView() {
		List<SmpSchematics.Entry> l = SmpSchematics.list;
		SmpSchematics.Entry picked = SmpSchematics.selected == null ? null : SmpSchematics.entry(SmpSchematics.selected);
		int bottom = this.height - 68, fit = Math.max(1, Math.min(ROWS, (bottom - TOP + 2) / 22));
		this.rows = l.size() <= fit ? fit : Math.max(1, fit - 1);         // the page buttons take the last row
		int pages = Math.max(1, (l.size() + this.rows - 1) / this.rows);
		if (this.reveal != null) {
			for (int i = 0; i < l.size(); i++) {
				if (l.get(i).id().equals(this.reveal)) {
					this.page = i / this.rows;
					this.reveal = null;
					break;
				}
			}
		}
		this.page = Math.min(this.page, pages - 1);
		int total = Math.min(LIST_MAX + GAP + VIEW_MAX, this.width - 16);
		this.listW = Math.max(LIST_MIN, Math.min(LIST_MAX, total * 2 / 5));
		this.viewW = total - this.listW - GAP;
		this.viewH = Math.min(VIEW_MAX, bottom - TOP);
		this.listX = (this.width - total) / 2;
		this.viewX = this.listX + this.listW + GAP;
		int y = TOP;
		for (int i = this.page * this.rows; i < Math.min(l.size(), (this.page + 1) * this.rows); i++) {
			SmpSchematics.Entry e = l.get(i);
			boolean on = e == picked;
			String label = (on ? "> " : "") + e.name() + (e.id().equals(SmpSchematics.loadedId) && SmpSchematics.origin != null ? " · placed" : "")
				+ (e.shared() ? " · shared" : "")
				+ (on ? " <" : "");
			this.addRenderableWidget(Button.builder(Component.literal(label), b -> {
				this.confirm = this.sharing = false;
				SmpSchematics.say("", false);
				SmpSchematics.select(e.id());
				this.rebuildWidgets();
			}).bounds(this.listX, y, this.listW, 20).build());
			y += 22;
		}
		this.pageText = pages > 1 ? (this.page + 1) + " / " + pages : "";
		if (pages > 1) {
			int py = TOP + this.rows * 22;
			this.addRenderableWidget(Button.builder(Component.literal("<"), b -> this.turn(pages - 1, pages)).bounds(this.listX, py, 20, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(">"), b -> this.turn(1, pages))
				.bounds(this.listX + this.listW - 20, py, 20, 20).build());
		}
		if (this.view == null) {
			this.view = new SmpSchemView();
		}
		this.view.show(SmpSchematics.viewed);
		if (picked != null) {
			this.addRenderableWidget(this.view.widget(this.viewX, TOP, this.viewW, this.viewH));
		}
		int by = this.height - 52;
		if (this.sharing && picked != null) {
			this.addRenderableWidget(Button.builder(Component.literal("Share it"), b -> {
				this.sharing = false;
				SmpSchematics.share(picked, true);
				this.rebuildWidgets();
			}).bounds(this.width / 2 - 102, by + 24, 100, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Keep it private"), b -> {
				this.sharing = false;
				this.rebuildWidgets();
			}).bounds(this.width / 2 + 2, by + 24, 100, 20).build());
			return;
		}
		if (this.confirm && picked != null) {
			this.addRenderableWidget(Button.builder(Component.literal("Delete it"), b -> {
				this.confirm = false;
				SmpSchematics.delete(picked);
				this.rebuildWidgets();
			}).bounds(this.width / 2 - 102, by + 24, 100, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Keep it"), b -> {
				this.confirm = false;
				this.rebuildWidgets();
			}).bounds(this.width / 2 + 2, by + 24, 100, 20).build());
			return;
		}
		boolean busy = SmpSchematics.busy();
		this.button("Browse...", 0, 0, true, b -> this.minecraft.gui.setScreen(new SmpBrowseSchem(this)));
		this.button("Add file...", 1, 0, !busy, b -> SmpSchematics.addFile());
		this.button("Place here", 2, 0, SmpSchematics.viewed != null && this.minecraft.level != null, b -> {
			SmpSchematics.placeSelected();
			this.guide = true;
			this.rebuildWidgets();
		});
		boolean shared = picked != null && picked.shared();
		this.button(shared ? "Stop sharing" : "Share...", 3, 0, picked != null && !busy, b -> {
			if (shared) {
				SmpSchematics.share(picked, false);
			} else if (!picked.own()) {
				SmpSchematics.say("Only who added it can share it: this one is by " + (picked.by().isEmpty() ? "somebody else" : picked.by()) + ".", true);
			} else {
				SmpSchematics.say("", false);
				this.sharing = true;
			}
			this.rebuildWidgets();
		});
		this.button("Save as file", 0, 1, picked != null && !busy, b -> {
			SmpSchematics.save(picked);
			this.rebuildWidgets();
		});
		this.button("Delete...", 1, 1, picked != null && !busy, b -> {
			this.confirm = true;
			this.rebuildWidgets();
		});
		this.button(this.buttonW() < 96 ? "Guide..." : "Building guide...", 2, 1, SmpSchematics.schem != null, b -> {
			this.guide = true;
			this.rebuildWidgets();
		});
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.buttonX(3), by + 24, this.buttonW(), 20).build());
	}

	/** Four beside each other, narrower where the screen is (a phone held upright). */
	private int buttonW() { return Math.min(100, (this.width - 12 - 3 * 4) / 4); }

	private int buttonX(final int col) { return this.width / 2 - 2 * this.buttonW() - 6 + col * (this.buttonW() + 4); }

	private void button(final String text, final int col, final int row, final boolean active, final Button.OnPress press) {
		Button b = Button.builder(Component.literal(text), press).bounds(this.buttonX(col), this.height - 52 + 24 * row, this.buttonW(), 20).build();
		b.active = active;
		this.addRenderableWidget(b);
	}

	private void turn(final int by, final int pages) {
		this.page = (this.page + by) % pages;
		this.rebuildWidgets();
	}

	private void dropView() {
		if (this.view != null) {                      // its buffers go with the screen (or the other view)
			this.view.free();
			this.view = null;
		}
	}

	// ------------------------------------------------------------------ the building guide
	private void guideView() {
		int left = this.width / 2 - 155, y = this.guideTop();
		this.addRenderableWidget(Button.builder(Component.literal("Place here"), b -> run("place-look")).bounds(left, y, 66, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(SmpSchematics.hidden ? "Show" : "Hide"),
			b -> run(SmpSchematics.hidden ? "show" : "hide")).bounds(left + 68, y, 36, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Remove"), b -> run("remove")).bounds(left + 106, y, 44, 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal("Rotate"), b -> run("rotate")).bounds(left, y, 74, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Mirror"), b -> run("mirror")).bounds(left + 76, y, 74, 20).build());
		y += 22;
		String[][] nudges = {{"x−", "-1 0 0"}, {"x+", "1 0 0"}, {"y−", "0 -1 0"}, {"y+", "0 1 0"}, {"z−", "0 0 -1"}, {"z+", "0 0 1"}};
		for (int i = 0; i < nudges.length; i++) {
			String[] n = nudges[i];
			this.addRenderableWidget(Button.builder(Component.literal(n[0]), b -> run("nudge " + n[1])).bounds(left + i * 25, y, 24, 20).build());
		}
		y += 22;
		String lay = SmpSchematics.layer < 0 ? "All layers" : "Layer " + (SmpSchematics.layer + 1) + "/" + SmpSchematics.schem.sy;
		this.addRenderableWidget(Button.builder(Component.literal("−"), b -> run("layer " + (SmpSchematics.layer < 0 ? 0 : SmpSchematics.layer - 1)))
			.bounds(left, y, 20, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal(lay), b -> run(SmpSchematics.layer < 0 ? "layer 0" : "layer all"))
			.bounds(left + 22, y, 106, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("+"), b -> run("layer " + (SmpSchematics.layer < 0 ? 0 : SmpSchematics.layer + 1)))
			.bounds(left + 130, y, 20, 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal(SmpSchematics.layerMaterials ? "Materials: this layer" : "Materials: whole build"),
			b -> run("layer-materials")).bounds(left, y, 150, 20).build());
		y += 22;
		this.addRenderableWidget(Button.builder(Component.literal(SmpSchematics.missingOnly ? "List: still to place" : "List: everything"),
			b -> run("materials-missing")).bounds(left, y, 150, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Your schematics..."), b -> {
			this.guide = false;
			SmpSchematics.say("", false);
			this.reveal = SmpSchematics.selected;
			this.rebuildWidgets();
		}).bounds(left, this.height - 26, 150, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(left + 160, this.height - 26, 150, 20).build());
	}

	/** Six rows of controls, the status line and the last row always fit, down to 187 high (small phones). */
	private int guideTop() { return Math.max(22, Math.min(34, this.height - 40 - 6 * 22)); }

	private void run(final String cmd) {
		SmpSchematics.command(cmd);
		this.rebuildWidgets();
	}

	@Override
	protected void rebuildWidgets() {          // the clicked (now removed) button must not keep focus: Enter would press it (COVL-9)
		super.rebuildWidgets();
		SmpHud.unfocusLater(this);
	}

	// ------------------------------------------------------------------ both
	/** What the widgets were made from: a list, a file, an upload's answer arriving makes them again. */
	private String state() {
		return SmpSchematics.listGen + "," + SmpSchematics.selected + "," + SmpSchematics.busy() + "," + System.identityHashCode(SmpSchematics.viewed)
			+ "," + System.identityHashCode(SmpSchematics.schem);
	}

	private String seen = "";

	@Override
	public void tick() {
		String now = this.state();
		if (!now.equals(this.seen)) {
			if (SmpSchematics.selected != null && !this.seen.contains("," + SmpSchematics.selected + ",")) {
				this.reveal = SmpSchematics.selected;     // a new upload: turn to its page
			}
			this.rebuildWidgets();
		}
	}

	@Override
	public void removed() {
		super.removed();
		this.dropView();
		SmpSchematics.unview();
		this.opened = false;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		g.fill(0, 0, this.width, this.height, 0xB0050607);           // brand ink, so the world and the HUD stay behind
		super.extractRenderState(g, mouseX, mouseY, a);
		g.centeredText(this.font, this.title, this.width / 2, 10, -1);
		if (this.guide) {
			this.drawGuide(g);
		} else {
			this.drawLibrary(g);
		}
	}

	private void drawLibrary(final GuiGraphicsExtractor g) {
		int cx = this.width / 2;
		if (!this.pageText.isEmpty()) {
			g.centeredText(this.font, Component.literal(this.pageText), this.listX + this.listW / 2, TOP + this.rows * 22 + 6, GREY);
		}
		if (SmpSchematics.list.isEmpty()) {
			g.centeredText(this.font, Component.literal(SmpSchematics.listing() ? "loading your schematics…" : "No schematics yet."), cx, 56, GREY);
			if (!SmpSchematics.listing()) {
				g.centeredText(this.font, Component.literal("Press Browse to find farms, machines and your friends' builds."), cx, 68, GREY);
				g.centeredText(this.font, Component.literal("Have a .litematic already? Press Add file."), cx, 80, GREY);
			}
		}
		SmpSchematics.Entry e = SmpSchematics.selected == null ? null : SmpSchematics.entry(SmpSchematics.selected);
		int mid = this.viewX + this.viewW / 2;
		if (e == null) {
			if (!SmpSchematics.list.isEmpty()) {
				g.centeredText(this.font, Component.literal("pick a schematic"), mid, TOP + this.viewH / 2 - 4, GREY);
			}
		} else {
			g.centeredText(this.font, this.fit(e.sx() + "×" + e.sy() + "×" + e.sz() + " · " + thousands(e.blocks()) + " blocks", this.viewW - 8),
				mid, TOP + 5, GREY);
			String line = "";
			if (!SmpSchematics.viewError.isEmpty()) {
				line = SmpSchematics.viewError;
			} else if (SmpSchematics.viewed == null || this.view.part() < 1) {
				float part = SmpSchematics.viewed == null ? 0.3F * SmpSchematics.viewPart() : 0.3F + 0.7F * this.view.part();
				line = "getting the preview ready… " + (int) (part * 100) + "%";
			} else {
				line = this.view.note();
			}
			if (!line.isEmpty()) {
				g.centeredText(this.font, this.fit(line, this.viewW - 8), mid, TOP + this.viewH - 13, SmpSchematics.viewError.isEmpty() ? GREY : RED);
			}
		}
		if (this.confirm && e != null) {
			g.centeredText(this.font, this.fit("Delete " + e.name() + "? This can't be undone.", this.width - 16), cx, this.height - 46, -1);
			return;
		}
		if (this.sharing && e != null) {
			String before = "Friends can find ", after = " under Browse and copy it.";
			int room = this.width - 16 - this.font.width(before + after);   // (a long name is cut, never the words after it)
			g.fill(0, this.height - 59, this.width, this.height - 31, 0xC0050607);   // over the hearts
			g.centeredText(this.font, Component.literal(before + this.fit(e.name(), room).getString() + after), cx, this.height - 54, -1);
			g.centeredText(this.font, this.fit("Stop any time. Copies they took by then stay theirs.", this.width - 16), cx, this.height - 42, GREY);
			return;
		}
		this.status(g, this.height - 64);
	}

	private void status(final GuiGraphicsExtractor g, final int y) {
		if (!SmpSchematics.status.isEmpty()) {
			g.centeredText(this.font, this.fit(SmpSchematics.status, this.width - 8), this.width / 2, y, SmpSchematics.statusBad ? RED : GREEN);
		}
	}

	private Component fit(final String s, final int w) {
		return Component.literal(this.font.width(s) <= w ? s : this.font.plainSubstrByWidth(s, w - 6) + "…");
	}

	private static String thousands(final int n) {
		StringBuilder b = new StringBuilder().append(n);
		for (int i = b.length() - 3; i > 0; i -= 3) {
			b.insert(i, ',');
		}
		return b.toString();
	}

	private void drawGuide(final GuiGraphicsExtractor g) {
		int cx = this.width / 2, right = cx + 5, y = this.guideTop() + 2;
		this.status(g, this.height - 37);
		if (SmpSchematics.schem == null) {
			return;
		}
		g.text(this.font, this.fit(SmpSchematics.schem.name, 150), right, y, -1);
		y += 11;
		if (SmpSchematics.origin == null) {
			g.text(this.font, "look at its corner spot,", right, y, GREY);
			g.text(this.font, "then press Place here", right, y + 10, GREY);
			return;
		}
		g.text(this.font, "to build " + SmpSchematics.missing() + " · wrong " + SmpSchematics.wrong(), right, y, GREEN);
		y += 11;
		if (SmpSchematics.cutOff()) {
			g.text(this.font, this.fit(SmpSchematics.reach(), 150), right, y, GREY);
			y += 11;
		}
		boolean left = SmpSchematics.missingOnly;
		g.text(this.font, (left ? "still to place, " : "materials, ") + (SmpSchematics.layerMaterials ? "this layer:" : "whole build:"), right, y, GREY);
		y += 12;
		List<Map.Entry<Item, int[]>> rows = new ArrayList<>();
		for (Map.Entry<Item, int[]> e : SmpSchematics.materials.entrySet()) {
			if (!left || e.getValue()[2] > 0) {       // "still to place": only what isn't built yet (review COVL-15)
				rows.add(e);
			}
		}
		int at = left ? 2 : 0;
		rows.sort((p, q) -> Integer.compare(q.getValue()[at] - q.getValue()[1], p.getValue()[at] - p.getValue()[1]));
		int shown = 0;
		for (Map.Entry<Item, int[]> e : rows) {
			if (y > this.height - 57) {
				break;
			}
			int need = e.getValue()[at], have = e.getValue()[1];
			// counts in stacks past one ("3 st + 12"); the name gives way to the numbers
			String n = SmpSchematics.stacks(e.getKey(), Math.min(have, need)) + "/" + SmpSchematics.stacks(e.getKey(), need);
			int room = 146 - this.font.width(n);
			String name = e.getKey().getName(e.getKey().getDefaultInstance()).getString();
			if (this.font.width(name) > room) {
				name = this.font.plainSubstrByWidth(name, Math.max(10, room - 6)) + "…";
			}
			g.text(this.font, name, right, y, -1);
			g.text(this.font, n, right + 150 - this.font.width(n), y, have >= need ? GREEN : RED);
			y += 10;
			shown++;
		}
		if (shown < rows.size()) {
			g.text(this.font, "+ " + (rows.size() - shown) + " more", right, y, GREY);
		}
	}
}
