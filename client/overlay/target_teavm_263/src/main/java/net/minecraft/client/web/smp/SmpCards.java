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
 * Tabs on top, under them a row of cards (picture, name, two lines, a badge), under that the chosen card's own row (cars with their bars),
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
		String id, label;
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
	private int tab;
	private final Slide cards = new Slide(), row = new Slide();
	/** A press: which row it is on (0 none, 1 cards, 2 items). */
	private int held;

	// geometry, from layout()
	private int tabY, top, cardW, cardH, picH, rowY, buttonY;

	private SmpCards(final Component title, final int seq, final List<Item> items, final List<Tab> tabs, final int tab) {
		super(title);
		this.seq = seq;
		this.items = items;
		this.tabs = tabs;
		this.tab = tab;
	}

	// ------------------------------------------------------------------ the wire

	static void reset() {
		said = false;
	}

	/** FEATURES arrived: this client can draw them, once a connection. */
	static void features() {
		if (SmpQolNet.has(SmpQolNet.F_CARDS) && !said) {
			said = SmpQolNet.send(MSG, o -> o.writeByte(0));
		}
	}

	static void received(final DataInputStream in) throws IOException {
		if (in.readByte() != 1) {
			return;
		}
		int seq = in.readInt();
		String title = in.readUTF();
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
			Minecraft.getInstance().gui.setScreen(new SmpCards(Component.literal(title), seq, items, tabs, Math.max(0, Math.min(tab, tabs.size() - 1))));
		}
	}

	@Override
	public void removed() {
		drawn = "null";
		super.removed();
	}

	// ------------------------------------------------------------------ where things are

	/** The phone's "back" button lies on top of the screen: the cards begin under it, and the tabs too where they would reach it. */
	@Override
	void layout() {
		int right = this.back / 10000, bottom = this.back % 10000;
		this.tabY = 10;
		if (this.tabX(0) < right + 4 && this.tabY - 2 < bottom) {
			this.tabY = bottom + 6;
		}
		this.top = Math.max(this.tabY + 24, bottom + 4);
		this.buttonY = this.height - 28;
		this.rowY = this.buttonY - 8 - ITEM_H;
		int text = textH(true);
		this.picH = Math.max(40, Math.min(135, Math.min(this.rowY - 8 - this.top - text, (int) (this.width * 0.62) * H / W)));
		this.cardW = this.picH * W / H;
		this.cardH = this.picH + text;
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

	private int left(final int n, final int w) {
		return Math.max(GAP, (this.width - n * (w + GAP) + GAP) / 2);
	}

	private int cardX(final int i) {
		return left(this.tab().cards.size(), this.cardW) + i * (this.cardW + GAP) - (int) Math.round(this.cards.x);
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
		this.cards.want = GAP + t.card * (this.cardW + GAP) + this.cardW / 2.0 - this.width / 2.0;
		this.row.want = GAP + t.item[t.card] * (ITEM_W + GAP) + ITEM_W / 2.0 - this.width / 2.0;
		if (now) {
			this.cards.x = clamp(this.cards.want, 0, most(t.cards.size(), this.cardW));
			this.row.x = clamp(this.row.want, 0, most(c.items.length, ITEM_W));
			this.cards.want = this.row.want = Double.NaN;
		}
	}

	private int tabW(final int i) {
		return this.font.width(this.tabs.get(i).label) + 20;
	}

	private int tabX(final int i) {
		int all = -4;
		for (int k = 0; k < this.tabs.size(); k++) {
			all += this.tabW(k) + 4;
		}
		int x = (this.width - all) / 2;
		for (int k = 0; k < i; k++) {
			x += this.tabW(k) + 4;
		}
		return x;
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
			add(out, this.cardX(i) + this.cardW / 2, this.top + this.picH / 2);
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

	/** For LB / RB: the tabs' middles. */
	public int[] tabCenters() {
		int[] out = new int[this.tabs.size() * 2];
		for (int i = 0; i < this.tabs.size(); i++) {
			out[2 * i] = this.tabX(i) + this.tabW(i) / 2;
			out[2 * i + 1] = this.tabY + 10;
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
		this.held = y >= this.top && y < this.top + this.cardH ? 1 : y >= this.rowY && y < this.rowY + ITEM_H ? 2 : 0;
		if (this.held != 0) {
			this.pressed(this.held == 1 ? this.cards : this.row, x);
			return true;                                        // what it was on is decided when it is let go: it may be a drag
		}
		for (int i = 0; i < this.tabs.size(); i++) {
			if (in(x, y, this.tabX(i), this.tabY - 2, this.tabW(i), 24)) {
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
		if (was == 1) {
			for (int i = 0; i < this.tab().cards.size(); i++) {
				if (in(e.x(), e.y(), this.cardX(i), this.top, this.cardW, this.cardH)) {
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
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float partial) {
		double dt = this.frame(g);
		Card c = this.card();
		if (this.held == 0) {
			this.cards.step(dt, this.most(this.tab().cards.size(), this.cardW));
			this.row.step(dt, c == null ? 0 : this.most(c.items.length, ITEM_W));
		} else {
			this.cards.x = clamp(this.cards.x, 0, this.most(this.tab().cards.size(), this.cardW));
			this.row.x = clamp(this.row.x, 0, c == null ? 0 : this.most(c.items.length, ITEM_W));
		}
		for (int i = 0; i < this.tabs.size(); i++) {
			int x = this.tabX(i), w = this.tabW(i);
			boolean on = i == this.tab, over = in(mouseX, mouseY, x, this.tabY - 2, w, 24);
			g.fill(x, this.tabY, x + w, this.tabY + 18, on ? PANEL_ON : PANEL);
			g.fill(x, this.tabY + 16, x + w, this.tabY + 18, on ? SmpHudKit.GLOW : over ? SmpHudKit.DOOM : 0);
			SmpHudKit.text(g, this.tabs.get(i).label, x + 10, this.tabY + 4, on || over ? SmpHudKit.TEXT : SmpHudKit.IRON);
		}
		for (int i = 0; i < this.tab().cards.size(); i++) {
			int x = this.cardX(i);
			if (x < this.width && x + this.cardW > 0) {
				this.card(g, this.tab().cards.get(i), x, i == this.tab().card, in(mouseX, mouseY, x, this.top, this.cardW, this.cardH));
			}
		}
		for (int i = 0; c != null && i < c.items.length; i++) {
			int x = this.itemX(i);
			if (x < this.width && x + ITEM_W > 0) {
				this.item(g, this.items.get(c.items[i]), c.notes[i], x, i == this.tab().item[this.tab().card], in(mouseX, mouseY, x, this.rowY, ITEM_W, ITEM_H));
			}
		}
		boolean can = c != null && !c.button.isEmpty();
		this.button(g, can ? c.button : "", this.buttonX(), this.buttonY, this.buttonW(), can, in(mouseX, mouseY, this.buttonX(), this.buttonY - 2, this.buttonW(), 26));
		this.button(g, "Close", GAP, this.buttonY, 80, false, in(mouseX, mouseY, GAP, this.buttonY - 2, 80, 26));
		super.extractRenderState(g, mouseX, mouseY, partial);
		if (SmpCarDebug.HERE) {
			this.note();
		}
	}

	private void card(final GuiGraphicsExtractor g, final Card c, final int x, final boolean on, final boolean over) {
		this.face(g, new Face(ROOT + c.picture, c.title, c.line, c.second, c.badge, c.live, c.locked), x, this.top, this.cardW, this.picH, this.cardH - this.picH, on, over);
	}

	private void item(final GuiGraphicsExtractor g, final Item it, final String note, final int x, final boolean on, final boolean over) {
		int y = this.rowY;
		g.fill(x - 1, y - 1, x + ITEM_W + 1, y + ITEM_H + 1, on ? SmpHudKit.GLOW : over ? SmpHudKit.DOOM : 0xFF2A3136);
		g.fill(x, y, x + ITEM_W, y + ITEM_H, on ? 0xFF16201A : 0xFF101417);
		SmpHudKit.text(g, SmpHudKit.fit(this.font, it.label, ITEM_W - 8), x + 4, y + 3, SmpHudKit.TEXT);
		int nw = note.isEmpty() ? 0 : this.font.width(note) + 4;
		SmpHudKit.text(g, SmpHudKit.fit(this.font, it.line, ITEM_W - 8 - nw), x + 4, y + 13, SmpHudKit.IRON);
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

	private void note() {
		StringBuilder sb = new StringBuilder("{\"seq\":").append(this.seq).append(",\"tab\":\"").append(this.tab().id).append("\",\"card\":\"")
			.append(this.card() == null ? "" : this.card().id).append("\",\"item\":\"")
			.append(this.card() == null || this.card().items.length == 0 ? "" : this.items.get(this.card().items[this.tab().item[this.tab().card]]).id)
			.append("\",\"size\":[").append(this.width).append(',').append(this.height).append("],\"cardW\":").append(this.cardW).append(",\"tabs\":{");
		for (int i = 0; i < this.tabs.size(); i++) {
			sb.append(i == 0 ? "\"" : ",\"").append(this.tabs.get(i).id).append("\":[").append(this.tabX(i) + this.tabW(i) / 2).append(',').append(this.tabY + 10).append(']');
		}
		sb.append("},\"cards\":{");
		for (int i = 0; i < this.tab().cards.size(); i++) {
			Card c = this.tab().cards.get(i);
			sb.append(i == 0 ? "\"" : ",\"").append(c.id).append("\":[").append(this.cardX(i) + this.cardW / 2).append(',').append(this.top + this.picH / 2)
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
