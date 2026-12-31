// SMP: the schematics to browse (docs/BROWSE-PLAN.md). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * MineMev's posts and what friends share, as cards (SmpBrowseScreen). A card is looked at first (SmpSchemDetail): what a build takes and
 * what to look out for should be seen before it is ours. A post shows its own picture; a friend's build has none, so its three most used
 * blocks stand there.
 */
final class SmpBrowseSchem extends SmpBrowseScreen {
	private static final Tab[] TABS = {
		new Tab("minemev", "MineMev", "Search farms and machines", false),
		new Tab("friends", "Friends", "Search your friends' builds", true),
	};

	private final Screen home;

	SmpBrowseSchem(final Screen home) {
		super("Browse schematics", home);
		this.home = home;
	}

	@Override
	Tab[] tabs() { return TABS; }

	@Override
	String url(final Tab t, final String q, final int page) {
		return "/browse/schem/list?tab=" + t.id() + "&page=" + page + "&q=" + encode(q);
	}

	@Override
	int wide() { return 180; }

	@Override
	int high(final int cardW) { return cardW * 9 / 16; }

	@Override
	boolean third() { return true; }

	@Override
	String button(final Entry e) { return "Look"; }

	@Override
	void take(final Entry e) { this.open(e); }

	@Override
	void open(final Entry e) { this.minecraft.gui.setScreen(new SmpSchemDetail(this, e)); }

	@Override
	String empty(final Tab t, final String q) {
		return !q.isEmpty() ? "Nothing found. Try one simple word, like iron or storage."
			: t.id().equals("friends") ? "Nobody shares a build right now. Yours: pick it on the Schematics page, then press Share." : "Nothing here yet.";
	}

	@Override
	String first() { return "Look at anything: you see what it takes before you add it."; }

	@Override
	String kind() { return "schematics"; }

	/** It is in our own list now (or always was): there, picked. */
	void openMine(final String id) {
		SmpSchematics.showNext(id);
		this.minecraft.gui.setScreen(this.home);
	}

	/** The post's own picture, the small one for a card. */
	private static String file(final Entry e) { return "/browse/schem/pic/" + e.id + "/0.png?s=1"; }

	@Override
	void soon(final Entry e) {
		if (yes(e.json, "pic")) {
			this.pictures.get(file(e), false);
		}
	}

	/** The items of a card's most used blocks (a wall torch, water: whatever has none is left out). */
	private static List<ItemStack> top(final Entry e) {
		List<ItemStack> out = new ArrayList<>();
		if (e.json.has("top")) {
			for (JsonElement el : e.json.getAsJsonArray("top")) {
				JsonArray a = el.getAsJsonArray();
				Identifier id = Identifier.tryParse(a.get(0).getAsString());
				Item item = id == null ? Items.AIR : BuiltInRegistries.BLOCK.getOptional(id).map(b -> b.asItem()).orElse(Items.AIR);
				if (item != Items.AIR) {
					out.add(item.getDefaultInstance());
				}
			}
		}
		return out;
	}

	@Override
	void picture(final GuiGraphicsExtractor g, final Entry e, final int x, final int y, final int w, final int h, final boolean on, final boolean turns,
			final double dt) {
		if (yes(e.json, "pic")) {
			Identifier id = this.pictures.get(file(e), false);
			if (id != null) {
				g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0f, 0f, w, h, w, h);
			} else if (this.pictures.failed(file(e))) {
				SmpHudKit.text(g, "no picture", x + (w - this.font.width("no picture")) / 2, y + h / 2 - 4, SmpHudKit.IRON);
			}
			return;
		}
		List<ItemStack> top = top(e);
		if (top.isEmpty()) {
			SmpHudKit.text(g, "no picture", x + (w - this.font.width("no picture")) / 2, y + h / 2 - 4, SmpHudKit.IRON);
			return;
		}
		float size = Math.max(1F, Math.min(h / 24F, (w - 12) / (20F * top.size() - 4F))), step = 20 * size;    // as large as the card lets them be
		float x0 = x + (w - step * top.size() + 4 * size) / 2, y0 = y + (h - 16 * size) / 2;
		for (int i = 0; i < top.size(); i++) {
			g.pose().pushMatrix();
			g.pose().translate(x0 + i * step, y0);
			g.pose().scale(size, size);
			g.item(top.get(i), 0, 0);
			g.pose().popMatrix();
		}
	}
}
