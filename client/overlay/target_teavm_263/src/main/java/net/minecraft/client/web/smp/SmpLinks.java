// SMP: the pause menu's Server Links page as picture cards (owner 2026-12-29). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.dialog.ServerLinksDialogScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.server.ServerLinks;
import org.teavm.jso.JSBody;

/**
 * Every link the server sent, in its order, as a card on a page that scrolls. Vanilla's own page stays behind it: a card does exactly what
 * that page's button does (its runAction with the same click event: "Open link?", then this tab or a new one), closing too, and when
 * anything here fails, that page is shown instead. The packet has only a name and an address; the line, the picture and who is there now
 * come from the server on the side (smp:qol 23, LinkCards): asked for when we join and each time the page opens. A link without them is a
 * card with its name.
 * <p>
 * Keys as on any menu: Tab or the arrows choose, Enter opens; a controller's d-pad and A press just those.
 */
public final class SmpLinks extends SmpCardScreen {
	private static final int MSG = 23;

	private record Info(String title, String line, String picture, String badge) {
	}

	private record Link(URI url, String label) {
	}

	private static final Map<String, Info> known = new HashMap<>();
	/** It failed once on this page load: vanilla's list from then on. */
	private static boolean broken;

	private final ServerLinksDialogScreen vanilla;
	private final List<Link> links;
	private final Slide page = new Slide();
	/** The card the keys are on (-1: none yet), and whether they were used last (then the mouse's place doesn't count). */
	private int at = -1;
	private boolean keys;
	private int mx = Integer.MIN_VALUE, my;
	private boolean held;

	// geometry, from layout()
	private int top, bottom, cols, cardW, picH, cardH, left;

	private SmpLinks(final ServerLinksDialogScreen vanilla, final List<Link> links) {
		super(vanilla.getTitle());
		this.vanilla = vanilla;
		this.links = links;
	}

	/** In place of vanilla's page (SmpLock.filter); that page itself when there is nothing to show or something is wrong. */
	static Screen instead(final ServerLinksDialogScreen vanilla) {
		if (broken) {
			return vanilla;
		}
		try {
			if (fails("open")) {
				throw new IllegalStateException("asked to by a test");
			}
			List<Link> links = new ArrayList<>();
			for (ServerLinks.Entry e : Minecraft.getInstance().player.connection.serverLinks().entries()) {
				links.add(new Link(e.link(), e.displayName().getString()));
			}
			if (links.isEmpty()) {
				return vanilla;
			}
			ask();
			return new SmpLinks(vanilla, links);
		} catch (Throwable t) {
			return failed(vanilla, t);
		}
	}

	private static Screen failed(final Screen vanilla, final Throwable t) {
		broken = true;
		System.out.println("[smp] links page: " + t + "; the plain list instead");
		return vanilla;
	}

	/** Tests, on a page from this machine: window.__smpLinksFail = "open" or "draw". */
	private static boolean fails(final String where) {
		return SmpCarDebug.HERE && where.equals(failHere());
	}

	@JSBody(script = "return '' + window.__smpLinksFail;")
	private static native String failHere();

	// ------------------------------------------------------------------ the wire

	static void reset() {
		known.clear();
	}

	/** FEATURES arrived: so the first time the page opens it is all there. */
	static void features() {
		if (known.isEmpty()) {
			ask();
		}
	}

	private static void ask() {
		if (SmpQolNet.has(SmpQolNet.F_LINKS)) {
			SmpQolNet.send(MSG, o -> {
			});
		}
	}

	static void received(final DataInputStream in) throws IOException {
		Map<String, Info> now = new HashMap<>();
		for (int n = in.readShort(); n > 0; n--) {
			now.put(in.readUTF(), new Info(in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF()));
		}
		known.clear();
		known.putAll(now);
	}

	/** The card of a link. From an older server, or before the answer: its name, and what stands in brackets behind it as the line. */
	private static Face face(final Link l) {
		Info i = known.get(l.url.toString());
		if (i != null) {
			return new Face(i.picture, i.title.isEmpty() ? l.label : i.title, i.line, "", i.badge, true, false);
		}
		int b = l.label.endsWith(")") ? l.label.lastIndexOf(" (") : -1;
		return new Face("", b > 0 ? l.label.substring(0, b) : l.label, b > 0 ? l.label.substring(b + 2, l.label.length() - 1) : "", "", "", false, false);
	}

	// ------------------------------------------------------------------ where things are

	@Override
	void layout() {
		int under = this.back % 10000;
		this.top = Math.max(30, under + 5);
		this.bottom = this.back > 0 ? this.height : this.height - 36;    // (a phone has its own "back": no "Close" along the bottom)
		this.cols = Math.max(1, Math.min(4, Math.round(this.width / 190f)));
		this.cardW = Math.min(240, (this.width - 2 * GAP - 4 - (this.cols - 1) * GAP) / this.cols);
		this.picH = this.cardW * H / W;
		this.cardH = this.picH + textH(false);
		this.left = (this.width - this.cols * (this.cardW + GAP) + GAP) / 2;
		this.page.x = clamp(this.page.x, 0, this.most());
	}

	private int all() {
		int rows = (this.links.size() + this.cols - 1) / this.cols;
		return rows * (this.cardH + GAP) - GAP;
	}

	private double most() {
		return Math.max(0, this.all() + 4 + GAP - (this.bottom - this.top));
	}

	private int cardX(final int i) {
		return this.left + i % this.cols * (this.cardW + GAP);
	}

	private int cardY(final int i) {
		return this.top + 4 + i / this.cols * (this.cardH + GAP) - (int) Math.round(this.page.x);
	}

	/** The card at a place on the screen, -1 = none. */
	private int cardAt(final double x, final double y) {
		for (int i = 0; y >= this.top && y < this.bottom && i < this.links.size(); i++) {
			if (in(x, y, this.cardX(i), this.cardY(i), this.cardW, this.cardH)) {
				return i;
			}
		}
		return -1;
	}

	private boolean onClose(final double x, final double y) {
		return this.back == 0 && in(x, y, GAP, this.height - 30, 80, 26);
	}

	// ------------------------------------------------------------------ input

	private void open(final int i) {
		this.click();
		this.vanilla.runAction(Optional.of(new ClickEvent.OpenUrl(this.links.get(i).url)));
	}

	@Override
	public void onClose() {
		this.vanilla.onClose();                                 // where vanilla's "Back" and Esc lead: the pause menu
	}

	private void choose(final int i) {
		this.keys = true;
		this.at = Math.max(0, Math.min(this.links.size() - 1, i));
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
		int key = e.key(), n = this.links.size();
		int step = key == InputConstants.KEY_RIGHT ? 1 : key == InputConstants.KEY_LEFT ? -1 : key == InputConstants.KEY_DOWN ? this.cols
			: key == InputConstants.KEY_UP ? -this.cols : 0;
		if (step != 0) {
			int to = this.at + step;
			if (this.at < 0) {
				to = 0;
			} else if (to >= n && this.at / this.cols < (n - 1) / this.cols) {
				to = n - 1;                                     // down into a last row that is shorter
			} else if (to < 0 || to >= n) {
				to = this.at;
			}
			this.choose(to);
			return true;
		}
		if (key == InputConstants.KEY_TAB) {
			this.choose(e.hasShiftDown() ? (this.at <= 0 ? n : this.at) - 1 : (this.at + 1) % n);
			return true;
		}
		if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_SPACE || key == InputConstants.KEY_NUMPADENTER) {
			if (this.at >= 0) {
				this.open(this.at);
			}
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
		this.keys = false;
		if (this.onClose(e.x(), e.y())) {
			this.click();
			this.onClose();
		} else {
			this.held = true;                                   // what it was on is decided when it is let go: it may be a drag
			this.pressed(this.page, e.y());
		}
		return true;
	}

	@Override
	public boolean mouseDragged(final MouseButtonEvent e, final double dx, final double dy) {
		if (this.held) {
			this.moved(this.page, e.y());
		}
		return true;
	}

	@Override
	public boolean mouseReleased(final MouseButtonEvent e) {
		boolean was = this.held;
		this.held = false;
		if (was) {
			this.moved(this.page, e.y());
		}
		if (was && this.released(this.page)) {
			int i = this.cardAt(e.x(), e.y());
			if (i >= 0) {
				this.open(i);
			}
		}
		return true;
	}

	@Override
	public boolean mouseScrolled(final double x, final double y, final double sx, final double sy) {
		this.page.wheel(sy, 60);
		return true;
	}

	// ------------------------------------------------------------------ drawing

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float partial) {
		try {
			if (fails("draw")) {
				throw new IllegalStateException("asked to by a test");
			}
			this.draw(g, mouseX, mouseY);
		} catch (Throwable t) {
			if (!broken) {
				Screen plain = failed(this.vanilla, t);
				this.minecraft.execute(() -> this.minecraft.gui.setScreen(plain));    // (not in the middle of a frame)
			}
			return;
		}
		super.extractRenderState(g, mouseX, mouseY, partial);
	}

	private void draw(final GuiGraphicsExtractor g, final int mouseX, final int mouseY) {
		double dt = this.frame(g);
		if (this.held) {
			this.page.x = clamp(this.page.x, 0, this.most());
		} else {
			this.page.step(dt, this.most());
		}
		if (mouseX != this.mx || mouseY != this.my) {
			this.keys &= this.mx == Integer.MIN_VALUE || SmpGamepad.parked(mouseX, mouseY);
			this.mx = mouseX;
			this.my = mouseY;
		}
		SmpHudKit.text(g, this.title.getString(), (this.width - this.font.width(this.title)) / 2, 12, SmpHudKit.TEXT);
		int over = this.keys ? -1 : this.cardAt(mouseX, mouseY);
		g.enableScissor(0, this.top, this.width, this.bottom);
		for (int i = 0; i < this.links.size(); i++) {
			int y = this.cardY(i);
			if (y < this.bottom && y + this.cardH > this.top) {
				this.face(g, face(this.links.get(i)), this.cardX(i), y, this.cardW, this.picH, textH(false), this.keys && i == this.at, i == over);
			}
		}
		g.disableScissor();
		double most = this.most();
		if (most > 0) {                                         // there is more: how far down this is
			int room = this.bottom - this.top - 4, len = Math.max(12, (int) (room * (double) room / (room + most)));
			int y = this.top + 2 + (int) Math.round((room - len) * this.page.x / most);
			g.fill(this.width - 4, this.top + 2, this.width - 2, this.top + 2 + room, 0x402A3136);
			g.fill(this.width - 4, y, this.width - 2, y + len, SmpHudKit.DOOM);
		}
		if (this.back == 0) {
			this.button(g, "Close", GAP, this.height - 28, 80, false, this.onClose(mouseX, mouseY));
		}
		if (SmpCarDebug.HERE) {
			this.note();
		}
	}

	// ------------------------------------------------------------------ for the tests: what is on it and where, GUI pixels

	private void note() {
		StringBuilder sb = new StringBuilder("{\"size\":[").append(this.width).append(',').append(this.height).append("],\"view\":[").append(this.top).append(',')
			.append(this.bottom).append("],\"most\":").append(Math.round(this.most())).append(",\"y\":").append(Math.round(this.page.x)).append(",\"at\":")
			.append(this.keys ? this.at : -1).append(",\"close\":").append(this.back > 0 ? "null" : "[" + GAP + "," + (this.height - 28) + ",80,20]").append(",\"cards\":[");
		for (int i = 0; i < this.links.size(); i++) {
			Face f = face(this.links.get(i));
			sb.append(i == 0 ? "{" : ",{").append("\"url\":").append(quote(this.links.get(i).url.toString())).append(",\"title\":").append(quote(f.title()))
				.append(",\"line\":").append(quote(f.line())).append(",\"badge\":").append(quote(f.badge())).append(",\"cut\":")
				.append(this.font.width(f.title()) > this.cardW - 10 || this.font.width(f.line()) > this.cardW - 10).append(",\"picture\":")
				.append(pictureState(f.picture())).append(",\"box\":[").append(this.cardX(i)).append(',').append(this.cardY(i)).append(',').append(this.cardW)
				.append(',').append(this.cardH).append("]}");
		}
		publish(sb.append("]}").toString());
	}

	private static String quote(final String s) {
		return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
	}

	@JSBody(params = "s", script = "window.__smpLinks = s;")
	private static native void publish(String s);

	@Override
	public void removed() {
		if (SmpCarDebug.HERE) {
			publish("null");
		}
		super.removed();
	}
}
