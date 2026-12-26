// SMP: the Friends page (Options › SMP Settings › Friends, the "…" menu on phones, the controller's quick menu).
// Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Ask someone (type a name, or pick from who is online: a controller can't type), answer requests, see where friends are,
 * end a friendship, and the three switches. Everything is a request to the server (smp-polish Friends), which answers with
 * a line and a new list; nothing changes here before it does.
 */
public final class SmpFriendsScreen extends Screen {
	private static final int GREY = SmpHudKit.IRON, ROW = 22;
	private final Screen parent;
	private EditBox name;
	private int page, built = -1, ticks, top, bottom;
	private boolean picking;
	private UUID sure;
	private long sureAt;

	private record Row(int kind, UUID id, String name, String note, int color, boolean dim) {}

	private static final int IN = 0, FRIEND = 1, OUT = 2, ONLINE = 3;
	private final List<Row> shown = new ArrayList<>();

	public SmpFriendsScreen(final Screen parent) {
		super(Component.literal("Friends"));
		this.parent = parent;
		SmpFriends.reply = "";
	}

	// rows are 310 wide at most, the screen's width on small GUIs (as in SmpHudScreen)
	private int rowW() {
		return Math.max(120, Math.min(310, this.width - 10));
	}

	private int sx(final int a) {
		return this.width / 2 - rowW() / 2 + a * rowW() / 310;
	}

	private int sw(final int a, final int w) {
		return sx(a + w) - sx(a);
	}

	private static String left(final int minutes) {
		return minutes >= 1440 ? minutes / 1440 + " d left" : minutes >= 60 ? minutes / 60 + " h left" : minutes + " min left";
	}

	private List<Row> rows() {
		List<Row> l = new ArrayList<>();
		if (this.picking) {
			for (PlayerInfo i : this.minecraft.getConnection() == null ? List.<PlayerInfo>of() : this.minecraft.getConnection().getOnlinePlayers()) {
				UUID id = i.getProfile().id();
				boolean known = this.minecraft.player != null && id.equals(this.minecraft.player.getUUID());
				for (SmpFriends.Friend f : SmpFriends.friends) {
					known |= f.id().equals(id);
				}
				for (SmpFriends.Request r : SmpFriends.outgoing) {
					known |= r.id().equals(id);
				}
				if (!known && i.getProfile().name().matches("[A-Za-z0-9_]{1,16}")) {
					l.add(new Row(ONLINE, id, i.getProfile().name(), "online", GREY, false));
				}
			}
			l.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
			return l;
		}
		for (SmpFriends.Request r : SmpFriends.incoming) {
			l.add(new Row(IN, r.id(), r.name(), "wants to be friends", SmpHudKit.EMBER, false));
		}
		for (SmpFriends.Friend f : SmpFriends.friends) {
			String where = f.here() ? f.afk() ? "here · afk" : "here" : f.where().isEmpty() ? "offline" : f.where();
			l.add(new Row(FRIEND, f.id(), f.name(), where + (f.fire() ? " · can fight" : ""), f.here() ? SmpHudKit.GLOW : GREY,
				!f.here() && f.where().isEmpty()));
		}
		for (SmpFriends.Request r : SmpFriends.outgoing) {
			l.add(new Row(OUT, r.id(), r.name(), "asked · " + left(r.minutes()), GREY, true));
		}
		return l;
	}

	@Override
	protected void init() {
		this.built = SmpFriends.listVersion;
		boolean on = SmpFriends.on();
		int y = Math.max(24, SmpTouch.underTextBar());
		if (this.name == null) {                                    // one box for the page's life: text and cursor survive a new list
			this.name = new EditBox(this.font, sx(0), y, sw(0, 150), 20, Component.literal("player name"));
			this.name.setMaxLength(16);
			this.name.setHint(Component.literal("player name"));
		}
		this.name.setX(sx(0));
		this.name.setY(y);
		this.name.setWidth(sw(0, 150));
		this.name.active = on;
		this.addRenderableWidget(this.name);
		Button add = this.addRenderableWidget(Button.builder(Component.literal("Ask"), b -> this.ask()).bounds(sx(154), y, sw(154, 46), 20).build());
		add.active = on;
		Button who = this.addRenderableWidget(Button.builder(Component.literal(this.picking ? "Back to the list" : "Who's online"), b -> {
			this.picking = !this.picking;
			this.page = 0;
			this.rebuildWidgets();
		}).bounds(sx(204), y, sw(204, 106), 20).build());
		who.active = on;
		y += ROW;
		this.toggle(0, y, SmpFriends.HIDE, "Hide me", false, "Friends don't see you on their maps. You still see them");
		this.toggle(104, y, SmpFriends.FIRE, "Friendly fire", false, "Friends can only hurt each other when both switched this on");
		this.toggle(208, y, SmpFriends.QUIET, "Join pings", true, "A soft sound and a line when a friend joins");
		y += ROW + 14;                                               // (the reply line sits between)
		this.top = y;
		this.bottom = this.height - 28;
		List<Row> all = rows();
		int per = Math.max(1, (this.bottom - y) / ROW), pages = Math.max(1, (all.size() + per - 1) / per);
		this.page = Math.max(0, Math.min(this.page, pages - 1));
		this.shown.clear();
		for (int i = this.page * per; i < Math.min(all.size(), (this.page + 1) * per); i++) {
			Row r = all.get(i);
			this.shown.add(r);
			switch (r.kind) {
				case IN -> {
					this.act(210, 54, y, "Accept", SmpFriends.ACCEPT, r.id);
					this.act(268, 42, y, "Deny", SmpFriends.DENY, r.id);
				}
				case OUT -> this.act(248, 62, y, "Take back", SmpFriends.WITHDRAW, r.id);
				case ONLINE -> this.addRenderableWidget(Button.builder(Component.literal("Ask"), b -> SmpFriends.ask(r.name))
					.bounds(sx(248), y, sw(248, 62), 20).build());
				default -> {
					boolean asked = r.id.equals(this.sure);
					this.addRenderableWidget(Button.builder(Component.literal(asked ? "Sure?" : "Remove"), b -> {
						if (r.id.equals(this.sure)) {
							SmpFriends.act(SmpFriends.END, r.id);
							this.sure = null;
						} else {
							this.sure = r.id;
							this.sureAt = System.currentTimeMillis();
						}
						this.rebuildWidgets();
					}).bounds(sx(248), y, sw(248, 62), 20).build());
				}
			}
			y += ROW;
		}
		int b0 = this.height - 24;
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("‹"), b -> this.turn(pages - 1, pages)).bounds(sx(0), b0, sw(0, 28), 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("›"), b -> this.turn(1, pages)).bounds(sx(282), b0, sw(282, 28), 20).build());
		}
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(sx(55), b0, sw(55, 200), 20).build());
	}

	private void turn(final int by, final int pages) {
		this.page = (this.page + by) % pages;
		this.rebuildWidgets();
	}

	private void act(final int x, final int w, final int y, final String label, final int op, final UUID who) {
		this.addRenderableWidget(Button.builder(Component.literal(label), b -> SmpFriends.act(op, who)).bounds(sx(x), y, sw(x, w), 20).build());
	}

	/** {@code inverted}: the button says ON while the server's switch is off ("no join pings"). */
	private void toggle(final int x, final int y, final int which, final String label, final boolean inverted, final String tip) {
		boolean on = SmpFriends.switched(which) != inverted;
		Button b = Button.builder(Component.literal(label + ": " + (on ? "ON" : "OFF")), v -> SmpFriends.flip(which, on == inverted))
			.tooltip(Tooltip.create(Component.literal(tip))).bounds(sx(x), y, sw(x, 102), 20).build();
		b.active = SmpFriends.on() && SmpFriends.listed;
		this.addRenderableWidget(b);
	}

	private void ask() {
		String n = this.name.getValue().trim();
		if (!n.isEmpty()) {
			SmpFriends.ask(n);
			this.name.setValue("");
		}
	}

	@Override
	public boolean keyPressed(final KeyEvent event) {
		if (event.isConfirmation() && this.name != null && this.name.isFocused()) {
			this.ask();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public void tick() {
		super.tick();
		if (this.ticks++ % 40 == 0) {
			SmpFriends.open();                                      // "the page is open": the server keeps the list coming
		}
		boolean late = this.sure != null && System.currentTimeMillis() - this.sureAt > 4000;
		if (late) {
			this.sure = null;
		}
		if (late || this.built != SmpFriends.listVersion || this.picking && this.ticks % 40 == 0) {
			this.rebuildWidgets();
		}
	}

	@Override
	protected void rebuildWidgets() {
		boolean typing = this.name != null && this.name.isFocused();   // (super clears the focus before init)
		super.rebuildWidgets();
		if (typing) {
			this.setFocused(this.name);
		}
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
		g.centeredText(this.font, this.title, this.width / 2, 9, -1);
		String line = !SmpFriends.on() ? "friends work in the season worlds"
			: System.currentTimeMillis() - SmpFriends.replyAt < 6000 && !SmpFriends.reply.isEmpty() ? SmpFriends.reply
			: this.picking ? "who do you want to ask?" : "or sneak + right-click someone, empty-handed";
		g.centeredText(this.font, SmpHudKit.fit(this.font, line, this.width - 8), this.width / 2, this.top - 11, SmpHudKit.TEXT);
		int y = this.top;
		for (Row r : this.shown) {
			SmpFriends.face(g, r.id, sx(0) + 2, y + 4, 12, r.dim);
			int right = r.kind == IN ? 206 : 244, x = sx(0) + 19, room = sx(right) - x;
			String n = SmpHudKit.fit(this.font, r.name, room);
			g.text(this.font, n, x, y + 6, r.dim ? GREY : SmpHudKit.TEXT);
			int used = this.font.width(n) + 6;
			if (room - used > 30) {
				g.text(this.font, SmpHudKit.fit(this.font, r.note, room - used), x + used, y + 6, r.color);
			}
			y += ROW;
		}
		if (this.shown.isEmpty() && SmpFriends.on()) {
			g.centeredText(this.font, this.picking ? "nobody else is online" : SmpFriends.listed ? "no friends yet" : "…", this.width / 2, this.top + 14, GREY);
		}
	}
}
