// SMP: skins to browse (docs/BROWSE-PLAN.md). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.web.WebRemoteSkins;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Famous players, the friends here, our own collection, and any Minecraft account by its name. "Wear" does it all at once: into your list
 * (so it can be worn again, and nothing you had is lost) and onto your back for everyone. A press on the card shows it large first.
 */
public final class SmpBrowseSkins extends SmpBrowseScreen {
	private static final Tab[] TABS = {
		new Tab("famous", "Famous", "Search famous players", true),
		new Tab("friends", "Friends", "Search friends", true),
		new Tab("ours", "Our own", "Search our skins", true),
		new Tab("name", "By name", "Any Minecraft name", false),
	};
	private static final float STILL = 25F;

	private SmpSkinShelf shelf;
	private float turn = STILL;
	private boolean busy;

	SmpBrowseSkins(final Screen parent) {
		super("Browse skins", parent);
	}

	/** For GameRenderer's list of picture-in-picture renderers (apply_smp.py). */
	public static PictureInPictureRenderer<?> shelfRenderer() {
		return new SmpSkinShelf.Pip();
	}

	@Override
	Tab[] tabs() {
		return TABS;
	}

	@Override
	String url(final Tab t, final String q, final int page) {
		if (t.id().equals("name")) {
			return q.isEmpty() ? null : "/browse/skins/find?name=" + encode(q);
		}
		return "/browse/skins/list?tab=" + t.id() + "&page=" + page + "&q=" + encode(q);
	}

	@Override
	int wide() {
		return 100;
	}

	@Override
	int high(final int cardW) {
		return cardW * 11 / 10;
	}

	@Override
	void picture(final GuiGraphicsExtractor g, final Entry e, final int x, final int y, final int w, final int h, final boolean on, final boolean turns,
			final double dt) {
		Identifier id = this.pictures.get(file(e), true);
		if (id != null) {
			if (this.shelf == null) {
				this.shelf = new SmpSkinShelf(this.minecraft);
			}
			this.shelf.add(id, slim(e), x, y, w, h, turns ? this.turn : STILL);
		} else if (this.pictures.failed(file(e))) {
			SmpHudKit.text(g, "no picture", x + (w - this.font.width("no picture")) / 2, y + h / 2 - 4, SmpHudKit.IRON);
		}
	}

	@Override
	void after(final GuiGraphicsExtractor g, final int y0, final int y1, final int room) {
		if (this.shelf != null) {
			this.shelf.draw(this.width, y0, y1, room);
		}
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float partial) {
		this.turn = STILL + (System.currentTimeMillis() % 15000) * 0.024F;   // 24 degrees a second, as on the Skins screen
		super.extractRenderState(g, mouseX, mouseY, partial);
	}

	@Override
	void soon(final Entry e) {
		this.pictures.get(file(e), true);
	}

	@Override
	String button(final Entry e) {
		return yes(e.json, "take") ? "Wear" : "";
	}

	@Override
	String empty(final Tab t, final String q) {
		return switch (t.id()) {
			case "name" -> "Type the name of any Minecraft player and press Find.";
			case "friends" -> q.isEmpty() ? "Nobody here shares a skin yet. Wear one, and your friends can take it from here."
				: "No friend like that. Any other Minecraft player: \"By name\".";
			default -> q.isEmpty() ? "Nothing here yet." : "Nothing found. Any Minecraft player: \"By name\".";
		};
	}

	@Override
	String first() {
		return "Press Wear and everyone sees you in it. Your old skin stays in your list.";
	}

	@Override
	String kind() {
		return "skins";
	}

	static String file(final Entry e) {
		return "/browse/skins/file/" + e.id + ".png";
	}

	static boolean slim(final Entry e) {
		return "slim".equals(string(e.json, "model"));
	}

	private static JsonObject object(final Int8Array data) {
		return object(data == null ? "" : new String(data.copyToJavaArray(), StandardCharsets.UTF_8));
	}

	@Override
	void open(final Entry e) {
		this.minecraft.gui.setScreen(new Large(this, e));
	}

	@Override
	void take(final Entry e) {
		this.take(e, true, () -> {
		});
	}

	/** Fetched again at this moment, never from the card: a friend may have switched copying off since. */
	private void take(final Entry e, final boolean wear, final Runnable then) {
		if (this.busy) {
			return;
		}
		this.busy = true;
		this.say(wear ? "Putting it on…" : "Adding it…", false);
		SmpBrowsePictures.bytes(file(e), (code, data) -> {
			if (code != 200 || data == null) {
				this.busy = false;
				if (code == 404) {
					this.gone(e, "");
				} else {
					this.say(why(code, object(data)), true);
				}
				then.run();
				return;
			}
			byte[] png = data.copyToJavaArray();
			String model = slim(e) ? "slim" : "classic", kept = SmpSkins.keep(e.title, png, model);
			if (!wear) {
				this.busy = false;
				this.say(kept == null ? "This browser couldn't store it." : e.title + " is in your list now.", kept == null);
				then.run();
				return;
			}
			SmpSkins.upload(Int8Array.copyFromJavaArray(png), model, (c, text) -> {
				this.busy = false;
				if (c == 200) {
					WebRemoteSkins.clear();
					this.say("You're wearing " + e.title + ". Everyone sees it.", false);
				} else {
					this.say(why(c, object(text)), true);
				}
				then.run();
			});
		});
	}

	@Override
	public void removed() {
		SmpSkinShelf.free();
		super.removed();
	}

	// ------------------------------------------------------------------ one skin, large

	/** A drag turns it (SmpSkinView); the same buttons as on a schematic's page. */
	public static final class Large extends SmpCardScreen {
		private static final int BUTTON_H = 20;

		private final SmpBrowseSkins from;
		private final Entry entry;
		private SmpSkinView view;
		private byte[] png;
		private boolean asked, busy;
		private int x, buttonW, buttonY;

		Large(final SmpBrowseSkins from, final Entry entry) {
			super(Component.literal(entry.title));
			this.from = from;
			this.entry = entry;
		}

		@Override
		void layout() {
			if (this.view == null) {
				this.view = new SmpSkinView(this.minecraft);
				if (this.png != null) {
					this.view.show(this.entry.id, this.png);
				}
			}
			if (!this.asked) {
				this.asked = true;
				SmpBrowsePictures.bytes(file(this.entry), this::arrived);
			}
			int row = Math.min(308, this.width - 2 * GAP), w = Math.min(200, this.width - 2 * GAP);
			this.x = (this.width - row) / 2;
			this.buttonW = (row - 8) / 3;
			this.buttonY = this.height - 28;
			this.clearWidgets();
			this.addRenderableWidget(this.view.widget((this.width - w) / 2, 34, w, Math.min(260, this.buttonY - 34 - 8), slim(this.entry)));
		}

		/** From left to right; an empty one isn't there (a phone has its own "back"; a skin that can't be copied can only be looked at). */
		private String[] buttons() {
			boolean can = yes(this.entry.json, "take");
			return new String[] {this.back > 0 ? "" : "Back", can ? "Only to my list" : "", can ? "Wear" : ""};
		}

		private int buttonX(final int i) {
			int shift = this.back > 0 ? (this.buttonW + 4) / 2 : 0;    // (without "Back" the other two stand in the middle)
			return this.x + i * (this.buttonW + 4) - shift;
		}

		private boolean onButton(final int i, final double mx, final double my) {
			return !this.buttons()[i].isEmpty() && in(mx, my, this.buttonX(i), this.buttonY - 3, this.buttonW, BUTTON_H + 6);
		}

		/** For the controller (SmpSlots): what the d-pad jumps between. */
		public int[] centers() {
			String[] b = this.buttons();
			int[] all = new int[2 * b.length];
			int n = 0;
			for (int i = 0; i < b.length; i++) {
				if (!b[i].isEmpty()) {
					all[n++] = this.buttonX(i) + this.buttonW / 2;
					all[n++] = this.buttonY + BUTTON_H / 2;
				}
			}
			return java.util.Arrays.copyOf(all, n);
		}

		private void press(final int i) {
			if (i > 0 && this.busy || this.buttons()[i].isEmpty()) {
				return;
			}
			this.click();
			if (i == 0) {
				this.onClose();
			} else {
				this.take(i == 2);
			}
		}

		@Override
		public boolean mouseClicked(final MouseButtonEvent e, final boolean doubleClick) {
			for (int i = 0; i < 3; i++) {
				if (this.onButton(i, e.x(), e.y())) {
					this.press(i);
					return true;
				}
			}
			return super.mouseClicked(e, doubleClick);
		}

		@Override
		public boolean keyPressed(final KeyEvent e) {
			if (e.key() == InputConstants.KEY_RETURN) {
				this.press(2);
				return true;
			}
			return super.keyPressed(e);
		}

		private void arrived(final int code, final Int8Array data) {
			if (this.view == null) {
				return;                                             // closed meanwhile
			}
			if (code == 200 && data != null) {
				this.png = data.copyToJavaArray();
				this.view.show(this.entry.id, this.png);
				return;
			}
			if (code == 404) {
				this.from.gone(this.entry, "");
			} else {
				this.from.say(why(code, object(data)), true);
			}
			this.onClose();
		}

		private void take(final boolean wear) {
			this.busy = true;
			this.from.take(this.entry, wear, () -> {
				if (this.view != null) {
					this.onClose();                                 // the cards again, with the line that says how it went
				}
			});
		}

		@Override
		public void onClose() {
			this.minecraft.gui.setScreen(this.from);
		}

		@Override
		public void removed() {
			super.removed();
			if (this.view != null) {
				this.view.free();
				this.view = null;
			}
		}

		@Override
		public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
			this.frame(g);
			super.extractRenderState(g, mouseX, mouseY, a);
			g.centeredText(this.font, this.title, this.width / 2, 8, SmpHudKit.TEXT);
			g.centeredText(this.font, Component.literal(SmpHudKit.fit(this.font, this.entry.line, this.width - 16)), this.width / 2, 20, SmpHudKit.IRON);
			String[] b = this.buttons();
			for (int i = 0; i < b.length; i++) {
				String s = i == 2 && this.busy ? "One moment…" : b[i];
				this.button(g, SmpHudKit.fit(this.font, s, this.buttonW - 4), this.buttonX(i), this.buttonY, this.buttonW, i == 2, this.onButton(i, mouseX, mouseY));
			}
		}
	}
}
