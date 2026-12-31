// SMP: a TV's page: paste a link, what is on, what is next, who chooses. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Everything here is a wish to the server (smp-polish TvNet), which answers with a line and the TV's new state. */
final class SmpTvScreen extends Screen {
	private static final int ROW = 22, CARD = 40;
	private final int number;
	private EditBox link;
	private int built = -1, ticks, page, cardTop, listTop, whyTop = -1;
	private long sureAt;
	private int sure;                               // the button that waits for a second press
	private final List<SmpTvNet.Line> shown = new ArrayList<>();
	/** What the film's row and the list stood for when they were built last, and since when. */
	private String film, lines;
	private long filmAt, linesAt, touchedAt;
	private static final int STEADY = 500, EXPLAINED = 4000;

	SmpTvScreen(final int number) {
		super(Component.literal("TV"));
		this.number = number;
		SmpTvNet.pressed();
	}

	private SmpTvNet.Tv tv() {
		return SmpTvNet.tvs.get(this.number);
	}

	private SmpTvNet.Page news() {
		return SmpTvNet.page != null && SmpTvNet.page.tv == this.number ? SmpTvNet.page : null;
	}

	static String time(final long ms) {
		long s = ms / 1000;
		String t = (s % 60 < 10 ? ":0" : ":") + s % 60;
		return s >= 3600 ? s / 3600 + (s / 60 % 60 < 10 ? ":0" : ":") + s / 60 % 60 + t : s / 60 + t;
	}

	// rows are 310 wide at most, the screen's width on small GUIs (as in SmpFriendsScreen)
	private int rowW() {
		return Math.max(120, Math.min(310, this.width - 10));
	}

	private int sx(final int a) {
		return this.width / 2 - rowW() / 2 + a * rowW() / 310;
	}

	private Button button(final String label, final String tip, final int x, final int w, final int y, final Runnable does) {
		Button b = this.addRenderableWidget(Button.builder(Component.literal(label), v -> {
			SmpTvNet.pressed();
			does.run();
		}).bounds(sx(x), y, sx(x + w) - sx(x), 20).build());
		if (tip != null) {
			b.setTooltip(Tooltip.create(Component.literal(tip)));
		}
		return b;
	}

	/** A press in the first half second after its row came to mean something else was meant for what stood there before (another film, somebody
	 *  else's line): it does nothing. */
	private Runnable steady(final boolean list, final Runnable does) {
		return () -> {
			if (System.currentTimeMillis() - (list ? this.linesAt : this.filmAt) > STEADY) {
				does.run();
			}
		};
	}

	/** Asks once more before it does it. */
	private void twice(final int which, final Runnable does) {
		if (this.sure == which && System.currentTimeMillis() - this.sureAt < 4000) {
			this.sure = 0;
			does.run();
		} else {
			this.sure = which;
			this.sureAt = System.currentTimeMillis();
		}
		this.rebuildWidgets();
	}

	@Override
	protected void init() {
		this.built = SmpTvNet.pageVersion;
		SmpTvNet.Tv t = tv();
		if (t == null) {
			return;
		}
		this.whyTop = -1;
		SmpTvNet.Page p = news();
		int y = Math.max(22, SmpTouch.underTextBar());
		if (this.link == null) {                                   // one box for the page's life: text and cursor survive news
			this.link = new EditBox(this.font, sx(0), y, 10, 20, Component.literal("YouTube link"));
			this.link.setMaxLength(300);
			this.link.setHint(Component.literal("paste a YouTube link"));
			this.setInitialFocus(this.link);
		}
		this.link.setX(sx(0));
		this.link.setY(y);
		this.link.setWidth(sx(232) - sx(0));
		this.link.active = t.power && t.choose;
		this.addRenderableWidget(this.link);
		this.button(t.entry == 0 ? "Play" : "Add", "Plays now, or waits in the list", 236, 74, y, this::add).active = t.power && t.choose;
		y += ROW + 11;                                              // (the reply line sits between)
		this.cardTop = y;
		y += CARD;
		// the film's row has its place without a film too: the rows under it never move (12-30: "Votes" was pressed as a film started, "Skip" came under it)
		boolean stuck = SmpTvNet.playing == t && SmpTvNet.cant;      // (no picture here: the way to it instead of the jumps)
		boolean stands = SmpTvNet.playing == t && SmpTvNet.stands();
		boolean mine = t.yours || this.minecraft.player != null && t.by.equals(this.minecraft.player.getGameProfile().name());
		boolean noSkip = t.noVotes && !mine;                         // (no dead button: a line below says who can)
		String means = t.entry == 0 ? "" : t.entry + " " + stuck + stands + mine + noSkip + (stuck && SmpTvNet.gaveUp());
		if (!means.equals(this.film)) {
			this.filmAt = this.film == null ? 0 : System.currentTimeMillis();
			this.film = means;
		}
		if (t.entry != 0) {
			this.button(t.playing || t.waits ? "Pause" : "Play", "For everybody at this TV", 0, 46, y, () -> SmpTvNet.act(t, t.playing || t.waits ? SmpTvNet.PAUSE : SmpTvNet.PLAY, 0)).active = t.choose;
			if (stuck) {
				this.button("On YouTube", "Opens this video on YouTube's own site", 48, 78, y, this.steady(false, () -> SmpTvSettings.open(SmpTvNet.link(t))));
			} else if (stands) {
				this.button("Try again", "Asks YouTube for it once more, only for you", 48, 78, y, this.steady(false, SmpTvNet::again));
			} else {
				this.button("-15 s", null, 48, 38, y, this.steady(false, () -> SmpTvNet.act(t, SmpTvNet.SEEK, (int) Math.max(0, t.position() - 15_000)))).active = t.choose;
				this.button("+15 s", null, 88, 38, y, this.steady(false, () -> SmpTvNet.act(t, SmpTvNet.SEEK, (int) (t.position() + 15_000)))).active = t.choose;
			}
			if (!noSkip) {
				this.button(mine ? "Skip" : "Vote skip " + t.votes + "/" + t.needed, mine ? "The next one" : "Enough of those watching, and the next one comes",
					128, 84, y, this.steady(false, () -> SmpTvNet.act(t, mine ? SmpTvNet.SKIP : SmpTvNet.VOTE, t.entry)));   // (the film it is meant for)
			}
			int fx = noSkip ? 128 : 214, fw = 310 - fx;
			String key = SmpHud.keyName(SmpTv.keyFull);
			if (stuck && SmpTvNet.gaveUp()) {
				this.button("Try again", "Asks YouTube for it once more, only for you", fx, fw, y, this.steady(false, SmpTvNet::again));
			} else {
				Button f = this.button("Full screen", SmpFullscreen.touchOnly() ? null : "Or press " + key + " near the TV", fx, fw, y, this.steady(false, SmpTv::openFull));
				f.active = SmpTvNet.playing == t;
			}
			if (noSkip) {
				this.whyTop = y + ROW;
			}
		}
		y += ROW + (t.noVotes && !t.yours ? 13 : 0);
		if (t.yours) {
			String[] who = {"Friends", "Only me", "Anyone"};
			int now = p == null ? 0 : Math.min(2, p.who);
			this.button("Who picks: " + who[now], "Who may put videos on here. Your friends: Options, SMP Settings, Friends", 0, 104, y,
				() -> SmpTvNet.act(t, SmpTvNet.WHO, (now + 1) % 3)).active = p != null;
			this.button("Lock: " + (t.locked ? "ON" : "OFF"), "While it is on, only you change anything", 106, 56, y, () -> SmpTvNet.act(t, SmpTvNet.LOCK, t.locked ? 0 : 1));
			this.button("Votes: " + (t.noVotes ? "OFF" : "ON"), "Viewers may vote to skip a video. Off: only you, and whoever put it on", 164, 64, y,
				() -> SmpTvNet.act(t, SmpTvNet.VOTING, t.noVotes ? 1 : 0));
			this.button(this.sure == 1 ? "Sure?" : "Take it down", "The whole TV goes back into your inventory, as big as it is", 230, 80, y,
				() -> this.twice(1, () -> { SmpTvNet.act(t, SmpTvNet.DOWN, 0); this.onClose(); }));
			y += ROW;
		}
		int half = p != null && !p.next.isEmpty() ? 126 : 0;
		if (half > 0) {
			this.button(this.sure == 2 ? "Sure? It costs that" : "Make it bigger", p.next + " blocks for " + p.price, 0, 126, y,
				() -> this.twice(2, () -> SmpTvNet.act(t, SmpTvNet.UPGRADE, t.tier)));
			half = 128;
		}
		this.addRenderableWidget(new SmpTvSettings.Volume(sx(half), y, sx(310) - sx(half)));
		y += ROW + 11;
		this.listTop = y;
		List<SmpTvNet.Line> all = p == null ? List.of() : p.list;
		int per = Math.max(1, (this.height - 28 - y) / ROW), pages = Math.max(1, (all.size() + per - 1) / per);
		this.page = Math.max(0, Math.min(this.page, pages - 1));
		this.shown.clear();
		String order = String.valueOf(all.stream().map(SmpTvNet.Line::n).toList());
		if (!order.equals(this.lines)) {
			this.linesAt = this.lines == null ? 0 : System.currentTimeMillis();
			this.lines = order;
		}
		for (int i = this.page * per; i < Math.min(all.size(), (this.page + 1) * per); i++) {
			SmpTvNet.Line l = all.get(i);
			this.shown.add(l);
			if (l.yours() || t.yours) {
				this.button("✕", "Off the list", 290, 20, y, this.steady(true, () -> SmpTvNet.act(t, SmpTvNet.REMOVE, l.n())));
			}
			y += ROW;
		}
		int b0 = this.height - 24;
		if (pages > 1) {
			this.button("‹", null, 0, 28, b0, () -> { this.page = (this.page + pages - 1) % pages; this.rebuildWidgets(); });
			this.button("›", null, 282, 28, b0, () -> { this.page = (this.page + 1) % pages; this.rebuildWidgets(); });
		}
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(sx(55), b0, sx(230) - sx(55), 20).build());
		this.button("?", "How a TV works", 232, 23, b0, () -> SmpTvNet.act(t, SmpTvNet.HOW, 0));
	}

	private void add() {
		SmpTvNet.Tv t = tv();
		if (t != null) {
			SmpTvNet.add(t, this.link.getValue().trim());
			this.link.setValue("");
		}
	}

	@Override
	public boolean keyPressed(final KeyEvent e) {
		if (e.isConfirmation() && this.link != null && this.link.isFocused()) {
			SmpTvNet.pressed();
			this.add();
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
		this.touchedAt = System.currentTimeMillis();
		if (super.mouseClicked(e, doubleClick)) {
			return true;
		}
		SmpTvNet.Tv t = tv();
		int x0 = sx(70), x1 = sx(310), y = this.cardTop + 30;
		if (t != null && t.choose && t.entry != 0 && t.length > 0 && e.x() >= x0 && e.x() <= x1 && e.y() >= y - 4 && e.y() <= y + 8) {
			this.steady(false, () -> SmpTvNet.act(t, SmpTvNet.SEEK, (int) (t.length * (e.x() - x0) / (x1 - x0)))).run();
			return true;
		}
		return false;
	}

	@Override
	public void tick() {
		super.tick();
		SmpTvNet.Tv t = tv();
		if (t == null) {                                            // it was taken down, or we are far away
			this.onClose();
			return;
		}
		if (this.ticks++ % 40 == 0) {
			SmpTvNet.act(t, SmpTvNet.PAGE, 0);                      // "the page is open": the server keeps the list coming
		}
		if (this.sure != 0 && System.currentTimeMillis() - this.sureAt > 4000) {
			this.sure = 0;
			this.rebuildWidgets();
		} else if (this.built != SmpTvNet.pageVersion) {
			this.rebuildWidgets();
		}
	}

	@Override
	protected void rebuildWidgets() {
		boolean typing = this.link != null && this.link.isFocused();   // (super clears the focus before init)
		super.rebuildWidgets();
		if (typing) {
			this.setFocused(this.link);
		}
		SmpHud.unfocusLater(this);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		g.fill(0, 0, this.width, this.height, 0xB0050607);
		// a finger leaves no cursor behind: a button's explanation goes after a while, it would lie over the row below until the next touch
		boolean gone = SmpFullscreen.touchOnly() && System.currentTimeMillis() - this.touchedAt > EXPLAINED;
		super.extractRenderState(g, gone ? -1 : mouseX, gone ? -1 : mouseY, a);
		SmpTvNet.Tv t = tv();
		if (t == null) {
			return;
		}
		SmpTvNet.Page p = news();
		int mid = this.width / 2, w = rowW();
		g.centeredText(this.font, SmpHudKit.fit(this.font, p == null || t.yours ? "TV" : p.owner + "'s TV", w), mid, 8, -1);
		String line = System.currentTimeMillis() - SmpTvNet.replyAt < 8000 && !SmpTvNet.reply.isEmpty() ? SmpTvNet.reply
			: !t.power ? "no power: a lever beside it, switched on, or TV cable to one" : t.choose ? "everybody here watches the same moment"
			: t.locked ? "the list is locked by its builder" : p == null ? "" : "only " + p.owner + " and their friends put videos on here";
		g.centeredText(this.font, SmpHudKit.fit(this.font, line, this.width - 8), mid, this.cardTop - 10, SmpHudKit.TEXT);
		int x = sx(0), y = this.cardTop;
		if (t.entry == 0) {
			g.centeredText(this.font, "nothing on", mid, y + 14 + ROW / 2, SmpHudKit.IRON);
		} else {
			SmpTvPoster.Poster s = SmpTvNet.consent == 1 ? SmpTvPoster.get(t.video) : null;
			g.fill(x, y, x + 64, y + 36, 0xFF101A15);
			if (s != null) {
				g.blit(RenderPipelines.GUI_TEXTURED, s.id(), x, y, 0f, 0f, 64, 36, 64, 36);
			}
			int tx = sx(70), room = sx(310) - tx;
			g.text(this.font, SmpHudKit.fit(this.font, t.title, room), tx, y + 1, SmpHudKit.TEXT);
			String why = SmpTvNet.playing == t ? SmpTvNet.whyOnPage() : SmpTvNet.consent != 1 ? "videos are off for you: Options, SMP Settings, TVs" : "";
			g.text(this.font, SmpHudKit.fit(this.font, why.isEmpty() ? (t.channel.isEmpty() ? "" : t.channel + " · ") + "from " + t.by : why, room), tx, y + 12,
				why.isEmpty() ? SmpHudKit.IRON : SmpHudKit.EMBER);
			String clock = (t.playing ? "" : t.waits ? "waiting · " : "paused · ") + time(t.position()) + (t.length > 0 ? " / " + time(t.length) : "");
			g.text(this.font, clock, tx, y + 21, SmpHudKit.IRON);
			g.fill(tx, y + 32, tx + room, y + 35, 0xFF26312B);
			if (t.length > 0) {
				g.fill(tx, y + 32, tx + (int) (room * Math.min(1, t.position() / (double) t.length)), y + 35, SmpHudKit.GLOW);
			}
		}
		if (this.whyTop >= 0) {
			g.centeredText(this.font, SmpHudKit.fit(this.font, "only " + (p == null ? "its builder" : p.owner) + " or whoever put it on can skip", w), mid, this.whyTop + 1, SmpHudKit.IRON);
		}
		y = this.listTop;
		if (p != null && !p.next.isEmpty()) {
			g.text(this.font, SmpHudKit.fit(this.font, p.next + ": " + p.price, w), x, y - 10, SmpHudKit.IRON);
		} else if (!this.shown.isEmpty()) {
			g.text(this.font, "next", x, y - 10, SmpHudKit.IRON);
		}
		for (SmpTvNet.Line l : this.shown) {
			int right = l.yours() || t.yours ? 286 : 310, end = sx(right);
			String by = l.by();
			int bw = Math.min(80, this.font.width(by));
			g.text(this.font, SmpHudKit.fit(this.font, l.title(), end - x - bw - 10), x, y + 6, SmpHudKit.TEXT);
			g.text(this.font, SmpHudKit.fit(this.font, by, bw), end - bw, y + 6, SmpHudKit.IRON);
			y += ROW;
		}
	}
}
