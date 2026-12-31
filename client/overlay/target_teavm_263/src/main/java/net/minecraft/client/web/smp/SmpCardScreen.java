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
	private double drawnAt = SmpCarNet.now();

	SmpCardScreen(final Component title) {
		super(title);
	}

	/** Something that slides: where it is, where it wants to be, how fast a flick left it. */
	static final class Slide {
		double x, v, want = Double.NaN;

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
		double now = SmpCarNet.now(), dt = Math.max(0.004, now - this.dragAt);
		this.dragAt = now;
		this.dragged += Math.abs(d);
		s.x -= d;
		s.v = 0.5 * s.v - 0.5 * d / dt;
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

	/** What a card shows. {@code live}: the badge glows; {@code locked}: the picture is dimmed. */
	record Face(String picture, String title, String line, String second, String badge, boolean live, boolean locked) {
	}

	/** The height of a card's text: its name and one line, or two. */
	static int textH(final boolean second) {
		return second ? 36 : 26;
	}

	final void face(final GuiGraphicsExtractor g, final Face c, final int x, final int top, final int w, final int picH, final int textH, final boolean on,
			final boolean over) {
		int y = top - (over && !on ? 2 : 0), h = picH + textH, edge = on ? SmpHudKit.GLOW : over ? SmpHudKit.DOOM : 0xFF2A3136;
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
		if (!c.badge.isEmpty()) {
			int bw = this.font.width(c.badge) + 8;
			g.fill(x + w - bw - 3, y + 3, x + w - 3, y + 15, c.live ? SmpHudKit.DOOM : 0xD0050607);
			SmpHudKit.text(g, c.badge, x + w - bw + 1, y + 5, c.live ? 0xFFFFFFFF : SmpHudKit.EMBER);
		}
		int room = w - 10;
		SmpHudKit.text(g, SmpHudKit.fit(this.font, c.title, room), x + 5, y + picH + 4, SmpHudKit.TEXT);
		SmpHudKit.text(g, SmpHudKit.fit(this.font, c.line, room), x + 5, y + picH + 14, SmpHudKit.IRON);
		if (!c.second.isEmpty()) {
			SmpHudKit.text(g, SmpHudKit.fit(this.font, c.second, room), x + 5, y + picH + 24, SmpHudKit.GLOW);
		}
	}

	final void button(final GuiGraphicsExtractor g, final String s, final int x, final int y, final int w, final boolean main, final boolean over) {
		if (s.isEmpty()) {
			return;
		}
		g.fill(x, y, x + w, y + 20, main ? over ? 0xFF6BA277 : SmpHudKit.DOOM : over ? 0xE02A3136 : PANEL);
		SmpHudKit.text(g, s, x + (w - this.font.width(s)) / 2, y + 6, main || over ? 0xFFFFFFFF : SmpHudKit.IRON);
	}
}
