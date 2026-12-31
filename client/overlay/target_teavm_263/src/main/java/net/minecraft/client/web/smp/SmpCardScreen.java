// SMP: what every menu of picture cards shares (the race menu, the Server Links page). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * How a card looks (picture, name, lines, a badge), how a row or a page of them slides (drag, flick, wheel, or to a chosen one), the
 * buttons along the bottom, and the pictures: they are fetched while the menu is open, two at a time and those in sight first, and go
 * when it closes. Until one is there, and when there is none, the card is a proper one without it. On a phone the page's own buttons
 * stay off the menu (SmpTouch: "cards"), but for "back": {@link #back} says where it is.
 */
abstract class SmpCardScreen extends Screen {
	/** Every picture is this large (client/post_stage.py). */
	static final int W = 640, H = 360;
	static final int GAP = 8;
	static final int PANEL = 0xD0101417, PANEL_ON = 0xE01B2A20, EMPTY = 0xFF23282C;

	/** The phone's "back" button when the menu was last laid out (SmpTouch.backButton). */
	int back;
	private double drawnAt = SmpCarNet.now(), drawnBefore = this.drawnAt;

	SmpCardScreen(final Component title) {
		super(title);
	}

	/** Something that slides: where it is, where it wants to be, how fast a flick left it. */
	static final class Slide {
		double x, v, want = Double.NaN;
		/** It slides from side to side, not up and down. */
		final boolean across;

		Slide() {
			this(false);
		}

		Slide(final boolean across) {
			this.across = across;
		}

		void step(final double dt, final double most) {
			if (!Double.isNaN(this.want)) {
				this.x += (clamp(this.want, 0, most) - this.x) * (1 - Math.exp(-14 * dt));
				if (Math.abs(clamp(this.want, 0, most) - this.x) < 0.3) {
					this.x = clamp(this.want, 0, most);
					this.want = Double.NaN;
				}
			} else if (this.v != 0) {
				this.x += this.v * dt;
				this.v *= Math.exp(-4 * dt);
				if (Math.abs(this.v) < 8) {
					this.v = 0;
				}
			}
			this.x = clamp(this.x, 0, most);
		}

		/** A finger or the mouse takes it. */
		void grab() {
			this.v = 0;
			this.want = Double.NaN;
		}

		void wheel(final double notches, final double step) {
			this.v = 0;
			this.want = (Double.isNaN(this.want) ? this.x : this.want) - notches * step;
		}
	}

	/** A press that may become a drag: how far it went and when it last moved. */
	private double dragged, dragAt;

	final void pressed(final Slide s) {
		s.grab();
		this.dragged = 0;
		this.dragAt = SmpCarNet.now();
	}

	/** Where on the slide's way the finger was last seen. */
	private double way;

	final void pressed(final Slide s, final double at) {
		this.pressed(s);
		this.way = at;
	}

	/**
	 * The finger is here now: call it when it moves AND before {@link #released}. The game hands on its way once a frame, but its lifting at
	 * once: a flick that fits between two frames came as a press on the spot and opened what lay under the finger (a slow phone, 2026-12-31).
	 */
	final void moved(final Slide s, final double at) {
		double d = at - this.way;
		this.way = at;
		if (d != 0) {
			this.dragged(s, d);
		}
	}

	final void dragged(final Slide s, final double d) {
		double now = SmpCarNet.now(), dt = now - this.dragAt;
		if (dt < 0.004) {
			// A way that began and ended between two frames is heard of all at once. How long it took is not known, at most since the frame
			// before the last: SmpTouch reads the fingers in one frame and the game hears of them in the next.
			dt = Math.max(0.004, now - this.drawnBefore);
		}
		this.dragAt = now;
		this.dragged += Math.abs(d);
		s.x -= d;
		// (let go, it glides on by a quarter to a third of v: never further than what the screen shows)
		double most = 3.0 * (s.across ? this.width : this.height);
		s.v = clamp(0.5 * s.v - 0.5 * d / dt, -most, most);
	}

	/** Let go: true when it was a press on the spot, not a drag. */
	final boolean released(final Slide s) {
		if (this.dragged > 6) {
			if (SmpCarNet.now() - this.dragAt > 0.1) {
				s.v = 0;                                        // it was held still before it was let go
			}
			return false;
		}
		s.v = 0;
		return true;
	}

	static double clamp(final double v, final double lo, final double hi) {
		return Math.max(lo, Math.min(hi, v));
	}

	static boolean in(final double x, final double y, final int x0, final int y0, final int w, final int h) {
		return x >= x0 && x < x0 + w && y >= y0 && y < y0 + h;
	}

	final void click() {
		this.minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	// ------------------------------------------------------------------ laying it out

	@Override
	protected void init() {
		this.back = SmpTouch.backButton(this.width);
		this.layout();
	}

	/** Everything's place, from width, height and {@link #back}: when it opens, when the window changes, and when "back" shows up. */
	abstract void layout();

	/** At the start of every frame: one picture that arrived, "back", the dark ground. Seconds since the last one. */
	final double frame(final GuiGraphicsExtractor g) {
		double now = SmpCarNet.now(), dt = Math.min(0.1, now - this.drawnAt);
		this.drawnBefore = this.drawnAt;
		this.drawnAt = now;
		unpack();
		int b = SmpTouch.backButton(this.width);
		if (b != this.back) {
			this.back = b;                                      // (it appears a frame after the menu does)
			this.layout();
		}
		g.fill(0, 0, this.width, this.height, 0xC0050607);
		return dt;
	}

	// ------------------------------------------------------------------ pictures

	private static final class Picture {
		Identifier id;
		boolean asked, none;
	}

	private static final Map<String, Picture> pictures = new HashMap<>();
	private static final List<Object[]> arrived = new ArrayList<>();
	private static int loading;

	/** A card's picture ("smp-race/foundry"), or null while it is on its way (which this starts, two at a time). */
	private static Picture picture(final String name) {
		Picture p = pictures.computeIfAbsent(name, k -> new Picture());
		if (!p.asked && !name.matches("smp-(race|links)/[a-z0-9_]+")) {
			p.asked = p.none = true;
		} else if (!p.asked && loading < 2) {
			p.asked = true;
			loading++;
			SmpCarPack.fetch(name + ".png", bytes -> {
				loading--;
				if (bytes == null) {
					p.none = true;
				} else {
					arrived.add(new Object[] {name, p, bytes.copyToJavaArray()});
				}
			});
		}
		return p;
	}

	/** One of those that arrived becomes a texture: one a frame, so opening never stalls. */
	private static void unpack() {
		if (arrived.isEmpty()) {
			return;
		}
		Object[] a = arrived.remove(0);
		Picture p = (Picture) a[1];
		if (pictures.get(a[0]) != p) {
			return;                                             // the menu closed meanwhile
		}
		try {
			NativeImage img = NativeImage.read((byte[]) a[2]);
			if (img.getWidth() != W || img.getHeight() != H) {
				img.close();
				throw new IOException("not " + W + " x " + H);
			}
			Identifier id = Identifier.fromNamespaceAndPath("smp", "card/" + a[0]);
			Minecraft.getInstance().getTextureManager().register(id, new SmpCarTexture("smp card " + a[0], img, FilterMode.LINEAR));
			p.id = id;
		} catch (Throwable t) {
			p.none = true;
			System.out.println("[smp] card " + a[0] + ": " + t);
		}
	}

	/** For the tests: 0 on its way (or not in sight yet), 1 there, 2 there is none. */
	static int pictureState(final String name) {
		Picture p = pictures.get(name);
		return p == null ? 0 : p.id != null ? 1 : p.none ? 2 : 0;
	}

	@Override
	public void removed() {
		for (Picture p : pictures.values()) {
			if (p.id != null) {
				this.minecraft.getTextureManager().release(p.id);
			}
		}
		pictures.clear();
		arrived.clear();
		super.removed();
	}

	// ------------------------------------------------------------------ drawing

	/** One driver, two drivers: alone or with others, wherever a menu says which. */
	static final char[][] ONE = SmpHudKit.grid(new String[] {".......", "..WWW..", "..WWW..", "..WWW..", ".......", ".WWWWW.", ".WWWWW.", "......."}),
		TWO = SmpHudKit.grid(new String[] {"...............", "..WWW.....III..", "..WWW.....III..", "..WWW.....III..", "...............", ".WWWWW...IIIII.",
			".WWWWW...IIIII.", "..............."});

	/** What a card shows. {@code live}: the badge glows; {@code locked}: the picture is dimmed; {@code icon}: a small mark on the picture (or
	 *  null) in the colour {@code tone}, which the chosen card's frame has too. */
	record Face(String picture, String title, String line, String second, String badge, boolean live, boolean locked, char[][] icon, int tone) {
		Face(final String picture, final String title, final String line, final String second, final String badge, final boolean live, final boolean locked) {
			this(picture, title, line, second, badge, live, locked, null, SmpHudKit.GLOW);
		}
	}

	/** For the tests: what had no room in this frame. */
	final List<String> cut = new ArrayList<>();

	final String fit(final String s, final int room) {
		String out = SmpHudKit.fit(this.font, s, room);
		if (!out.equals(s)) {
			this.cut.add(s);
		}
		return out;
	}

	/** The height of a card's text: its name and one line, or two. */
	static int textH(final boolean second) {
		return second ? 36 : 26;
	}

	final void face(final GuiGraphicsExtractor g, final Face c, final int x, final int top, final int w, final int picH, final int textH, final boolean on,
			final boolean over) {
		int y = top - (over && !on ? 2 : 0), h = picH + textH, edge = on ? c.tone : over ? deep(c.tone) : 0xFF2A3136;
		g.fill(x - 1, y - 1, x + w + 1, y + h + 1, edge);
		g.fill(x, y, x + w, y + h, on ? 0xFF16201A : 0xFF101417);
		Picture p = picture(c.picture);
		if (p.id != null) {
			g.blit(RenderPipelines.GUI_TEXTURED, p.id, x, y, 0f, 0f, w, picH, w, picH);
		} else {
			g.fill(x, y, x + w, y + picH, EMPTY);
			if (p.none) {                                       // there is none: our mark on a dark ground
				g.fillGradient(x, y, x + w, y + picH, 0xFF1B2A20, 0xFF101417);
				int s = Math.max(6, picH / 7), mx = x + w / 2, my = y + picH / 2;
				g.fill(mx - s, my - s, mx, my, SmpHudKit.DOOM);
				g.fill(mx, my, mx + s, my + s, SmpHudKit.DOOM);
			}
		}
		if (c.locked) {
			g.fill(x, y, x + w, y + picH, 0x90101417);
		}
		if (c.icon != null) {
			g.fill(x + 3, y + 3, x + 7 + c.icon[0].length, y + 15, 0xD0050607);
			SmpHudKit.drawGrid(g, x + 5, y + 5, c.icon, (k, r, col) -> c.tone);
		}
		if (!c.badge.isEmpty()) {
			int bw = this.font.width(c.badge) + 8;
			g.fill(x + w - bw - 3, y + 3, x + w - 3, y + 15, c.live ? deep(c.tone) : 0xD0050607);
			SmpHudKit.text(g, c.badge, x + w - bw + 1, y + 5, c.live ? 0xFFFFFFFF : SmpHudKit.EMBER);
		}
		int room = w - 10;
		SmpHudKit.text(g, this.fit(c.title, room), x + 5, y + picH + 4, SmpHudKit.TEXT);
		SmpHudKit.text(g, this.fit(c.line, room), x + 5, y + picH + 14, SmpHudKit.IRON);
		if (!c.second.isEmpty()) {
			SmpHudKit.text(g, this.fit(c.second, room), x + 5, y + picH + 24, SmpHudKit.GLOW);
		}
	}

	/** There is more of a row on this side: a shade and an arrow, which can be pressed (SmpCards). */
	final void more(final GuiGraphicsExtractor g, final boolean right, final int y, final int h, final int tone, final boolean over) {
		int x = right ? this.width - EDGE : 0;
		for (int i = 0; i < EDGE; i += 2) {
			int a = 0xE0 * (right ? i + 2 : EDGE - i) / EDGE;
			g.fill(x + i, y, x + i + 2, y + h, a << 24 | 0x050607);
		}
		int cx = x + EDGE / 2, cy = y + h / 2, way = right ? 1 : -1;
		for (int i = -4; i <= 4; i++) {                         // the arrow: a column for each step away from its tip
			int far = 2 - Math.abs(i);
			g.fill(cx + way * far - 1, cy + i, cx + way * far + 1, cy + i + 1, over ? 0xFFFFFFFF : tone);
		}
	}

	static final int EDGE = 16;

	final void button(final GuiGraphicsExtractor g, final String s, final int x, final int y, final int w, final boolean main, final boolean over) {
		this.button(g, s, x, y, w, main, over, null, SmpHudKit.GLOW);
	}

	final void button(final GuiGraphicsExtractor g, final String s, final int x, final int y, final int w, final boolean main, final boolean over, final char[][] icon,
			final int tone) {
		if (s.isEmpty()) {
			return;
		}
		int iw = icon == null ? 0 : icon[0].length + 3, at = x + (w - this.font.width(s) - iw) / 2;
		g.fill(x, y, x + w, y + 20, main ? over ? mix(deep(tone), 0xFFFFFFFF, 0.2) : deep(tone) : over ? 0xE02A3136 : PANEL);
		if (icon != null) {
			SmpHudKit.drawGrid(g, at, y + 6, icon, (k, r, col) -> 0xFFFFFFFF);
		}
		SmpHudKit.text(g, s, at + iw, y + 6, main || over ? 0xFFFFFFFF : SmpHudKit.IRON);
	}

	/** A colour's darker brother, for white text on it. */
	static int deep(final int tone) {
		return tone == SmpHudKit.GLOW ? SmpHudKit.DOOM : mix(tone, 0xFF000000, 0.35);
	}

	static int mix(final int a, final int b, final double much) {
		int out = 0xFF000000;
		for (int sh = 0; sh <= 16; sh += 8) {
			out |= (int) Math.round((a >> sh & 255) * (1 - much) + (b >> sh & 255) * much) << sh;
		}
		return out;
	}
}
