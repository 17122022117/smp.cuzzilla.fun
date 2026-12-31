// SMP: the race menu as picture cards (docs/DRIFT-PLAN.md § Race menu). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Tabs on top in two groups, with others and solo (a colour and a mark each, on the tabs, the cards and the button), a line that says what
 * the tab is, under them a row of cards (picture, name, two lines, a badge), under that the chosen card's own row (cars with their bars),
 * and one button. The server sends all of it at once (smp:qol 22, RaceCards) and gets back which card and which item: everything until that
 * press happens here, at once. Both rows are moved by a drag or a flick (finger and mouse), the wheel, or the arrow keys; a controller has
 * its cursor, jumps from card to card with the d-pad and changes the tab with LB / RB (SmpSlots). The cards themselves: SmpCardScreen.
 */
public final class SmpCards extends SmpCardScreen {
	private static final int MSG = 22, ITEM_W = 112, ITEM_H = 34;
	private static final String ROOT = "smp-race/";

	private record Item(String id, String label, String line, int[] bars) {
	}

	private record Card(String id, String title, String line, String second, String badge, String picture, String button, boolean live, boolean locked,
			int[] items, String[] notes) {
	}

	private static final class Tab {
		String id, label, note;
		/** With others, or alone. */
		boolean others;
		List<Card> cards = new ArrayList<>();
		int card;
		/** What is chosen in each card's own row. */
		int[] item;
		double at;
	}

	private static boolean said;

	private final int seq;
	private final List<Item> items;
	private final List<Tab> tabs;
	/** The two groups' names: with others, solo. */
	private final String[] groups;
	private int tab;
	private final Slide cards = new Slide(true), row = new Slide(true);
	/** A press: which row it is on (0 none, 1 cards, 2 items). */
	private int held;

	// geometry, from layout()
	private int pad = 8;
	private boolean names = true, rows;
	/** Cards under each other: one, or as many as a tall screen has room for (they go down first, then to the right). */
	private int lines = 1;
	private int tabY, tabX, noteY, top, cardW, cardH, picH, rowY, buttonY;

	private SmpCards(final Component title, final int seq, final List<Item> items, final List<Tab> tabs, final String[] groups, final int tab) {
		super(title);
		this.seq = seq;
		this.items = items;
		this.tabs = tabs;
		this.groups = groups;
		this.tab = tab;
	}

	// ------------------------------------------------------------------ the wire

	static void reset() {
		said = false;
	}

	/** FEATURES arrived: this client can draw them, once a connection. */
	static void features() {
		if (SmpQolNet.has(SmpQolNet.F_CARDS) && !said) {
			said = SmpQolNet.send(MSG, o -> {
				o.writeByte(0);
				o.writeByte(2);                                 // the groups, the notes
			});
		}
	}

	static void received(final DataInputStream in) throws IOException {
		if (in.readByte() != 2) {
			return;
		}
		int seq = in.readInt();
		String title = in.readUTF();
		String[] groups = {in.readUTF(), in.readUTF()};
		int tab = in.readByte();
		List<Item> items = new ArrayList<>();
		for (int n = in.readShort(); n > 0; n--) {
			items.add(new Item(in.readUTF(), in.readUTF(), in.readUTF(), new int[] {in.readByte(), in.readByte(), in.readByte()}));
		}
		List<Tab> tabs = new ArrayList<>();
		for (int n = in.readByte(); n > 0; n--) {
			Tab t = new Tab();
			t.id = in.readUTF();
			t.label = in.readUTF();
			t.others = in.readByte() == 1;
			t.note = in.readUTF();
			t.card = in.readByte();
			int count = in.readShort();
			t.item = new int[count];
			for (int i = 0; i < count; i++) {
				String id = in.readUTF(), name = in.readUTF(), line = in.readUTF(), second = in.readUTF(), badge = in.readUTF(), picture = in.readUTF(),
					button = in.readUTF();
				int flags = in.readByte();
				t.item[i] = in.readByte();
				int[] own = new int[in.readShort()];
				String[] notes = new String[own.length];
				for (int k = 0; k < own.length; k++) {
					own[k] = in.readShort();
					notes[k] = in.readUTF();
				}
				t.cards.add(new Card(id, name, line, second, badge, picture, button, (flags & 1) != 0, (flags & 2) != 0, own, notes));
			}
			tabs.add(t);
		}
		if (!tabs.isEmpty()) {
			Minecraft.getInstance().gui.setScreen(new SmpCards(Component.literal(title), seq, items, tabs, groups, Math.max(0, Math.min(tab, tabs.size() - 1))));
		}
	}

	@Override
	public void removed() {
		drawn = "null";
		super.removed();
	}

	// ------------------------------------------------------------------ where things are

	/** The phone's "back" button lies on top of the screen: the tabs begin beside it, or under it where there is no room for that. */
	@Override
	void layout() {
		int right = this.back / 10000, bottom = this.back % 10000;
		boolean low = this.height < 230;
		this.tabY = low ? 4 : 10;
		int room = this.width - 8 - (this.tabY - 2 < bottom ? right + 2 : 0);
		this.pad = 8;
		this.names = true;
		this.rows = false;
		if (this.tabsW() > room) {
			this.pad = 4;
		}
		this.rows = this.tabsW() > room && this.height > 300;   // a phone held upright: a row for each group
		if (!this.rows && this.tabsW() > room) {                // a group is its mark alone then; the line under the tabs has the word
			this.names = false;
		}
		if (this.rows) {
			this.pad = 8;
		}
		this.tabX = Math.max(4, (this.width - this.tabsW()) / 2);
		if (this.tabX < right + 6 && this.tabY - 2 < bottom) {
			if (right + 6 + this.tabsW() <= this.width - 4) {
				this.tabX = right + 6;
			} else {
				this.tabY = bottom + 4;
			}
		}
		this.noteY = this.tabY + (low ? 21 : 24) + (this.rows ? 22 : 0);
		this.top = Math.max(this.noteY + (low ? 12 : 16), bottom + 4);
		this.buttonY = this.height - 28;
		this.rowY = this.buttonY - 8 - ITEM_H;
		int text = textH(true);
		this.picH = Math.max(40, Math.min(135, Math.min(this.rowY - 8 - this.top - text, (int) (this.width * 0.62) * H / W)));
		this.cardW = this.picH * W / H;
		this.cardH = this.picH + text;
		this.lines = Math.max(1, Math.min(3, (this.rowY - 8 - this.top + GAP) / (this.cardH + GAP)));
		this.center(true);
	}

	private Tab tab() {
		return this.tabs.get(this.tab);
	}

	private Card card() {
		Tab t = this.tab();
		return t.cards.isEmpty() ? null : t.cards.get(Math.max(0, Math.min(t.card, t.cards.size() - 1)));
	}

	/** How far a row of n can slide, and where its first one begins when they all fit (in the middle). */
	private double most(final int n, final int w) {
		return Math.max(0, n * (w + GAP) + GAP - this.width);
	}

	/** Whether a row has more on this side than the screen shows. */
	private boolean more(final Slide s, final int n, final int w, final boolean right) {
		return right ? s.x < this.most(n, w) - 2 : s.x > 2;
	}

	private int left(final int n, final int w) {
		return Math.max(GAP, (this.width - n * (w + GAP) + GAP) / 2);
	}

	/** How many cards wide the row is. */
	private int wide() {
		return (this.tab().cards.size() + this.lines - 1) / this.lines;
	}

	private int cardY(final int i) {
		return this.top + i % this.lines * (this.cardH + GAP);
	}

	/** The height of all lines of cards. */
	private int cardsH() {
		return Math.min(this.lines, Math.max(1, this.tab().cards.size())) * (this.cardH + GAP) - GAP;
	}

	private int cardX(final int i) {
		return left(this.wide(), this.cardW) + i / this.lines * (this.cardW + GAP) - (int) Math.round(this.cards.x);
	}

	private int itemX(final int i) {
		return left(this.card().items.length, ITEM_W) + i * (ITEM_W + GAP) - (int) Math.round(this.row.x);
	}

	/** The chosen card and item come into the middle ({@code now}: without sliding there). */
	private void center(final boolean now) {
		Card c = this.card();
		if (c == null) {
			return;
		}
		Tab t = this.tab();
		this.cards.want = GAP + t.card / this.lines * (this.cardW + GAP) + this.cardW / 2.0 - this.width / 2.0;
		this.row.want = GAP + t.item[t.card] * (ITEM_W + GAP) + ITEM_W / 2.0 - this.width / 2.0;
		if (now) {
			this.cards.x = clamp(this.cards.want, 0, most(this.wide(), this.cardW));
			this.row.x = clamp(this.row.want, 0, most(c.items.length, ITEM_W));
			this.cards.want = this.row.want = Double.NaN;
		}
	}

	private int tabW(final int i) {
		return this.font.width(this.tabs.get(i).label) + 2 * this.pad;
	}

	/** Tab i begins a group: its mark and name stand before it. */
	private boolean head(final int i) {
		return i == 0 || this.tabs.get(i).others != this.tabs.get(i - 1).others;
	}

	private int headW(final int i) {
		boolean o = this.tabs.get(i).others;
		return 8 + (o ? TWO : ONE)[0].length + (!this.names ? 0 : 3 + this.font.width(this.groups[o ? 0 : 1]));
	}

	/** The width of all of them, or of the wider group when each has its row. */
	private int tabsW() {
		int all = 0, most = 0;
		for (int i = 0; i < this.tabs.size(); i++) {
			if (this.head(i)) {
				if (this.rows) {
					all = 0;
				}
				all += (all == 0 ? 0 : this.pad + 2) + this.headW(i);
			}
			all += this.tabW(i);
			most = Math.max(most, all);
		}
		return most;
	}

	private int tabX(final int i) {
		int x = this.tabX;
		for (int k = 0; k <= i; k++) {
			if (this.head(k)) {
				x = (this.rows || k == 0 ? this.tabX : x + this.pad + 2) + this.headW(k);
			}
			if (k < i) {
				x += this.tabW(k);
			}
		}
		return x;
	}

	private int tabY(final int i) {
		return this.tabY + (this.rows && this.tabs.get(i).others != this.tabs.get(0).others ? 22 : 0);
	}

	private int tone() {
		return tone(this.tab());
	}

	private static int tone(final Tab t) {
		return t.others ? SmpHudKit.EMBER : SmpHudKit.GLOW;
	}

	private static char[][] icon(final Tab t) {
		return t.others ? TWO : ONE;
	}

	private int buttonW() {
		return Math.min(200, this.width / 2 - 12);
	}

	private int buttonX() {
		return this.width - GAP - this.buttonW();
	}

	/** For the controller's d-pad: the middles of everything that can be pressed and is in sight. */
	public int[] centers() {
		List<Integer> out = new ArrayList<>();
		Tab t = this.tab();
		for (int i = 0; i < t.cards.size(); i++) {
			add(out, this.cardX(i) + this.cardW / 2, this.cardY(i) + this.picH / 2);
		}
		Card c = this.card();
		for (int i = 0; c != null && i < c.items.length; i++) {
			add(out, this.itemX(i) + ITEM_W / 2, this.rowY + ITEM_H / 2);
		}
		add(out, this.buttonX() + this.buttonW() / 2, this.buttonY + 10);
		add(out, GAP + 40, this.buttonY + 10);
		return out.stream().mapToInt(Integer::intValue).toArray();
	}

	private void add(final List<Integer> out, final int x, final int y) {
		if (x > 4 && x < this.width - 4) {
			out.add(x);
			out.add(y);
		}
	}

	/** The card (1) or car (2) the d-pad went to, and which one of its tab and card; 0 = none. */
	private int followRow, followAt, followTab, followCard;

	/** The d-pad went to what is in the middle of (x, y); -1: the stick took over. */
	void follow(final int x, final int y) {
		this.followRow = 0;
		this.followTab = this.tab;
		this.followCard = this.tab().card;
		for (int i = 0; i < this.tab().cards.size(); i++) {
			if (x == this.cardX(i) + this.cardW / 2 && y == this.cardY(i) + this.picH / 2) {
				this.followRow = 1;
				this.followAt = i;
			}
		}
		for (int i = 0; this.card() != null && i < this.card().items.length; i++) {
			if (x == this.itemX(i) + ITEM_W / 2 && y == this.rowY + ITEM_H / 2) {
				this.followRow = 2;
				this.followAt = i;
			}
		}
	}

	/** Where that is now; null: nowhere to be. */
	int[] followed() {
		if (this.followRow == 0 || this.followTab != this.tab || this.followRow == 2 && this.followCard != this.tab().card) {
			return null;
		}
		int x = this.followRow == 1 ? this.cardX(this.followAt) + this.cardW / 2 : this.itemX(this.followAt) + ITEM_W / 2;
		int y = this.followRow == 1 ? this.cardY(this.followAt) + this.picH / 2 : this.rowY + ITEM_H / 2;
		return x > 4 && x < this.width - 4 ? new int[] {x, y} : null;
	}

	/** The d-pad is at the end of what a row shows: on by one, if it goes on. */
	void further(final double y, final int way) {
		boolean items = y >= this.rowY;
		if (y < this.top || y >= this.rowY + ITEM_H || items && this.card() == null) {
			return;
		}
		Slide s = items ? this.row : this.cards;
		int w = items ? ITEM_W : this.cardW;
		if (this.more(s, items ? this.card().items.length : this.wide(), w, way > 0)) {
			s.wheel(-way, w + GAP);
		}
	}

	/** For LB / RB: the tabs' middles. */
	public int[] tabCenters() {
		int[] out = new int[this.tabs.size() * 2];
		for (int i = 0; i < this.tabs.size(); i++) {
			out[2 * i] = this.tabX(i) + this.tabW(i) / 2;
			out[2 * i + 1] = this.tabY(i) + 10;
		}
		return out;
	}

	public int tabNow() {
		return this.tab;
	}

	// ------------------------------------------------------------------ input

	private void choose(final int card) {
		Tab t = this.tab();
		if (card >= 0 && card < t.cards.size() && card != t.card) {
			t.card = card;
			this.click();
			this.row.v = 0;
			this.row.x = 0;
		}
		this.center(false);
	}

	private void chooseItem(final int item) {
		Card c = this.card();
		if (c != null && item >= 0 && item < c.items.length && item != this.tab().item[this.tab().card]) {
			this.tab().item[this.tab().card] = item;
			this.click();
		}
		this.center(false);
	}

	private void chooseTab(final int i) {
		if (i != this.tab && i >= 0 && i < this.tabs.size()) {
			this.tab = i;
			this.click();
			this.cards.v = this.row.v = 0;
			this.center(true);
		}
	}

	private void go() {
		Card c = this.card();
		if (c == null || c.button.isEmpty()) {
			return;
		}
		Tab t = this.tab();
		String what = t.id + "|" + c.id + "|" + (c.items.length == 0 ? "" : this.items.get(c.items[t.item[t.card]]).id);
		this.click();
		SmpQolNet.send(MSG, o -> {
			o.writeByte(1);
			o.writeInt(this.seq);
			o.writeUTF(what);
		});
		this.onClose();
	}

	@Override
	public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
		double x = e.x(), y = e.y();
		this.held = y >= this.top && y < this.top + this.cardsH() ? 1 : y >= this.rowY && y < this.rowY + ITEM_H ? 2 : 0;
		if (this.held != 0) {
			this.pressed(this.held == 1 ? this.cards : this.row, x);
			return true;                                        // what it was on is decided when it is let go: it may be a drag
		}
		for (int i = 0; i < this.tabs.size(); i++) {
			if (in(x, y, this.tabX(i), this.tabY(i) - 2, this.tabW(i), 24)) {
				this.chooseTab(i);
				return true;
			}
		}
		if (in(x, y, this.buttonX(), this.buttonY - 2, this.buttonW(), 26)) {
			this.go();
		} else if (in(x, y, GAP, this.buttonY - 2, 80, 26)) {
			this.click();
			this.onClose();
		}
		return true;
	}

	@Override
	public boolean mouseDragged(final MouseButtonEvent e, final double dx, final double dy) {
		if (this.held != 0) {
			this.moved(this.held == 1 ? this.cards : this.row, e.x());
		}
		return true;
	}

	@Override
	public boolean mouseReleased(final MouseButtonEvent e) {
		int was = this.held;
		this.held = 0;
		if (was != 0) {
			this.moved(was == 1 ? this.cards : this.row, e.x());
		}
		if (was == 0 || !this.released(was == 1 ? this.cards : this.row)) {
			return true;
		}
		boolean right = e.x() >= this.width - EDGE;
		if (right || e.x() < EDGE) {                            // the arrow at the edge: on by what the screen holds
			Slide s = was == 1 ? this.cards : this.row;
			int w = was == 1 ? this.cardW : ITEM_W;
			if (this.more(s, was == 1 ? this.wide() : this.card() == null ? 0 : this.card().items.length, w, right)) {
				this.click();
				s.wheel(right ? -1 : 1, Math.max(1, this.width / (w + GAP) - 1) * (w + GAP));
				return true;
			}
		}
		if (was == 1) {
			for (int i = 0; i < this.tab().cards.size(); i++) {
				if (in(e.x(), e.y(), this.cardX(i), this.cardY(i), this.cardW, this.cardH)) {
					this.choose(i);
				}
			}
		} else if (this.card() != null) {
			for (int i = 0; i < this.card().items.length; i++) {
				if (in(e.x(), e.y(), this.itemX(i), this.rowY, ITEM_W, ITEM_H)) {
					this.chooseItem(i);
				}
			}
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(final double x, final double y, final double sx, final double sy) {
		(y >= this.rowY ? this.row : this.cards).wheel(sy != 0 ? sy : -sx, 90);
		return true;
	}

	@Override
	public boolean keyPressed(final KeyEvent e) {
		int key = e.key();
		boolean shift = e.hasShiftDown();
		if (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT) {
			int way = key == InputConstants.KEY_RIGHT ? 1 : -1;
			if (shift) {
				this.chooseItem(this.tab().item[this.tab().card] + way);
			} else {
				this.choose(this.tab().card + way);
			}
			return true;
		}
		if (key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) {
			this.chooseItem(this.card() == null ? 0 : this.tab().item[this.tab().card] + (key == InputConstants.KEY_DOWN ? 1 : -1));
			return true;
		}
		if (key == InputConstants.KEY_TAB) {
			this.chooseTab((this.tab + (shift ? this.tabs.size() - 1 : 1)) % this.tabs.size());
			return true;
		}
		if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_SPACE) {
			this.go();
			return true;
		}
		return super.keyPressed(e);
	}

	// ------------------------------------------------------------------ drawing

	/** For the tests: what is on it and where, in GUI pixels. */
	static String drawn = "null";

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int pointerX, final int pointerY, final float partial) {
		double dt = this.frame(g);
		boolean finger = this.back != 0 && !SmpGamepad.inUse();   // (a finger points at nothing once it is lifted: no light stays where it was)
		int mouseX = finger ? -1000 : pointerX, mouseY = finger ? -1000 : pointerY;
		this.cut.clear();
		String lit = "";
		Card c = this.card();
		if (this.held == 0) {
			this.cards.step(dt, this.most(this.wide(), this.cardW));
			this.row.step(dt, c == null ? 0 : this.most(c.items.length, ITEM_W));
		} else {
			this.cards.x = clamp(this.cards.x, 0, this.most(this.wide(), this.cardW));
			this.row.x = clamp(this.row.x, 0, c == null ? 0 : this.most(c.items.length, ITEM_W));
		}
		for (int i = 0; i < this.tabs.size(); i++) {
			Tab t = this.tabs.get(i);
			int y = this.tabY(i), x = this.tabX(i), w = this.tabW(i), tone = tone(t);
			boolean on = i == this.tab, over = in(mouseX, mouseY, x, y - 2, w, 24);
			if (over && !on) {
				lit = t.id;
			}
			if (this.head(i)) {
				int hw = this.headW(i), hx = x - hw;
				g.fill(hx, y, x, y + 18, PANEL);
				SmpHudKit.drawGrid(g, hx + 4, y + 5, icon(t), (k, r, c2) -> tone);
				if (this.names) {
					SmpHudKit.text(g, this.groups[t.others ? 0 : 1], hx + 7 + icon(t)[0].length, y + 5, tone);
				}
			}
			g.fill(x, y, x + w, y + 18, on ? deep(tone) : PANEL);
			g.fill(x, y + 16, x + w, y + 18, on ? 0xFFFFFFFF : over ? SmpHudKit.IRON : deep(tone));
			SmpHudKit.text(g, t.label, x + this.pad, y + 5, on ? 0xFFFFFFFF : over ? SmpHudKit.TEXT : SmpHudKit.IRON);
		}
		int left = this.noteY < this.back % 10000 + 2 ? this.back / 10000 + 6 : GAP;            // (beside the phone's "back")
		String note = this.fit(this.tab().note, this.width - left - GAP);
		SmpHudKit.text(g, note, Math.max(left, (this.width - this.font.width(note)) / 2), this.noteY, this.tone());
		for (int i = 0; i < this.tab().cards.size(); i++) {
			int x = this.cardX(i);
			if (x < this.width && x + this.cardW > 0) {
				this.card(g, this.tab().cards.get(i), x, this.cardY(i), i == this.tab().card, in(mouseX, mouseY, x, this.cardY(i), this.cardW, this.cardH));
			}
		}
		for (int i = 0; c != null && i < c.items.length; i++) {
			int x = this.itemX(i);
			if (x < this.width && x + ITEM_W > 0) {
				this.item(g, this.items.get(c.items[i]), c.notes[i], x, i == this.tab().item[this.tab().card], in(mouseX, mouseY, x, this.rowY, ITEM_W, ITEM_H));
			}
		}
		for (int side = 0; side < 2; side++) {
			boolean right = side == 1;
			if (this.more(this.cards, this.wide(), this.cardW, right)) {
				this.more(g, right, this.top - 1, this.cardsH() + 2, this.tone(), in(mouseX, mouseY, right ? this.width - EDGE : 0, this.top, EDGE, this.cardsH()));
			}
			if (c != null && this.more(this.row, c.items.length, ITEM_W, right)) {
				this.more(g, right, this.rowY - 1, ITEM_H + 2, this.tone(), in(mouseX, mouseY, right ? this.width - EDGE : 0, this.rowY, EDGE, ITEM_H));
			}
		}
		boolean can = c != null && !c.button.isEmpty();
		this.button(g, can ? c.button : "", this.buttonX(), this.buttonY, this.buttonW(), can,
			in(mouseX, mouseY, this.buttonX(), this.buttonY - 2, this.buttonW(), 26), icon(this.tab()), this.tone());
		this.button(g, "Close", GAP, this.buttonY, 80, false, in(mouseX, mouseY, GAP, this.buttonY - 2, 80, 26));
		super.extractRenderState(g, pointerX, pointerY, partial);
		if (SmpCarDebug.HERE) {
			this.note(lit);
		}
	}

	private void card(final GuiGraphicsExtractor g, final Card c, final int x, final int y, final boolean on, final boolean over) {
		this.face(g, new Face(ROOT + c.picture, c.title, c.line, c.second, c.badge, c.live, c.locked, icon(this.tab()), this.tone()), x, y, this.cardW, this.picH, this.cardH - this.picH, on, over);
	}

	private void item(final GuiGraphicsExtractor g, final Item it, final String note, final int x, final boolean on, final boolean over) {
		int y = this.rowY;
		g.fill(x - 1, y - 1, x + ITEM_W + 1, y + ITEM_H + 1, on ? this.tone() : over ? deep(this.tone()) : 0xFF2A3136);
		g.fill(x, y, x + ITEM_W, y + ITEM_H, on ? 0xFF16201A : 0xFF101417);
		SmpHudKit.text(g, this.fit(it.label, ITEM_W - 8), x + 4, y + 3, SmpHudKit.TEXT);
		int nw = note.isEmpty() ? 0 : this.font.width(note) + 4;
		SmpHudKit.text(g, this.fit(it.line, ITEM_W - 8 - nw), x + 4, y + 13, SmpHudKit.IRON);
		if (nw > 0) {
			SmpHudKit.text(g, note, x + ITEM_W - nw, y + 13, SmpHudKit.GLOW);
		}
		if (it.bars[0] > 0) {                                   // speed, grip, acceleration: five steps each
			int w = (ITEM_W - 8 - 8) / 3;
			for (int b = 0; b < 3; b++) {
				for (int s = 0; s < 5; s++) {
					int bx = x + 4 + b * (w + 4) + s * w / 5;
					g.fill(bx, y + 26, bx + w / 5 - 1, y + 29, s < it.bars[b] ? b == 0 ? SmpHudKit.GLOW : b == 1 ? SmpHudKit.TEXT : SmpHudKit.EMBER : 0xFF2A3136);
				}
			}
		}
	}

	private void note(final String lit) {
		StringBuilder sb = new StringBuilder("{\"lit\":\"").append(lit).append("\",\"seq\":").append(this.seq).append(",\"tab\":\"").append(this.tab().id).append("\",\"card\":\"")
			.append(this.card() == null ? "" : this.card().id).append("\",\"item\":\"")
			.append(this.card() == null || this.card().items.length == 0 ? "" : this.items.get(this.card().items[this.tab().item[this.tab().card]]).id)
			.append("\",\"others\":").append(this.tab().others).append(",\"note\":\"").append(this.tab().note.replace("\"", "'")).append("\",\"button\":\"")
			.append(this.card() == null ? "" : this.card().button).append("\",\"cut\":\"").append(String.join("|", this.cut).replace("\"", "'")).append("\",\"more\":\"")
			.append(this.more(this.cards, this.wide(), this.cardW, false) ? "<" : "").append(this.more(this.cards, this.wide(), this.cardW, true) ? ">" : "")
			.append("\",\"size\":[").append(this.width).append(',').append(this.height).append("],\"lines\":").append(this.lines).append(",\"cardW\":").append(this.cardW).append(",\"tabs\":{");
		for (int i = 0; i < this.tabs.size(); i++) {
			sb.append(i == 0 ? "\"" : ",\"").append(this.tabs.get(i).id).append("\":[").append(this.tabX(i) + this.tabW(i) / 2).append(',').append(this.tabY(i) + 10).append(']');
		}
		sb.append("},\"cards\":{");
		for (int i = 0; i < this.tab().cards.size(); i++) {
			Card c = this.tab().cards.get(i);
			sb.append(i == 0 ? "\"" : ",\"").append(c.id).append("\":[").append(this.cardX(i) + this.cardW / 2).append(',').append(this.cardY(i) + this.picH / 2)
				.append(',').append(pictureState(ROOT + c.picture)).append(']');
		}
		sb.append("},\"items\":{");
		for (int i = 0; this.card() != null && i < this.card().items.length; i++) {
			sb.append(i == 0 ? "\"" : ",\"").append(this.items.get(this.card().items[i]).id).append("\":[").append(this.itemX(i) + ITEM_W / 2).append(',')
				.append(this.rowY + ITEM_H / 2).append(']');
		}
		drawn = sb.append("},\"go\":[").append(this.buttonX() + this.buttonW() / 2).append(',').append(this.buttonY + 10).append("],\"close\":[")
			.append(GAP + 40).append(',').append(this.buttonY + 10).append("]}").toString();
	}
}
