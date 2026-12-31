// SMP: the screen to browse skins and schematics (docs/BROWSE-PLAN.md). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

/**
 * Tabs and a search box on top, under them a page of cards that scrolls and brings the next ones by itself. Everything comes from our own
 * gateway (/browse/…, smpgate/browse.py), the only one that talks to other sites. A card has a picture part that the subclass draws, its
 * words, and one green button; a press anywhere else on it opens it.
 * <p>
 * Keys: the arrows choose, Enter opens, Tab changes the tab, any letter goes into the search box. A controller's d-pad and A press just
 * those, LB / RB change the tab (SmpSlots). Fingers drag the page.
 */
abstract class SmpBrowseScreen extends SmpCardScreen {
	/** {@code live}: searches while typing; otherwise with Enter or "Find" (a question that goes to another site). */
	record Tab(String id, String label, String hint, boolean live) {
	}

	/** One card as the gateway sent it. */
	static final class Entry {
		final JsonObject json;
		final String id, title, line, second, by, badge;
		/** The words as they fit a card, for {@link #fitted} pixels: measured once, not in every frame. */
		private String title1, line1, second1, button;
		private int fitted = -1, buttonW, badgeW;

		Entry(final JsonObject j) {
			this.json = j;
			this.id = string(j, "id");
			this.title = string(j, "title");
			this.line = string(j, "line");
			this.second = string(j, "second");
			this.by = string(j, "by");
			this.badge = string(j, "badge");
		}

		private void fit(final net.minecraft.client.gui.Font font, final int room, final String button) {
			if (this.fitted != room) {
				this.fitted = room;
				this.title1 = SmpHudKit.fit(font, this.title, room);
				this.line1 = SmpHudKit.fit(font, this.line, room);
				this.second1 = SmpHudKit.fit(font, this.second, room);
				this.button = button;
				this.buttonW = font.width(button);
				this.badgeW = font.width(this.badge);
			}
		}
	}

	interface Answer {
		/** {@code code} 0 = no connection; {@code json} is never null. */
		void done(int code, JsonObject json);
	}

	private static final int BUTTON_H = 16, FIND_W = 36, TOAST_MS = 7000;

	final SmpBrowsePictures pictures = new SmpBrowsePictures();
	private final Screen parent;
	private final Tab[] tabs;
	private final int[] tabWs;
	private int tab;
	private EditBox search;
	private String typed = "", asked = "";
	private long typedAt = -1;

	private final List<Entry> cards = new ArrayList<>();
	private int next = -1, ask;
	private boolean loading, opened;
	private String note = "";
	private boolean bad;

	private String toast = "";
	private boolean toastBad;
	private long toastAt;
	/** The line is the first-time hint: it goes with the first scroll. */
	private boolean hint;

	private final Slide page = new Slide();
	/** The card the keys are on (-1: none yet), and whether they were used last (then the mouse's place doesn't count). */
	private int at = -1;
	private boolean keys, held;
	private int mx = Integer.MIN_VALUE, my;

	// geometry, from layout()
	private int tabsX, tabsY, top, bottom, cols = 1, cardW, picH, cardH, left, findX, searchX, searchY, searchW;

	SmpBrowseScreen(final String title, final Screen parent) {
		super(Component.literal(title));
		this.parent = parent;
		this.tabs = this.tabs();
		this.tabWs = new int[this.tabs.length];
	}

	// ------------------------------------------------------------------ what a subclass says

	abstract Tab[] tabs();

	/** Where a tab's cards come from ("/browse/skins/list?…"), or null: nothing to ask yet ({@link #empty} is shown). */
	abstract String url(Tab t, String q, int page);

	/** How wide a card would like to be, and how high its picture part is then. */
	abstract int wide();

	abstract int high(int cardW);

	/** Cards with a third line of words ({@link Entry#second}). */
	boolean third() {
		return false;
	}

	/** The picture part of a card, {@code turn}: this one may move. */
	abstract void picture(GuiGraphicsExtractor g, Entry e, int x, int y, int w, int h, boolean on, boolean turn, double dt);

	/** After all cards in sight are drawn; the page is y0…y1, {@code room} cards can be in sight at once. */
	void after(final GuiGraphicsExtractor g, final int y0, final int y1, final int room) {
	}

	/** The card is one row out of sight: ask for its picture already. */
	abstract void soon(Entry e);

	/** The card's green button, "" = none. */
	abstract String button(Entry e);

	abstract void take(Entry e);

	abstract void open(Entry e);

	/** Said where the cards would be when there are none. */
	abstract String empty(Tab t, String q);

	/** Said once in this browser, the first time this screen opens. */
	abstract String first();

	/** "skins" or "schematics": what the browser remembers {@link #first} under. */
	abstract String kind();

	// ------------------------------------------------------------------ what a subclass may use

	/** The line at the bottom, for a few seconds. */
	final void say(final String text, final boolean isBad) {
		this.toast = text;
		this.toastBad = isBad;
		this.toastAt = System.currentTimeMillis();
		this.hint = false;
	}

	/** It was taken away meanwhile (404): its card goes, with a line that says so. */
	final void gone(final Entry e, final String why) {
		if (this.cards.remove(e)) {
			this.at = Math.min(this.at, this.cards.size() - 1);
		}
		this.say(why.isEmpty() ? e.title + " isn't here any more." : why, true);
	}

	/** Asks for the tab's cards again (something was shared or taken back). */
	final void reload() {
		this.cards.clear();
		this.page.x = this.page.v = 0;
		this.page.want = Double.NaN;
		this.at = -1;
		this.next = -1;
		this.note = "";
		this.bad = false;
		this.asked = this.typed.trim();
		this.typedAt = -1;
		this.more(0);
	}

	static String string(final JsonObject j, final String key) {
		JsonElement v = j.get(key);
		return v != null && v.isJsonPrimitive() ? v.getAsString() : "";
	}

	static boolean yes(final JsonObject j, final String key) {
		JsonElement v = j.get(key);
		return v != null && v.isJsonPrimitive() && v.getAsBoolean();
	}

	/** The object in this text, an empty one when there is none (an error page of the web server: the code says enough). */
	static JsonObject object(final String text) {
		try {
			JsonElement e = JsonParser.parseString(text == null ? "" : text);
			return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
		} catch (RuntimeException notJson) {
			return new JsonObject();
		}
	}

	/** What went wrong, in the gateway's words or ours. */
	static String why(final int code, final JsonObject j) {
		String said = string(j, "error");
		return !said.isEmpty() ? said : code == 0 ? "No connection. Try again." : "That didn't work (" + code + "). Try again in a moment.";
	}

	static void ask(final String method, final String url, final String body, final Answer a) {
		request(method, url, body, (code, text) -> a.done(code, object(text)));
	}

	// ------------------------------------------------------------------ asking for cards

	private void more(final int number) {
		int mine = ++this.ask;
		String url = this.url(this.tabs[this.tab], this.asked, number);
		this.loading = url != null;
		if (url == null) {
			return;
		}
		ask("GET", url, null, (code, j) -> {
			if (mine != this.ask) {
				return;                                             // another tab or other words since
			}
			this.loading = false;
			this.next = -1;
			if (code != 200) {
				if (this.cards.isEmpty()) {
					this.note = why(code, j);
					this.bad = true;
				} else {
					this.say(why(code, j), true);
				}
				return;
			}
			this.note = string(j, "note");
			if (j.get("cards") instanceof JsonArray list) {
				for (JsonElement e : list) {
					if (e.isJsonObject()) {
						Entry entry = new Entry(e.getAsJsonObject());
						if (this.cards.stream().noneMatch(c -> c.id.equals(entry.id))) {   // (the list moved on between two pages)
							this.cards.add(entry);
						}
					}
				}
			}
			JsonElement n = j.get("next");
			this.next = n != null && n.isJsonPrimitive() ? n.getAsInt() : -1;
		});
	}

	// ------------------------------------------------------------------ where things are

	@Override
	protected void init() {
		if (this.search == null) {                                  // one box for the screen's life: its text and cursor stay
			this.search = new EditBox(this.font, 0, 0, 100, 16, Component.literal("Search"));
			this.search.setMaxLength(40);
			this.search.setResponder(s -> {
				if (!s.equals(this.typed)) {
					this.typed = s;
					this.typedAt = System.currentTimeMillis();
				}
			});
		}
		super.init();                                               // (layout() puts the box in its place)
		this.addRenderableWidget(this.search);
		if (!this.opened) {
			this.opened = true;
			this.reload();
			if (firstTime(this.kind())) {
				this.say(this.first(), false);
				this.hint = true;
			}
		}
	}

	@Override
	void layout() {
		int under = this.back % 10000;
		this.tabsX = this.back > 0 ? this.back / 10000 + 6 : GAP;
		this.tabsY = this.height >= 260 && this.back == 0 ? 24 : 4;     // (room for the title above them)
		int end = this.tabsX + this.tabsW() + 10, room = this.width - GAP - end;
		boolean two = room < 96 + 4 + FIND_W;                       // narrow: the search box under the tabs
		this.searchY = two ? this.tabsY + 22 : this.tabsY;
		this.searchW = Math.min(200, (two ? this.width - 2 * GAP : room) - 4 - FIND_W);
		this.findX = two ? GAP + this.searchW + 4 : this.width - GAP - FIND_W;
		this.searchX = this.findX - 4 - this.searchW;
		if (two && under > this.searchY) {
			this.searchX += this.tabsX - GAP;                       // (beside the phone's "back", not under it)
			this.findX += this.tabsX - GAP;
		}
		this.top = Math.max(this.searchY + 22, this.back > 0 ? under + 3 : 0);   // (no card under the phone's "back")
		this.bottom = this.back > 0 ? this.height : this.height - 32;   // (a phone has its own "back": no "Close" along the bottom)
		int all = this.width - 2 * GAP - 6;
		this.cols = Math.max(1, (all + GAP) / (this.wide() + GAP));
		this.cardW = Math.min(this.wide() * 5 / 4, (all - (this.cols - 1) * GAP) / this.cols);
		int words = textH(this.third()) + BUTTON_H + 4;
		this.picH = Math.min(this.high(this.cardW), Math.max(48, this.bottom - this.top - words - 12));   // a whole card always fits
		this.cardH = this.picH + words;
		this.left = (this.width - this.cols * (this.cardW + GAP) + GAP) / 2;
		this.page.x = clamp(this.page.x, 0, this.most());
		this.search.setX(this.searchX);
		this.search.setY(this.searchY);
		this.search.setWidth(this.searchW);
		this.search.setHint(Component.literal(SmpHudKit.fit(this.font, this.tabs[this.tab].hint, this.searchW - 10)));
	}

	private int tabW(final int i) {
		if (this.tabWs[i] == 0) {
			this.tabWs[i] = this.font.width(this.tabs[i].label) + 16;
		}
		return this.tabWs[i];
	}

	private int tabsW() {
		return this.tabX(this.tabs.length) - 4 - this.tabsX;
	}

	private int tabX(final int i) {
		int x = this.tabsX;
		for (int k = 0; k < i; k++) {
			x += this.tabW(k) + 4;
		}
		return x;
	}

	/** For LB / RB: the tabs' middles (SmpSlots). */
	public static int[] tabCenters(final Screen screen) {
		if (!(screen instanceof SmpBrowseScreen s)) {
			return null;
		}
		int[] out = new int[s.tabs.length * 2];
		for (int i = 0; i < s.tabs.length; i++) {
			out[2 * i] = s.tabX(i) + s.tabW(i) / 2;
			out[2 * i + 1] = s.tabsY + 9;
		}
		return out;
	}

	final int tabNow() {
		return this.tab;
	}

	private double most() {
		int rows = (this.cards.size() + this.cols - 1) / this.cols;
		return Math.max(0, rows * (this.cardH + GAP) + 4 - (this.bottom - this.top));
	}

	private int cardX(final int i) {
		return this.left + i % this.cols * (this.cardW + GAP);
	}

	private int cardY(final int i) {
		return this.top + 4 + i / this.cols * (this.cardH + GAP) - (int) Math.round(this.page.x);
	}

	private int cardAt(final double x, final double y) {
		for (int i = 0; y >= this.top && y < this.bottom && i < this.cards.size(); i++) {
			if (in(x, y, this.cardX(i), this.cardY(i), this.cardW, this.cardH)) {
				return i;
			}
		}
		return -1;
	}

	/** On the button of card i: a little more than what is drawn, for fingers. */
	private boolean onButton(final int i, final double x, final double y) {
		return !this.button(this.cards.get(i)).isEmpty() && in(x, y, this.cardX(i), this.cardY(i) + this.cardH - BUTTON_H - 5, this.cardW, BUTTON_H + 5);
	}

	private boolean onClose(final double x, final double y) {
		return this.back == 0 && in(x, y, GAP, this.height - 28, 80, 24);
	}

	private boolean onFind(final double x, final double y) {
		return in(x, y, this.findX, this.searchY - 2, FIND_W, 20);
	}

	// ------------------------------------------------------------------ input

	private void chooseTab(final int i) {
		if (i != this.tab) {
			this.tab = i;
			this.click();
			this.typed = "";
			this.search.setValue("");
			this.setFocused(null);
			this.layout();
			this.reload();
		}
	}

	private void press(final int i, final boolean button) {
		this.at = i;
		this.click();
		if (button) {
			this.take(this.cards.get(i));
		} else {
			this.open(this.cards.get(i));
		}
	}

	private void find() {
		this.setFocused(null);
		this.reload();
	}

	private void choose(final int i) {
		if (this.cards.isEmpty()) {
			return;
		}
		this.keys = true;
		this.at = Math.max(0, Math.min(this.cards.size() - 1, i));
		double y = this.cardY(this.at) + this.page.x - this.top, room = this.bottom - this.top;   // the whole card comes into sight
		double seen = Double.isNaN(this.page.want) ? this.page.x : this.page.want;
		if (y - 4 < seen) {
			this.page.want = y - 4;
		} else if (y + this.cardH + GAP > seen + room) {
			this.page.want = y + this.cardH + GAP - room;
		}
	}

	@Override
	public boolean keyPressed(final KeyEvent e) {
		int key = e.key(), n = this.cards.size();
		boolean enter = key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER;
		if (this.search.isFocused()) {
			if (enter) {
				this.find();
				return true;
			}
			if (key != InputConstants.KEY_DOWN && key != InputConstants.KEY_TAB) {
				return super.keyPressed(e);
			}
			this.setFocused(null);
		}
		int step = key == InputConstants.KEY_RIGHT ? 1 : key == InputConstants.KEY_LEFT ? -1 : key == InputConstants.KEY_DOWN ? this.cols
			: key == InputConstants.KEY_UP ? -this.cols : 0;
		if (step != 0) {
			int to = this.at + step;
			if (this.at < 0) {
				to = 0;
			} else if (to >= n && this.at / this.cols < (n - 1) / this.cols) {
				to = n - 1;                                         // down into a last row that is shorter
			} else if (to < 0 || to >= n) {
				to = this.at;
			}
			this.choose(to);
			return true;
		}
		if (key == InputConstants.KEY_TAB) {
			this.chooseTab((this.tab + (e.hasShiftDown() ? this.tabs.length - 1 : 1)) % this.tabs.length);
			return true;
		}
		if (enter || key == InputConstants.KEY_SPACE) {
			if (this.at >= 0 && this.at < n) {
				this.press(this.at, false);
			}
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public boolean charTyped(final CharacterEvent e) {
		if (!this.search.isFocused() && e.codepoint() > ' ') {      // typing anywhere is searching
			this.setFocused(this.search);
		}
		return super.charTyped(e);
	}

	@Override
	public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
		this.keys = false;
		if (in(e.x(), e.y(), this.searchX, this.searchY, this.searchW, 16)) {
			return super.mouseClicked(e, doubleClick);
		}
		this.setFocused(null);
		for (int i = 0; i < this.tabs.length; i++) {
			if (in(e.x(), e.y(), this.tabX(i), this.tabsY - 3, this.tabW(i), 23)) {
				this.chooseTab(i);
				return true;
			}
		}
		if (this.onFind(e.x(), e.y())) {
			this.click();
			this.find();
		} else if (this.onClose(e.x(), e.y())) {
			this.click();
			this.onClose();
		} else {
			this.wayY = e.y();
			this.held = true;                                       // what it was on is decided when it is let go: it may be a drag
			this.pressed(this.page);
		}
		return true;
	}

	/** Where the finger was last. The game hands on its way once a frame, but its lifting at once: the rest of the way comes with that. */
	private double wayY;

	private void way(final MouseButtonEvent e) {
		double dy = e.y() - this.wayY;
		this.wayY = e.y();
		if (dy != 0) {
			this.dragged(this.page, dy);
		}
	}

	@Override
	public boolean mouseDragged(final MouseButtonEvent e, final double dx, final double dy) {
		if (this.held) {
			this.way(e);
			return true;
		}
		return super.mouseDragged(e, dx, dy);
	}

	@Override
	public boolean mouseReleased(final MouseButtonEvent e) {
		if (!this.held) {
			return super.mouseReleased(e);
		}
		this.way(e);
		this.held = false;
		if (this.released(this.page)) {
			int i = this.cardAt(e.x(), e.y());
			if (i >= 0) {
				this.press(i, this.onButton(i, e.x(), e.y()));
			}
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(final double x, final double y, final double sx, final double sy) {
		this.page.wheel(sy, 60);
		return true;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void removed() {
		this.pictures.free();
		this.held = false;
		if (SmpCarDebug.HERE) {
			publish("{\"textures\":" + SmpBrowsePictures.live + ",\"bytes\":" + SmpBrowsePictures.liveBytes + "}");
		}
		super.removed();
	}

	// ------------------------------------------------------------------ drawing

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float partial) {
		double dt = this.frame(g);
		this.pictures.begin();
		if (this.typedAt >= 0 && this.tabs[this.tab].live && System.currentTimeMillis() - this.typedAt > 350) {
			if (this.typed.trim().equals(this.asked)) {
				this.typedAt = -1;
			} else {
				this.reload();
			}
		}
		if (this.held) {
			this.page.x = clamp(this.page.x, 0, this.most());
		} else {
			this.page.step(dt, this.most());
		}
		if (this.next >= 0 && !this.loading && this.page.x > this.most() - this.cardH) {
			this.more(this.next);
		}
		if (mouseX != this.mx || mouseY != this.my) {
			this.keys &= this.mx == Integer.MIN_VALUE || SmpGamepad.parked(mouseX, mouseY);
			this.mx = mouseX;
			this.my = mouseY;
		}
		if (this.tabsY > 12) {
			SmpHudKit.text(g, this.title.getString(), (this.width - this.font.width(this.title)) / 2, 8, SmpHudKit.TEXT);
		}
		for (int i = 0; i < this.tabs.length; i++) {
			int x = this.tabX(i), w = this.tabW(i);
			boolean on = i == this.tab, over = in(mouseX, mouseY, x, this.tabsY - 3, w, 23);
			g.fill(x, this.tabsY, x + w, this.tabsY + 18, on ? PANEL_ON : PANEL);
			g.fill(x, this.tabsY + 16, x + w, this.tabsY + 18, on ? SmpHudKit.GLOW : over ? SmpHudKit.DOOM : 0);
			SmpHudKit.text(g, this.tabs[i].label, x + 8, this.tabsY + 4, on || over ? SmpHudKit.TEXT : SmpHudKit.IRON);
		}
		g.fill(this.findX, this.searchY, this.findX + FIND_W, this.searchY + 16, this.onFind(mouseX, mouseY) ? 0xFF6BA277 : SmpHudKit.DOOM);
		SmpHudKit.text(g, "Find", this.findX + (FIND_W - this.font.width("Find")) / 2, this.searchY + 4, 0xFFFFFFFF);
		this.cards(g, mouseX, mouseY, dt);
		if (this.back == 0) {
			this.button(g, "Close", GAP, this.height - 26, 80, false, this.onClose(mouseX, mouseY));
		}
		super.extractRenderState(g, mouseX, mouseY, partial);
		if (this.hint && this.page.x > 3) {
			this.toast = "";
			this.hint = false;
		}
		if (!this.toast.isEmpty() && System.currentTimeMillis() - this.toastAt < TOAST_MS) {
			int side = this.back == 0 ? 2 * (GAP + 80 + 4) : 16;    // (never over "Close")
			String s = SmpHudKit.fit(this.font, this.toast, this.width - side - 16);
			int w = this.font.width(s) + 16, x = (this.width - w) / 2, y = this.height - 26;
			SmpHudKit.panel(g, x, y, x + w, y + 20, this.toastBad ? SmpHudKit.BLOOD : SmpHudKit.GLOW);
			SmpHudKit.text(g, s, x + 8, y + 6, SmpHudKit.TEXT);
		}
		this.pictures.end();
		if (SmpCarDebug.HERE && asked()) {
			this.probe();
		}
	}

	private void cards(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final double dt) {
		int over = this.keys || this.held ? -1 : this.cardAt(mouseX, mouseY), row = this.cardH + GAP;
		boolean calm = SmpHeavy.lowMemory();                        // a phone: only the chosen one moves
		g.enableScissor(0, this.top, this.width, this.bottom);
		for (int i = 0; i < this.cards.size(); i++) {
			Entry e = this.cards.get(i);
			int x = this.cardX(i), y = this.cardY(i);
			if (y >= this.bottom || y + this.cardH <= this.top) {
				if (y < this.bottom + row && y + this.cardH > this.top - row) {
					this.soon(e);
				}
				continue;
			}
			boolean on = i == this.at, near = i == over;
			g.fill(x - 1, y - 1, x + this.cardW + 1, y + this.cardH + 1, on ? SmpHudKit.GLOW : near ? SmpHudKit.DOOM : 0xFF2A3136);
			g.fill(x, y, x + this.cardW, y + this.cardH, on ? 0xFF16201A : 0xFF101417);
			g.fillGradient(x, y, x + this.cardW, y + this.picH, 0xFF333B41, 0xFF1A1F22);
			if (e.fitted != this.cardW - 10) {
				e.fit(this.font, this.cardW - 10, this.button(e));
			}
			this.picture(g, e, x, y, this.cardW, this.picH, on, on || near || !calm, dt);
			if (!e.badge.isEmpty()) {
				int bw = e.badgeW + 8;
				g.fill(x + this.cardW - bw - 3, y + 3, x + this.cardW - 3, y + 15, 0xD0050607);
				SmpHudKit.text(g, e.badge, x + this.cardW - bw + 1, y + 5, SmpHudKit.GLOW);
			}
			int ty = y + this.picH;
			SmpHudKit.text(g, e.title1, x + 5, ty + 4, SmpHudKit.TEXT);
			SmpHudKit.text(g, e.line1, x + 5, ty + 14, SmpHudKit.IRON);
			if (this.third()) {
				SmpHudKit.text(g, e.second1, x + 5, ty + 24, SmpHudKit.IRON);
			}
			String b = e.button;
			if (!b.isEmpty()) {
				int by = y + this.cardH - BUTTON_H - 3;
				g.fill(x + 3, by, x + this.cardW - 3, by + BUTTON_H, near && this.onButton(i, mouseX, mouseY) ? 0xFF6BA277 : SmpHudKit.DOOM);
				SmpHudKit.text(g, b, x + (this.cardW - e.buttonW) / 2, by + 4, 0xFFFFFFFF);
			}
		}
		g.disableScissor();
		this.after(g, this.top, this.bottom, this.cols * ((this.bottom - this.top + row - 1) / row + 1));
		if (this.cards.isEmpty()) {
			String s = this.loading ? "looking…" : !this.note.isEmpty() ? this.note : this.empty(this.tabs[this.tab], this.asked);
			int y = this.top + Math.max(10, (this.bottom - this.top) / 3);
			for (net.minecraft.util.FormattedCharSequence l : this.font.split(Component.literal(s), Math.min(320, this.width - 30))) {
				g.text(this.font, l, (this.width - this.font.width(l)) / 2, y, this.bad ? SmpHudKit.BLOOD : SmpHudKit.IRON, true);
				y += 11;
			}
		}
		double most = this.most();
		if (most > 0) {                                             // there is more: how far down this is
			int room = this.bottom - this.top - 4, len = Math.max(12, (int) (room * (double) room / (room + most)));
			int y = this.top + 2 + (int) Math.round((room - len) * this.page.x / most);
			g.fill(this.width - 4, this.top + 2, this.width - 2, this.top + 2 + room, 0x402A3136);
			g.fill(this.width - 4, y, this.width - 2, y + len, SmpHudKit.DOOM);
		}
	}

	// ------------------------------------------------------------------ for the tests: what is on it and where, GUI pixels

	private void probe() {
		StringBuilder b = new StringBuilder("{\"tab\":").append(SmpHud.json(this.tabs[this.tab].id)).append(",\"q\":").append(SmpHud.json(this.asked))
			.append(",\"state\":\"").append(this.loading ? "loading" : this.bad ? "bad" : this.cards.isEmpty() ? "empty" : "cards").append("\",\"note\":")
			.append(SmpHud.json(this.note)).append(",\"toast\":").append(SmpHud.json(this.toast)).append(",\"size\":[").append(this.width).append(',')
			.append(this.height).append("],\"view\":[").append(this.top).append(',').append(this.bottom).append("],\"y\":").append(Math.round(this.page.x))
			.append(",\"most\":").append(Math.round(this.most())).append(",\"at\":").append(this.at).append(",\"textures\":").append(SmpBrowsePictures.live)
			.append(",\"bytes\":").append(SmpBrowsePictures.liveBytes).append(",\"drawn\":").append(SmpSkinShelf.Pip.drawn).append(",\"search\":[").append(this.searchX).append(',').append(this.searchY).append(',')
			.append(this.searchW).append(",16],\"find\":[").append(this.findX).append(',').append(this.searchY).append(',').append(FIND_W)
			.append(",16],\"tabs\":[");
		for (int i = 0; i < this.tabs.length; i++) {
			b.append(i > 0 ? "," : "").append("{\"id\":").append(SmpHud.json(this.tabs[i].id)).append(",\"box\":[").append(this.tabX(i)).append(',')
				.append(this.tabsY).append(',').append(this.tabW(i)).append(",18]}");
		}
		b.append("],\"cards\":[");
		for (int i = 0; i < this.cards.size(); i++) {
			Entry e = this.cards.get(i);
			int x = this.cardX(i), y = this.cardY(i);
			b.append(i > 0 ? "," : "").append("{\"id\":").append(SmpHud.json(e.id)).append(",\"title\":").append(SmpHud.json(e.title)).append(",\"box\":[")
				.append(x).append(',').append(y).append(',').append(this.cardW).append(',').append(this.cardH).append("],\"button\":");
			if (this.button(e).isEmpty()) {
				b.append("null}");
			} else {
				b.append('[').append(x + 3).append(',').append(y + this.cardH - BUTTON_H - 3).append(',').append(this.cardW - 6).append(',').append(BUTTON_H)
					.append("]}");
			}
		}
		publish(b.append("]}").toString());
	}

	/** A test wants to know (writing all cards down in every frame would be measured as ours). */
	@JSBody(script = "return !!window.__smpBrowseAsk;")
	private static native boolean asked();

	@JSBody(params = "s", script = "window.__smpBrowse = s; window.__smpBrowseAsk = false;")
	private static native void publish(String s);

	// ------------------------------------------------------------------ JS bridges

	@JSFunctor
	private interface TextAnswer extends JSObject {
		void done(int code, String text);
	}

	@JSBody(params = {"method", "url", "body", "cb"}, script = "fetch(url, { method: method, credentials: 'same-origin', cache: 'no-store',"
		+ " headers: body === null ? {} : { 'Content-Type': 'application/json' }, body: body === null ? undefined : body })"
		+ ".then(function (r) { return r.text().then(function (t) { return [r.status, t]; }); })"
		+ ".catch(function () { return [0, '']; }).then(function (a) { cb(a[0], a[1]); });")
	private static native void request(String method, String url, String body, TextAnswer cb);

	@JSBody(params = "s", script = "return encodeURIComponent(s);")
	static native String encode(String s);

	@JSBody(params = "what", script = "try { var k = 'smp.browse.' + what; if (localStorage.getItem(k)) { return false; }"
		+ " localStorage.setItem(k, '1'); return true; } catch (e) { return false; }")
	private static native boolean firstTime(String what);
}
