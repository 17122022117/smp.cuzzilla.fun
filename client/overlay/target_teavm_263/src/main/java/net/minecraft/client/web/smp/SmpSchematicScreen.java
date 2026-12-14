// SMP: the schematics screen (owner 2026-12-10, mod-style pack). Part of the smp overlay, not upstream.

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
 * Options › Skins & Voice › Schematics…: your uploads (from the site, /schematics), load one, "Place here" (its corner at
 * the block you stand in), nudge / rotate / mirror, all layers or one at a time, hide; the materials: needed, carried,
 * missing. A building guide only (see SmpSchematics).
 */
public final class SmpSchematicScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int GREEN = -7351906;    // brand glow #8fd19e
	private static final int RED = -4173747;      // brand blood #c0504d
	private final Screen parent;
	private int page;
	private boolean asked;

	public SmpSchematicScreen(final Screen parent) {
		super(Component.literal("Schematics"));
		this.parent = parent;
	}

	// Two columns: your schematics + the controls on the left, the material list on the right.
	@Override
	protected void init() {
		if (!this.asked && SmpSchematics.list.isEmpty()) {     // once per open, not on every rebuild
			this.asked = true;
			SmpSchematics.refreshList();
		}
		int left = this.width / 2 - 155;
		int y = 34;
		List<SmpSchematics.Entry> l = SmpSchematics.list;
		int controls = SmpSchematics.schem != null ? 6 * 22 : 0;              // rows per page: whatever fits (small windows: 1)
		int per = Math.max(1, Math.min(4, (this.height - 34 - 26 - controls - 32) / 22));
		int pages = Math.max(1, (l.size() + per - 1) / per);
		this.page = Math.min(this.page, pages - 1);
		for (int i = this.page * per; i < Math.min(l.size(), this.page * per + per); i++) {
			SmpSchematics.Entry e = l.get(i);
			String label = e.name() + "  " + e.sx() + "×" + e.sy() + "×" + e.sz();
			this.addRenderableWidget(Button.builder(Component.literal(label), b -> { SmpSchematics.load(e); this.rebuild(); })
				.bounds(left, y, 150, 20).build());
			y += 22;
		}
		y = 34 + per * 22;
		this.addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> { SmpSchematics.refreshList(); this.rebuild(); })
			.bounds(left, y, pages > 1 ? 104 : 150, 20).build());
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("‹"), b -> { this.page = (this.page + pages - 1) % pages; this.rebuild(); })
				.bounds(left + 106, y, 21, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("›"), b -> { this.page = (this.page + 1) % pages; this.rebuild(); })
				.bounds(left + 129, y, 21, 20).build());
		}
		y += 26;
		if (SmpSchematics.schem != null) {
			this.addRenderableWidget(Button.builder(Component.literal("Place here"), b -> run("place-look")).bounds(left, y, 74, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(SmpSchematics.hidden ? "Show" : "Hide"),
				b -> run(SmpSchematics.hidden ? "show" : "hide")).bounds(left + 76, y, 36, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Remove"), b -> run("remove")).bounds(left + 114, y, 36, 20).build());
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
		}
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - 100, this.height - 26, 200, 20).build());
	}

	private void run(final String cmd) {
		SmpSchematics.command(cmd);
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

	private String shownStatus = "";
	private int shownList = -1;
	private boolean shownLoaded;

	@Override
	public void tick() {
		boolean loaded = SmpSchematics.schem != null;
		if (SmpSchematics.listGen != this.shownList || loaded != this.shownLoaded) {    // the list or a load arrived
			this.shownList = SmpSchematics.listGen;
			this.shownLoaded = loaded;
			this.rebuild();
		}
		this.shownStatus = SmpSchematics.status;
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
		int cx = this.width / 2, right = cx + 5;
		g.centeredText(this.font, this.title, cx, 10, -1);
		g.centeredText(this.font, Component.literal("upload .litematic files on the site: /schematics"), cx, 21, GREY);
		if (!this.shownStatus.isEmpty()) {
			g.centeredText(this.font, Component.literal(this.shownStatus), cx, this.height - 40, GREY);
		}
		int y = 36;
		if (SmpSchematics.schem == null || SmpSchematics.origin == null) {
			g.text(this.font, SmpSchematics.schem == null ? "pick a schematic" : "look at its corner spot, then Place here", right, y, GREY);
			return;
		}
		g.text(this.font, "to build " + SmpSchematics.missing() + " · wrong " + SmpSchematics.wrong(), right, y, GREEN);
		y += 11;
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
			if (y > this.height - 56) {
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
