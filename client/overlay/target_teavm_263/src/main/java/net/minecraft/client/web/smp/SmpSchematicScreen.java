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

	public SmpSchematicScreen(final Screen parent) {
		super(Component.literal("Schematics"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		if (SmpSchematics.list.isEmpty()) {
			SmpSchematics.refreshList();
		}
		int cx = this.width / 2;
		int y = 34;
		List<SmpSchematics.Entry> l = SmpSchematics.list;
		int per = 4, pages = Math.max(1, (l.size() + per - 1) / per);
		this.page = Math.min(this.page, pages - 1);
		for (int i = this.page * per; i < Math.min(l.size(), this.page * per + per); i++) {
			SmpSchematics.Entry e = l.get(i);
			String label = e.name() + "  " + e.sx() + "×" + e.sy() + "×" + e.sz();
			this.addRenderableWidget(Button.builder(Component.literal(label), b -> { SmpSchematics.load(e); this.rebuild(); })
				.bounds(cx - 155, y, 200, 20).build());
			y += 22;
		}
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("‹"), b -> { this.page = (this.page + pages - 1) % pages; this.rebuild(); })
				.bounds(cx + 50, 34, 20, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("›"), b -> { this.page = (this.page + 1) % pages; this.rebuild(); })
				.bounds(cx + 72, 34, 20, 20).build());
		}
		this.addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> { SmpSchematics.refreshList(); this.rebuild(); })
			.bounds(cx + 95, 34, 60, 20).build());
		int cy = 34 + 4 * 22 + 6;
		if (SmpSchematics.schem != null) {
			this.addRenderableWidget(Button.builder(Component.literal("Place here"), b -> run("place"))
				.bounds(cx - 155, cy, 100, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(SmpSchematics.hidden ? "Show" : "Hide"),
				b -> run(SmpSchematics.hidden ? "show" : "hide")).bounds(cx - 52, cy, 50, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Remove"), b -> run("remove"))
				.bounds(cx + 1, cy, 60, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Rotate"), b -> run("rotate"))
				.bounds(cx + 64, cy, 45, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Mirror"), b -> run("mirror"))
				.bounds(cx + 111, cy, 44, 20).build());
			cy += 22;
			String[][] nudges = {{"x−", "-1 0 0"}, {"x+", "1 0 0"}, {"y−", "0 -1 0"}, {"y+", "0 1 0"}, {"z−", "0 0 -1"}, {"z+", "0 0 1"}};
			for (int i = 0; i < nudges.length; i++) {
				String[] n = nudges[i];
				this.addRenderableWidget(Button.builder(Component.literal(n[0]), b -> run("nudge " + n[1]))
					.bounds(cx - 155 + i * 26, cy, 24, 20).build());
			}
			String lay = SmpSchematics.layer < 0 ? "All layers" : "Layer " + (SmpSchematics.layer + 1) + "/" + SmpSchematics.schem.sy;
			this.addRenderableWidget(Button.builder(Component.literal("−"), b -> run("layer " + (SmpSchematics.layer < 0 ? 0 : SmpSchematics.layer - 1)))
				.bounds(cx + 4, cy, 20, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(lay), b -> run(SmpSchematics.layer < 0 ? "layer 0" : "layer all"))
				.bounds(cx + 26, cy, 85, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("+"), b -> run("layer " + (SmpSchematics.layer < 0 ? 0 : SmpSchematics.layer + 1)))
				.bounds(cx + 113, cy, 20, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(SmpSchematics.layerMaterials ? "L" : "A"), b -> run("layer-materials"))
				.bounds(cx + 135, cy, 20, 20).build());
		}
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(cx - 100, this.height - 26, 200, 20).build());
	}

	private void run(final String cmd) {
		SmpSchematics.command(cmd);
		this.rebuild();
	}

	private void rebuild() {
		this.clearWidgets();
		this.init();
	}

	private String shownStatus = "";
	private int shownList = -1;
	private boolean shownLoaded;

	@Override
	public void tick() {
		boolean loaded = SmpSchematics.schem != null;
		if (SmpSchematics.list.size() != this.shownList || loaded != this.shownLoaded) {    // the list or a load arrived
			this.shownList = SmpSchematics.list.size();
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
		super.extractRenderState(g, mouseX, mouseY, a);
		int cx = this.width / 2;
		g.centeredText(this.font, this.title, cx, 12, -1);
		g.centeredText(this.font, Component.literal("upload .litematic files on the site: /schematics"), cx, 22, GREY);
		int y = 34 + 4 * 22 + 6 + 48;
		if (!this.shownStatus.isEmpty()) {
			g.centeredText(this.font, Component.literal(this.shownStatus), cx, y, GREY);
			y += 12;
		}
		if (SmpSchematics.schem != null && SmpSchematics.origin != null) {
			g.text(this.font, "to build: " + SmpSchematics.missing() + " · wrong: " + SmpSchematics.wrong()
				+ " · " + (SmpSchematics.layerMaterials ? "this layer" : "whole build"), cx - 155, y, GREEN);
			y += 12;
			List<Map.Entry<Item, int[]>> rows = new ArrayList<>(SmpSchematics.materials.entrySet());
			rows.sort((p, q) -> Integer.compare(q.getValue()[0] - q.getValue()[1], p.getValue()[0] - p.getValue()[1]));
			int shown = 0;
			for (Map.Entry<Item, int[]> e : rows) {
				if (y > this.height - 40) {
					break;
				}
				int need = e.getValue()[0], have = e.getValue()[1];
				String name = e.getKey().getName(e.getKey().getDefaultInstance()).getString();
				g.text(this.font, name, cx - 155, y, -1);
				g.text(this.font, need + " needed · " + have + " carried", cx - 10, y, GREY);
				if (need > have) {
					g.text(this.font, (need - have) + " missing", cx + 115, y, RED);
				}
				y += 10;
				shown++;
			}
			if (shown < rows.size()) {
				g.text(this.font, "+ " + (rows.size() - shown) + " more", cx - 155, y, GREY);
			}
		}
	}
}
