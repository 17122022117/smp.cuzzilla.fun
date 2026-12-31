// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.web.WebRemoteSkins;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.teavm.jso.typedarrays.Int8Array;

/** Options → Skins…: a personal list of skin PNGs (stored in this browser); "Wear" makes one your skin for everyone. */
public final class SmpSkinScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int RED = -43691;
	private static final int GREEN = -7351906;    // brand glow #8fd19e
	private static final int ROWS = 8, TOP = 34, LIST = 200, VIEW = 100;

	private final Screen parent;
	private String selected;
	private int page;
	private String status = "";
	private boolean statusError;
	private boolean busy;
	/** The library entry this player wears (found or brought back from the server on open), or null. */
	private String worn;
	private boolean askedWorn;
	/** The selected skin on a turning player, beside the list (owner 2026-12-26). One for the whole visit. */
	private SmpSkinView view;
	private int listX, listW;
	/** May friends take the skin this player wears from their Browse screen? Null: not known yet (the button waits). */
	private Boolean copy;
	private boolean askedCopy;
	private Button share;

	public SmpSkinScreen(final Screen parent) {
		super(Component.literal("Skins"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		if (!this.askedWorn) {                         // once per opening: the worn skin back into the library if it's gone
			this.askedWorn = true;
			SmpSkins.recoverWorn(file -> {
				this.worn = file;
				if (this.selected == null) {              // opens on the skin you wear, on its page
					this.pick(file);
				}
				SmpSkins.probe(file);
				if (this.minecraft != null && this.minecraft.gui.screen() == this) {
					this.rebuildWidgets();
				}
			});
		}
		List<SmpSkins.Entry> skins = SmpSkins.list();
		if (this.selected != null && skins.stream().noneMatch(e -> e.file().equals(this.selected))) {
			this.selected = null;
		}
		if (!this.askedCopy) {
			this.askedCopy = true;
			SmpBrowseScreen.ask("GET", "/browse/skins/copy", null, (code, j) -> this.copyIs(code, j, false));
		}
		// the list and the preview side by side between the title and the status line; as many rows as really fit (a phone
		// has about four), with the page buttons in the last one
		int bottom = this.height - 70, fit = Math.max(1, Math.min(ROWS, (bottom - TOP) / 22));
		int rows = skins.size() <= fit ? fit : Math.max(1, fit - 1);
		this.rows = rows;
		int pages = Math.max(1, (skins.size() + rows - 1) / rows);
		if (this.reveal != null) {
			for (int i = 0; i < skins.size(); i++) {
				if (skins.get(i).file().equals(this.reveal)) {
					this.page = i / rows;
				}
			}
			this.reveal = null;
		}
		this.page = Math.min(this.page, pages - 1);
		int total = Math.min(LIST + 8 + VIEW, this.width - 16);
		this.listW = total - VIEW - 8;
		this.listX = (this.width - total) / 2;
		int x = this.listX;
		int y = TOP;
		for (int i = this.page * rows; i < Math.min(skins.size(), (this.page + 1) * rows); i++) {
			SmpSkins.Entry e = skins.get(i);
			String label = (e.file().equals(this.selected) ? "> " : "") + e.file().replace(".png", "")
				+ " (" + e.model() + ")" + (e.file().equals(this.worn) ? " · worn" : "") + (e.file().equals(this.selected) ? " <" : "");
			this.addRenderableWidget(Button.builder(Component.literal(label), b -> {
				this.selected = e.file();
				this.rebuildWidgets();
			}).bounds(x, y, this.listW, 20).build());
			y += 22;
		}
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("<"), b -> {
				this.page = (this.page + pages - 1) % pages;
				this.rebuildWidgets();
			}).bounds(x, TOP + rows * 22, 20, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(">"), b -> {
				this.page = (this.page + 1) % pages;
				this.rebuildWidgets();
			}).bounds(x + this.listW - 20, TOP + rows * 22, 20, 20).build());
		}

		this.addRenderableWidget(Button.builder(Component.literal("Browse skins..."), b -> {
			this.askedWorn = false;                    // (what you wear may be another one when you come back)
			this.selected = null;
			this.minecraft.gui.setScreen(new SmpBrowseSkins(this));
		}).bounds(x + total - VIEW, 8, VIEW, 20).build());
		this.share = this.addRenderableWidget(Button.builder(Component.empty(), b -> {
			boolean want = !this.copy;
			this.copy = null;
			this.showCopy();
			SmpBrowseScreen.ask("POST", "/browse/skins/copy", "{\"copy\":" + want + "}", (code, j) -> this.copyIs(code, j, true));
		}).bounds(x, 8, 126, 20).build());
		this.showCopy();

		this.pageText = pages > 1 ? (this.page + 1) + " / " + pages : "";

		int by = this.height - 52;
		boolean has = this.selected != null;
		this.empty = SmpSkins.list().isEmpty();
		Button add = Button.builder(Component.literal("Add PNG..."), b -> this.addSkin()).bounds(this.width / 2 - 154, by, 100, 20).build();
		Button wear = Button.builder(Component.literal("Wear"), b -> this.wear()).bounds(this.width / 2 - 50, by, 100, 20).build();
		String model = has ? skins.stream().filter(e -> e.file().equals(this.selected)).findFirst().map(SmpSkins.Entry::model).orElse("classic") : "classic";
		Button toggle = Button.builder(Component.literal("Arms: " + ("slim".equals(model) ? "Slim" : "Classic")), b -> {
			SmpSkins.setModel(this.selected, "slim".equals(model) ? "classic" : "slim");
			this.rebuildWidgets();
		}).bounds(this.width / 2 + 54, by, 100, 20).build();
		Button remove = Button.builder(Component.literal("Remove from list"), b -> {
			SmpSkins.remove(this.selected);
			this.selected = null;
			this.rebuildWidgets();
		}).bounds(this.width / 2 - 154, by + 24, 100, 20).build();
		Button reset = Button.builder(Component.literal("Default skin"), b -> this.resetRemote()).bounds(this.width / 2 - 50, by + 24, 100, 20).build();
		Button done = Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(this.width / 2 + 54, by + 24, 100, 20).build();
		if (!this.empty) {
			if (this.view == null) {
				this.view = new SmpSkinView(this.minecraft);
			}
			this.view.show(this.selected);
			this.addRenderableWidget(this.view.widget(x + this.listW + 8, TOP, VIEW, Math.min(180, bottom - TOP), "slim".equals(model)));
		} else if (this.view != null) {
			this.view.show(null);
		}
		wear.active = has && !this.busy;
		toggle.active = has;
		remove.active = has && !this.busy;          // removing mid-upload made the upload callback crash
		reset.active = !this.busy;
		this.addRenderableWidget(add);
		this.addRenderableWidget(wear);
		this.addRenderableWidget(toggle);
		this.addRenderableWidget(remove);
		this.addRenderableWidget(reset);
		this.addRenderableWidget(done);
	}

	private void copyIs(final int code, final com.google.gson.JsonObject j, final boolean pressed) {
		if (code == 200) {
			this.copy = SmpBrowseScreen.yes(j, "copy");
			if (pressed) {
				this.setStatus(this.copy ? "Friends can take the skin you wear from Browse." : "Off: your skin is gone from your friends' Browse.", false);
			}
		} else if (pressed) {
			SmpBrowseScreen.ask("GET", "/browse/skins/copy", null, (c, now) -> this.copyIs(c, now, false));   // it is as it was: which was that?
			this.setStatus(SmpBrowseScreen.why(code, j), true);
		}
		this.showCopy();
	}

	/** Only this button: the answer may come while a finger turns the player, and rebuilding the screen would drop that drag. */
	private void showCopy() {
		if (this.share != null) {
			this.share.setMessage(Component.literal("Friends can copy: " + (this.copy == null ? "…" : this.copy ? "yes" : "no")));
			this.share.active = this.copy != null;
		}
	}

	private boolean empty;
	private int rows;
	private String pageText = "", reveal;

	/** Selects a library file and turns to its page. */
	private void pick(final String file) {
		this.selected = file;
		this.reveal = file;
	}

	@Override
	public void removed() {
		super.removed();
		if (this.view != null) {                      // the texture goes with the screen (init makes a new one)
			this.view.free();
			this.view = null;
		}
	}

	private void addSkin() {
		SmpSkins.pickPng((name, bytes) -> {
			List<SmpSkins.Entry> before = SmpSkins.list();
			String problem = bytes == null ? "too large (max 64 KB)" : SmpSkins.add(name, bytes.copyToJavaArray());
			if (problem == null) {                    // show it at once
				List<SmpSkins.Entry> now = SmpSkins.list();
				now.stream().map(SmpSkins.Entry::file).filter(f -> before.stream().noneMatch(e -> e.file().equals(f))).findFirst().ifPresent(this::pick);
			}
			this.setStatus(problem == null ? "Added " + SmpSkins.sanitize(name).replace(".png", "") : "Can't add " + name + ": " + problem, problem != null);
			this.rebuildWidgets();
		});
	}

	private void wear() {
		byte[] png = SmpSkins.read(this.selected);
		if (png == null) {
			this.setStatus("That skin is missing from this browser.", true);
			return;
		}
		String model = SmpSkins.list().stream().filter(e -> e.file().equals(this.selected)).findFirst()
			.map(SmpSkins.Entry::model).orElse("classic");
		final String chosen = this.selected;          // the selection may change before the upload answers
		this.busy = true;
		this.setStatus("Uploading…", false);
		this.rebuildWidgets();
		SmpSkins.upload(Int8Array.copyFromJavaArray(png), model, (code, text) -> {
			this.busy = false;
			if (code == 200) {
				WebRemoteSkins.clear();
				this.worn = chosen;
				this.setStatus("You're now wearing " + chosen.replace(".png", "") + ". Everyone sees it.", false);
			} else {
				this.setStatus("Upload failed" + (code == 0 ? " (offline?)" : " (" + code + ")") + ": " + errorOf(text), true);
			}
			this.rebuildWidgets();
		});
	}

	private void resetRemote() {
		this.busy = true;
		SmpSkins.removeRemote((code, text) -> {
			this.busy = false;
			if (code == 200) {
				WebRemoteSkins.clear();
				this.worn = null;
			}
			this.setStatus(code == 200 ? "Back to the default skin." : "Couldn't reset (" + code + ")", code != 200);
			this.rebuildWidgets();
		});
	}

	private static String errorOf(final String json) {
		if (json == null) {
			return "";
		}
		int i = json.indexOf("\"error\"");
		if (i < 0) {
			return "";
		}
		int a = json.indexOf('"', json.indexOf(':', i) + 1);
		int b = a < 0 ? -1 : json.indexOf('"', a + 1);
		return a >= 0 && b > a ? json.substring(a + 1, b) : "";
	}

	private void setStatus(final String text, final boolean error) {
		this.status = text;
		this.statusError = error;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		graphics.fill(0, 0, this.width, this.height, 0xB0050607);     // like the Schematics screen: chat and HUD stay behind the words
		super.extractRenderState(graphics, mouseX, mouseY, a);
		int total = this.listW + 8 + VIEW, between = this.listX + (126 + total - VIEW) / 2;
		graphics.centeredText(this.font, this.title, between, 14, -1);
		if (this.empty) {                             // decided at rebuild: not a storage read every frame
			graphics.centeredText(this.font, Component.literal("No skins yet. Press Browse skins, or add a 64x64 PNG."), this.width / 2, 60, GREY);
		}
		if (!this.pageText.isEmpty()) {
			graphics.centeredText(this.font, Component.literal(this.pageText), this.listX + this.listW / 2, TOP + this.rows * 22 + 6, GREY);
		}
		if (!this.empty && this.selected == null) {
			graphics.centeredText(this.font, Component.literal("pick a skin"), this.listX + this.listW + 8 + VIEW / 2, TOP + Math.min(180, this.height - 70 - TOP) / 2 - 4, GREY);
		}
		if (!this.status.isEmpty()) {
			graphics.centeredText(this.font, Component.literal(this.status), this.width / 2, this.height - 66,
				this.statusError ? RED : GREEN);
		}
	}

	@Override
	protected void rebuildWidgets() {          // the clicked (now removed) button must not keep focus: Enter would press it (COVL-9)
		super.rebuildWidgets();
		SmpHud.unfocusLater(this);
	}
}
