// SMP: one schematic of the Browse screen, looked at before it is added (docs/BROWSE-PLAN.md). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.teavm.jso.JSBody;

/**
 * The build turning in 3D beside everything there is to know: who made it, how big it is, what to look out for, what it says about itself,
 * and what it takes, next to what we carry (counted here, from the blocks themselves). On a narrow screen the text goes under the build.
 * The blocks are fetched when it opens and go when it closes; nothing is ours until "Add" is pressed.
 */
public final class SmpSchemDetail extends SmpCardScreen {
	private static final int BUTTON_H = 20, LINE = 10, ITEM_LINE = 18;
	private static final long SLICE_NS = 3_000_000;

	/** One line of the text: plain, or an item with a number on the right. */
	private record Row(String text, int color, ItemStack icon, String right, int rightColor) {
		int h() { return this.icon == null ? LINE : ITEM_LINE; }
	}

	private final SmpBrowseSchem from;
	private final SmpBrowseScreen.Entry entry;
	/** The one shown: the entry's own, or another file of the same post. */
	private String id;
	private JsonObject about;
	private String problem = "", said = "";
	private boolean bad, adding, closed;
	private int asked;

	private SmpSchematics.Load load;
	private SmpSchematics.Schem schem;
	private final SmpSchemView view = new SmpSchemView();
	private final SmpBrowsePictures pictures = new SmpBrowsePictures();
	private AbstractWidget stage;
	private int[] times;                                    // of each palette entry
	private int cellAt;
	private final Map<Item, int[]> items = new HashMap<>();
	private int ticks;

	private final Slide scroll = new Slide();
	private boolean held;
	private List<Row> rows = List.of();
	private int rowsH;

	// geometry, from layout()
	private int viewX, viewY, viewW, viewH, infoX, infoY, infoW, infoH, buttonY;

	SmpSchemDetail(final SmpBrowseSchem from, final SmpBrowseScreen.Entry entry) {
		super(Component.literal(entry.title));
		this.from = from;
		this.entry = entry;
		this.look(entry.id);
	}

	// ------------------------------------------------------------------ what it is

	private void look(final String which) {
		this.id = which;
		this.about = null;
		this.problem = this.said = "";
		this.dropBuild();
		this.scroll.x = 0;
		this.scroll.grab();
		int mine = ++this.asked;
		SmpBrowseScreen.ask("GET", "/browse/schem/card/" + which, null, (code, json) -> {
			if (this.closed || mine != this.asked) {
				return;
			}
			if (code != 200 || !json.has("warnings")) {
				this.problem = SmpBrowseScreen.why(code, json);
				if (code == 404) {
					this.from.gone(this.entry, "");
				}
			} else {
				this.about = json;
				if (json.get("size").isJsonArray()) {
					this.load = new SmpSchematics.Load(which, text("title"), "/browse/schem/file/" + which + ".nbt");
				}
			}
			this.words();
		});
		this.words();
	}

	private String text(final String key) {
		return this.about == null ? "" : SmpBrowseScreen.string(this.about, key);
	}

	private boolean is(final String key) {
		return "true".equals(this.text(key));
	}

	private void dropBuild() {
		if (this.load != null) {
			this.load.drop();
			this.load = null;
		}
		this.view.free();
		this.schem = null;
		this.times = null;
		this.cellAt = 0;
		this.items.clear();
	}

	/** A few milliseconds a frame: read the file, then count its blocks. */
	private void work() {
		long until = System.nanoTime() + SLICE_NS;
		if (this.load != null && this.load.step(until)) {
			this.schem = this.load.out;
			if (this.schem == null) {
				this.say(this.load.error, true);
			} else {
				this.view.show(this.schem);
				this.times = new int[this.schem.palette.size()];
			}
			this.load = null;
			this.words();
			return;
		}
		if (this.schem == null || this.times == null) {
			return;
		}
		short[] cells = this.schem.cells;
		while (this.cellAt < cells.length && System.nanoTime() < until) {
			for (int end = Math.min(cells.length, this.cellAt + 8192); this.cellAt < end; this.cellAt++) {
				this.times[cells[this.cellAt]]++;
			}
		}
		if (this.cellAt >= cells.length) {
			for (int i = 1; i < this.times.length; i++) {
				if (this.times[i] > 0) {
					SmpSchematics.need(this.schem.palette.get(i), this.times[i], this.items);
				}
			}
			this.times = null;
			this.words();
		}
	}

	@Override
	public void tick() {
		if (++this.ticks % 20 == 0 && !this.items.isEmpty()) {      // what we carry changes while we look (a friend throws us something)
			this.words();
		}
	}

	// ------------------------------------------------------------------ the text

	private void wrap(final List<Row> to, final String s, final int color, final int most) {
		int n = 0;
		for (String part : s.split("\n")) {
			for (FormattedText line : this.font.splitIgnoringLanguage(FormattedText.of(part), Math.max(40, this.infoW - 8))) {
				if (n++ < most) {
					to.add(new Row(line.getString(), color, null, "", 0));
				}
			}
		}
	}

	private static void gap(final List<Row> to) {
		to.add(new Row("", 0, null, "", 0));
	}

	private static String thousands(final int n) {
		return String.valueOf(n).replaceAll("(?<=\\d)(?=(\\d{3})+$)", ",");
	}

	/** Makes the text again: after an answer, a new width, the count, or when what we carry may have changed. */
	private void words() {
		if (this.font == null || this.infoW == 0) {
			return;                                                 // not on the screen yet: layout() comes here
		}
		List<Row> to = new ArrayList<>();
		this.wrap(to, this.about == null ? this.entry.title : this.text("title"), SmpHudKit.TEXT, 2);
		if (this.about == null) {
			gap(to);
			this.wrap(to, this.problem.isEmpty() ? "One moment…" : this.problem, this.problem.isEmpty() ? SmpHudKit.IRON : SmpHudKit.BLOOD, 6);
			this.take(to);
			return;
		}
		String site = this.text("link").isEmpty() ? "" : " on MineMev";
		if (!this.text("by").isEmpty()) {
			this.wrap(to, (this.is("mine") ? "yours, shared with your friends" : "by " + this.text("by") + site), SmpHudKit.IRON, 2);
		}
		if (this.about.get("size").isJsonArray()) {
			JsonArray s = this.about.getAsJsonArray("size");
			this.wrap(to, s.get(0).getAsInt() + "×" + s.get(2).getAsInt() + " blocks, " + s.get(1).getAsInt() + " high · " + thousands(this.about.get("blocks").getAsInt())
				+ " to place", SmpHudKit.GLOW, 2);
		}
		boolean named = false;                                       // (the warning names the version too)
		for (JsonElement w : this.about.getAsJsonArray("warnings")) {
			named |= !this.text("version").isEmpty() && w.getAsJsonObject().get("text").getAsString().contains(this.text("version"));
		}
		if (!this.text("version").isEmpty() && !named) {
			this.wrap(to, "made for " + this.text("version"), SmpHudKit.IRON, 1);
		}
		for (JsonElement w : this.about.getAsJsonArray("warnings")) {
			JsonObject o = w.getAsJsonObject();
			gap(to);
			this.wrap(to, o.get("text").getAsString(), "stop".equals(o.get("level").getAsString()) ? SmpHudKit.BLOOD : SmpHudKit.EMBER, 8);
		}
		if (this.schem != null && !this.schem.unknown.isEmpty()) {
			List<String> names = new ArrayList<>(this.schem.unknown);
			gap(to);
			this.wrap(to, "Our version doesn't have these blocks, so they are missing here: " + String.join(", ", names.subList(0, Math.min(5, names.size())))
				+ (names.size() > 5 ? " and " + (names.size() - 5) + " more" : "") + ".", SmpHudKit.EMBER, 6);
		}
		boolean words = !this.text("description").isEmpty();        // the maker's: after what it takes, which is what everybody looks for
		if (words && (!this.items.isEmpty() || this.load != null || this.times != null)) {
			gap(to);
			this.wrap(to, "What " + (this.text("by").isEmpty() ? "the maker" : this.text("by")) + " says about it is under the list.", SmpHudKit.IRON, 2);
		}
		if (!this.items.isEmpty()) {
			this.materials(to);
		} else if (this.load != null || this.times != null) {
			gap(to);
			to.add(new Row("counting what it takes…", SmpHudKit.IRON, null, "", 0));
		}
		if (words) {
			gap(to);
			to.add(new Row("From " + (this.text("by").isEmpty() ? "the maker" : this.text("by")), SmpHudKit.TEXT, null, "", 0));
			this.wrap(to, this.text("description"), SmpHudKit.DIM, 40);
		}
		this.take(to);
	}

	private void materials(final List<Row> to) {
		boolean carry = this.minecraft.player != null;
		if (carry) {
			SmpSchematics.carried(this.minecraft, this.items);
		}
		List<Map.Entry<Item, int[]>> all = new ArrayList<>(this.items.entrySet());
		all.sort((a, b) -> Integer.compare(b.getValue()[0], a.getValue()[0]));
		int ready = 0;
		boolean stacks = false;
		for (Map.Entry<Item, int[]> e : all) {
			ready += e.getValue()[1] >= e.getValue()[0] ? 1 : 0;
			stacks |= e.getValue()[0] >= e.getKey().getDefaultMaxStackSize() && e.getKey().getDefaultMaxStackSize() > 1;
		}
		gap(to);
		to.add(new Row("What it takes", SmpHudKit.TEXT, null, carry ? "you have / need" : "", SmpHudKit.IRON));
		if (carry) {
			this.wrap(to, "Enough on you: " + ready + " of " + all.size() + (all.size() == 1 ? " kind." : " kinds."), ready > 0 ? SmpHudKit.GLOW : SmpHudKit.IRON, 2);
		}
		if (stacks) {
			to.add(new Row("st = stacks", SmpHudKit.IRON, null, "", 0));
		}
		for (Map.Entry<Item, int[]> e : all) {
			int need = e.getValue()[0], have = Math.min(need, e.getValue()[1]);
			String n = SmpSchematics.stacks(e.getKey(), need);
			ItemStack stack = e.getKey().getDefaultInstance();
			to.add(new Row(stack.getHoverName().getString(), SmpHudKit.TEXT, stack, !carry ? n : SmpSchematics.stacks(e.getKey(), have) + " / " + n,
				have >= need ? SmpHudKit.GLOW : SmpHudKit.IRON));
		}
	}

	private void take(final List<Row> to) {
		this.rows = to;
		this.rowsH = to.stream().mapToInt(Row::h).sum() + 6;
	}

	// ------------------------------------------------------------------ where things are

	@Override
	void layout() {
		int right = this.back / 10000, under = this.back % 10000 == 0 ? 8 : this.back % 10000 + 4;
		this.buttonY = this.height - 28;
		boolean wide = this.width >= 300 && this.width * 4 >= this.height * 5;
		int all = this.buttonY - 8;
		if (wide) {
			int total = Math.min(this.width - 2 * GAP, 640), x = (this.width - total) / 2;
			this.viewX = x;
			this.viewW = (total - GAP) / 2;
			this.viewY = x < right + 4 ? under : 8;
			this.viewH = all - this.viewY;
			this.infoX = x + this.viewW + GAP;
			this.infoW = total - this.viewW - GAP;
			this.infoY = this.infoX < right + 4 ? under : 8;
		} else {
			this.viewX = this.infoX = GAP;
			this.viewW = this.infoW = this.width - 2 * GAP;
			this.viewY = under;
			this.viewH = (all - under) * 2 / 5;
			this.infoY = this.viewY + this.viewH + GAP;
		}
		this.infoH = all - this.infoY;
		this.clearWidgets();
		this.stage = this.addRenderableWidget(this.view.widget(this.viewX, this.viewY, this.viewW, this.viewH));
		this.words();
	}

	private double most() {
		return Math.max(0, this.rowsH - this.infoH + 8);
	}

	private String[] buttons() {
		JsonArray files = this.about != null && this.about.has("files") ? this.about.getAsJsonArray("files") : new JsonArray();
		String other = files.size() < 2 ? "" : "Version " + (this.fileAt(files) + 1) + " of " + files.size();
		String main = this.adding ? "Adding…" : this.about == null ? "" : this.is("mine") || this.is("taken") ? "Open it" : this.is("can_add") ? "Add" : "";
		return new String[] {this.back > 0 ? "" : "Back", other, this.text("link").isEmpty() ? "" : "On MineMev", main};
	}

	private int fileAt(final JsonArray files) {
		for (int i = 0; i < files.size(); i++) {
			if (files.get(i).getAsJsonObject().get("id").getAsString().equals(this.id)) {
				return i;
			}
		}
		return 0;                                                   // the post itself shows its first one
	}

	/** Four places under the build and its text: "Back" on the left (a phone has its own), the others side by side from the right. */
	private int buttonX(final int i) {
		int place = i;
		if (i > 0) {
			String[] b = this.buttons();
			place = 3;
			for (int k = i + 1; k < b.length; k++) {
				place -= b[k].isEmpty() ? 0 : 1;
			}
		}
		return place == 3 ? this.infoX + this.infoW - this.buttonW() : this.viewX + place * (this.buttonW() + 4);
	}

	private int buttonW() {
		return (this.infoX + this.infoW - this.viewX - 12) / 4;
	}

	/** The green one: "Add" or "Open it"; for one that can't be added, the way to its page. */
	private static boolean green(final String[] b, final int i) {
		return !b[i].isEmpty() && (i == 3 || i == 2 && b[3].isEmpty());
	}

	/** For the controller: the buttons, and the text's middle to scroll it with the right stick. */
	public int[] centers() {
		String[] b = this.buttons();
		List<Integer> out = new ArrayList<>();
		for (int i = 0; i < b.length; i++) {
			if (!b[i].isEmpty()) {
				out.add(this.buttonX(i) + this.buttonW() / 2);
				out.add(this.buttonY + BUTTON_H / 2);
			}
		}
		out.add(this.infoX + this.infoW / 2);
		out.add(this.infoY + this.infoH / 2);
		return out.stream().mapToInt(Integer::intValue).toArray();
	}

	// ------------------------------------------------------------------ input

	private void press(final int i) {
		if (this.buttons()[i].isEmpty()) {
			return;
		}
		this.click();
		switch (i) {
			case 0 -> this.onClose();
			case 1 -> {
				JsonArray files = this.about.getAsJsonArray("files");
				this.look(files.get((this.fileAt(files) + 1) % files.size()).getAsJsonObject().get("id").getAsString());
			}
			case 2 -> Util.openUriHandler.test(java.net.URI.create(this.text("link")));     // (a new tab; on a phone the "open" button)
			default -> this.main();
		}
	}

	private void main() {
		if (this.adding) {
			return;
		}
		if (!this.text("my_id").isEmpty()) {
			this.from.openMine(this.text("my_id"));
			return;
		}
		this.adding = true;
		int mine = this.asked;
		SmpBrowseScreen.ask("POST", "/browse/schem/add/" + this.id, null, (code, json) -> {
			this.adding = false;
			if (code == 200) {
				SmpSchematics.refreshList();
			}
			if (this.closed || mine != this.asked) {
				return;
			}
			if (code == 200 && json.has("id")) {
				this.about.addProperty("taken", true);
				this.about.addProperty("my_id", json.get("id").getAsString());
				this.say("It's in your schematics now. Open it to place it in the world.", false);
			} else {
				this.say(SmpBrowseScreen.why(code, json), true);
				if (code == 404) {
					this.from.gone(this.entry, "");
				}
			}
		});
	}

	private void say(final String what, final boolean isBad) {
		this.said = what;
		this.bad = isBad;
	}

	private boolean onInfo(final double x, final double y) {
		return in(x, y, this.infoX, this.infoY, this.infoW, this.infoH);
	}

	@Override
	public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
		if (this.onInfo(e.x(), e.y())) {
			this.held = true;
			this.pressed(this.scroll);
			return true;
		}
		for (int i = 0; i < 4; i++) {
			if (!this.buttons()[i].isEmpty() && in(e.x(), e.y(), this.buttonX(i), this.buttonY - 3, this.buttonW(), BUTTON_H + 6)) {
				this.press(i);
				return true;
			}
		}
		return super.mouseClicked(e, doubleClick);
	}

	@Override
	public boolean mouseDragged(final MouseButtonEvent e, final double dx, final double dy) {
		if (this.held) {
			this.dragged(this.scroll, dy);
			return true;
		}
		return super.mouseDragged(e, dx, dy);
	}

	@Override
	public boolean mouseReleased(final MouseButtonEvent e) {
		if (this.held) {
			this.held = false;
			this.released(this.scroll);
			return true;
		}
		return super.mouseReleased(e);
	}

	@Override
	public boolean mouseScrolled(final double x, final double y, final double sx, final double sy) {
		this.scroll.wheel(sy, 36);
		return true;
	}

	@Override
	public boolean keyPressed(final KeyEvent e) {
		switch (e.key()) {
			case InputConstants.KEY_UP, InputConstants.KEY_DOWN -> this.scroll.wheel(e.key() == InputConstants.KEY_UP ? 1 : -1, 36);
			case InputConstants.KEY_PAGEUP, InputConstants.KEY_PAGEDOWN -> this.scroll.wheel(e.key() == InputConstants.KEY_PAGEUP ? 1 : -1, this.infoH - LINE);
			case InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT -> this.press(1);
			case InputConstants.KEY_RETURN -> this.press(3);
			default -> {
				return super.keyPressed(e);
			}
		}
		return true;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.from);
	}

	@Override
	public void removed() {
		this.closed = true;
		this.dropBuild();
		this.pictures.free();
		publish("null");
		super.removed();
	}

	// ------------------------------------------------------------------ drawing

	/** For the tests (local pages only): what it says and where to press, in GUI pixels. */
	@JSBody(params = "s", script = "if (/^(localhost|127\\.0\\.0\\.1)$/.test(location.hostname)) { window.__smpSchemDetail = s; }")
	private static native void publish(String s);

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float partial) {
		double dt = this.frame(g);
		this.work();
		if (this.held) {
			this.scroll.x = clamp(this.scroll.x, 0, this.most());
		} else {
			this.scroll.step(dt, this.most());
		}
		super.extractRenderState(g, mouseX, mouseY, partial);
		if (this.schem == null && this.about != null && this.about.has("pics") && this.about.get("pics").getAsInt() > 0) {
			this.pictures.begin();                                  // the post's own picture until the blocks are here, or when they can't be
			Identifier pic = this.pictures.get("/browse/schem/pic/" + this.id + "/0.png", false);
			if (pic != null) {
				int w = Math.min(this.viewW - 6, (this.viewH - 32) * W / H), h = w * H / W;
				g.blit(RenderPipelines.GUI_TEXTURED, pic, this.viewX + (this.viewW - w) / 2, this.viewY + (this.viewH - h) / 2, 0f, 0f, w, h, w, h);
			}
			this.pictures.end();
		} else {
			this.pictures.free();
		}
		String over = !this.problem.isEmpty() ? "" : this.about == null ? "getting it…"
			: !this.about.get("size").isJsonArray() ? this.about.has("pics") && this.about.get("pics").getAsInt() > 0 ? "" : "no preview"
			: this.schem == null ? this.load == null ? "no preview" : "getting the blocks… " + (int) (30 * this.load.part()) + "%"
			: this.view.part() < 1 ? "building it… " + (int) (30 + 70 * this.view.part()) + "%" : this.view.note();
		if (!over.isEmpty()) {
			String s = SmpHudKit.fit(this.font, over, this.viewW - 8);
			SmpHudKit.text(g, s, this.viewX + (this.viewW - this.font.width(s)) / 2, this.viewY + this.viewH - 13, SmpHudKit.IRON);
		}
		SmpHudKit.panel(g, this.infoX, this.infoY, this.infoX + this.infoW, this.infoY + this.infoH);
		g.enableScissor(this.infoX + 1, this.infoY + 2, this.infoX + this.infoW - 1, this.infoY + this.infoH - 2);
		int y = this.infoY + 5 - (int) Math.round(this.scroll.x), x = this.infoX + 5, end = this.infoX + this.infoW - 6;
		for (Row r : this.rows) {
			if (y + r.h() > this.infoY && y < this.infoY + this.infoH) {
				int tx = x, ty = y;
				if (r.icon != null) {
					g.item(r.icon, x, y);
					tx += 20;
					ty += 4;
				}
				int rw = this.font.width(r.right);
				SmpHudKit.text(g, SmpHudKit.fit(this.font, r.text, end - tx - (rw == 0 ? 0 : rw + 4)), tx, ty, r.color);
				if (rw > 0) {
					SmpHudKit.text(g, r.right, end - rw, ty, r.rightColor);
				}
			}
			y += r.h();
		}
		g.disableScissor();
		if (this.most() > 0) {                                      // there is more: how far down we are
			int bar = Math.max(12, this.infoH * this.infoH / this.rowsH), at = (int) ((this.infoH - 4 - bar) * this.scroll.x / this.most());
			g.fill(end + 3, this.infoY + 2 + at, end + 5, this.infoY + 2 + at + bar, SmpHudKit.DOOM);
		}
		String[] b = this.buttons();
		for (int i = 0; i < b.length; i++) {
			this.button(g, SmpHudKit.fit(this.font, b[i], this.buttonW() - 4), this.buttonX(i), this.buttonY, this.buttonW(), green(b, i),
				in(mouseX, mouseY, this.buttonX(i), this.buttonY - 3, this.buttonW(), BUTTON_H + 6));
		}
		if (!this.said.isEmpty()) {                                 // over the lower edge of the text, until the next thing is said
			String s = SmpHudKit.fit(this.font, this.said, this.width - 24);
			int w = this.font.width(s) + 12, sx = (this.width - w) / 2;
			SmpHudKit.panel(g, sx, this.buttonY - 24, sx + w, this.buttonY - 6);
			SmpHudKit.text(g, s, sx + 6, this.buttonY - 19, this.bad ? SmpHudKit.BLOOD : SmpHudKit.GLOW);
		}
		if (SmpCarDebug.HERE) {
			this.note(b);
		}
	}

	private String noted = "";

	private void note(final String[] b) {
		StringBuilder sb = new StringBuilder("{\"id\":\"").append(this.id).append("\",\"ready\":").append(this.schem != null && this.times == null && this.view.part() >= 1)
			.append(",\"problem\":\"").append(SmpVoice.json(this.problem)).append("\",\"said\":\"").append(SmpVoice.json(this.said)).append("\",\"rows\":[");
		for (int i = 0; i < this.rows.size(); i++) {
			sb.append(i == 0 ? "\"" : ",\"").append(SmpVoice.json(this.rows.get(i).text + (this.rows.get(i).right.isEmpty() ? "" : " | " + this.rows.get(i).right))).append('"');
		}
		sb.append("],\"info\":[").append(this.infoX).append(',').append(this.infoY).append(',').append(this.infoW).append(',').append(this.infoH).append("],\"view\":[")
			.append(this.viewX).append(',').append(this.viewY).append(',').append(this.viewW).append(',').append(this.viewH).append("],\"scroll\":").append((int) this.scroll.x)
			.append(",\"buttons\":{");
		boolean first = true;
		for (int i = 0; i < b.length; i++) {
			if (!b[i].isEmpty()) {
				sb.append(first ? "\"" : ",\"").append(SmpVoice.json(b[i])).append("\":[").append(this.buttonX(i) + this.buttonW() / 2).append(',').append(this.buttonY + BUTTON_H / 2).append(']');
				first = false;
			}
		}
		String now = sb.append("}}").toString();
		if (!now.equals(this.noted)) {
			this.noted = now;
			publish(now);
		}
	}
}
