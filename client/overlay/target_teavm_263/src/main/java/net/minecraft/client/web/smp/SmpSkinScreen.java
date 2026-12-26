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
	private static final int GREEN = -11141291;
	private static final int ROWS = 8;

	private final Screen parent;
	private String selected;
	private int page;
	private String status = "";
	private boolean statusError;
	private boolean busy;
	/** The library entry this player wears (found or brought back from the server on open), or null. */
	private String worn;
	private boolean askedWorn;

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
		int pages = Math.max(1, (skins.size() + ROWS - 1) / ROWS);
		this.page = Math.min(this.page, pages - 1);
		int x = this.width / 2 - 100;
		int y = 40;
		for (int i = this.page * ROWS; i < Math.min(skins.size(), (this.page + 1) * ROWS); i++) {
			SmpSkins.Entry e = skins.get(i);
			String label = (e.file().equals(this.selected) ? "> " : "") + e.file().replace(".png", "")
				+ " (" + e.model() + ")" + (e.file().equals(this.worn) ? " · worn" : "") + (e.file().equals(this.selected) ? " <" : "");
			this.addRenderableWidget(Button.builder(Component.literal(label), b -> {
				this.selected = e.file();
				this.rebuildWidgets();
			}).bounds(x, y, 200, 20).build());
			y += 22;
		}
		if (pages > 1) {
			this.addRenderableWidget(Button.builder(Component.literal("<"), b -> {
				this.page = (this.page + pages - 1) % pages;
				this.rebuildWidgets();
			}).bounds(x - 24, 40, 20, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal(">"), b -> {
				this.page = (this.page + 1) % pages;
				this.rebuildWidgets();
			}).bounds(x + 204, 40, 20, 20).build());
		}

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

	private boolean empty;

	private void addSkin() {
		SmpSkins.pickPng((name, bytes) -> {
			String problem = bytes == null ? "too large (max 64 KB)" : SmpSkins.add(name, bytes.copyToJavaArray());
			this.setStatus(problem == null ? "Added " + name : "Can't add " + name + ": " + problem, problem != null);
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
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 15, -1);
		if (this.empty) {                             // decided at rebuild: not a storage read every frame
			graphics.centeredText(this.font, Component.literal("No skins yet. Add a 64x64 skin PNG."), this.width / 2, 60, GREY);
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
