// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.teavm.jso.typedarrays.Int8Array;

/** After F2 in a world: the screenshot, an optional caption, "Post to the gallery" or "Keep it" (Esc = keep it).
 *  iPhone / iPad: "Post to gallery", "Save to Photos" (nothing was downloaded there) and "Close". */
public final class SmpGalleryScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int RED = -43691;
	private static final int GREEN = -7351906;      // brand glow #8fd19e
	private static final int AMBER = -3632566;      // #c8a24a
	private static final Identifier PREVIEW = Identifier.fromNamespaceAndPath("smp", "gallery/preview");
	private static final int PREVIEW_MAX = 480;     // texture width; drawn smaller to fit the screen

	private final Screen parent;
	private final SmpGallery.Shot shot;
	private final int tw;
	private final int th;
	private boolean textureReady;
	private EditBox caption;
	private String captionText = "";
	private String status = "";
	private boolean statusError;
	private boolean busy;

	SmpGalleryScreen(final Screen parent, final SmpGallery.Shot shot) {
		super(Component.literal("Post to the gallery?"));
		this.parent = parent instanceof SmpGalleryScreen ? null : parent;
		this.shot = shot;
		this.tw = Math.min(PREVIEW_MAX, shot.width());
		this.th = Math.max(1, Math.round(shot.height() * (float) this.tw / shot.width()));
	}

	@Override
	protected void init() {
		if (!this.textureReady) {
			this.makePreview();
		}
		int by = this.height - 28;
		this.caption = new EditBox(this.font, this.width / 2 - 150, by - 26, 300, 20, Component.literal("Caption"));
		this.caption.setMaxLength(100);
		this.caption.setHint(Component.literal("add a caption (optional)").withColor(GREY));
		this.caption.setValue(this.captionText);
		this.caption.setResponder(v -> this.captionText = v);
		this.addRenderableWidget(this.caption);
		Button post;
		Button keep;
		if (this.shot.file() != null) {
			// iPhone / iPad: nothing was downloaded (that drops the connection there), so saving happens here
			post = Button.builder(Component.literal("Post to gallery"), b -> this.post())
				.bounds(this.width / 2 - 150, by, 108, 20).build();
			Button save = Button.builder(Component.literal("Save to Photos"), b -> this.save())
				.bounds(this.width / 2 - 39, by, 100, 20).build();
			keep = Button.builder(Component.literal("Close"), b -> this.onClose())
				.bounds(this.width / 2 + 64, by, 86, 20).build();
			save.active = !this.busy;
			this.addRenderableWidget(save);
		} else {
			post = Button.builder(Component.literal("Post to the gallery"), b -> this.post())
				.bounds(this.width / 2 - 150, by, 148, 20).build();
			keep = Button.builder(Component.literal("Keep it"), b -> this.onClose())
				.bounds(this.width / 2 + 2, by, 148, 20).build();
		}
		post.active = !this.busy;
		keep.active = !this.busy;
		this.caption.active = !this.busy;
		this.addRenderableWidget(post);
		this.addRenderableWidget(keep);
		this.setInitialFocus(this.caption);
	}

	/** A small copy of the screenshot as a texture (nearest pixel: cheap, and it's only a preview). */
	private void makePreview() {
		NativeImage img = new NativeImage(this.tw, this.th, false);
		byte[] p = this.shot.rgba();
		int w = this.shot.width();
		int h = this.shot.height();
		for (int y = 0; y < this.th; y++) {
			int sy = Math.min(h - 1, (int) ((long) y * h / this.th));
			for (int x = 0; x < this.tw; x++) {
				int i = (sy * w + Math.min(w - 1, (int) ((long) x * w / this.tw))) * 4;
				img.setPixelABGR(x, y, 0xFF000000 | (p[i + 2] & 0xFF) << 16 | (p[i + 1] & 0xFF) << 8 | (p[i] & 0xFF));
			}
		}
		this.minecraft.getTextureManager().register(PREVIEW, new DynamicTexture(() -> "smp gallery preview", img));
		this.textureReady = true;
	}

	private void post() {
		this.busy = true;
		this.setStatus("Posting…", false);
		this.rebuildWidgets();
		this.job = SmpGallery.upload(this.shot.width(), this.shot.height(), Int8Array.copyFromJavaArray(this.shot.rgba()),
			this.captionText.trim(), SmpGallery.server());
	}

	private org.teavm.jso.JSObject job;
	private org.teavm.jso.JSObject sharing;

	/** "Save to Photos" (iPhone / iPad): the share sheet with the full PNG; Save Image puts it in Photos. */
	private void save() {
		this.sharing = SmpGallery.share(this.shot.file());
	}

	/** The share sheet's answer (and that of a sheet opened by the armed second tap). */
	private void pollShare() {
		String late = SmpGallery.lateShare(this.shot.file());
		if (!late.isEmpty()) {
			this.shareAnswer(late);
		}
		if (this.sharing == null || !SmpGallery.finished(this.sharing)) {
			return;
		}
		String r = SmpGallery.result(this.sharing);
		this.sharing = null;
		this.shareAnswer(r);
	}

	private void shareAnswer(final String r) {
		switch (r) {
			case "saved" -> this.setStatus("Done.", false);
			case "cancel", "busy" -> {
			}
			case "wait" -> this.setStatus("One moment, still getting it ready: tap again.", false);
			case "denied" -> this.setStatus("Tap Save to Photos once more.", false);
			default -> this.setStatus("Can't save here: post it, then save it from the gallery.", true);
		}
	}

	@Override
	public void tick() {
		super.tick();
		this.poll();
	}

	/** Checked every tick and every frame (a frame always comes; whether screens tick here wasn't certain). */
	private void poll() {
		if (this.shot.file() != null) {
			this.pollShare();
		}
		if (this.job == null || !SmpGallery.finished(this.job)) {
			return;
		}
		int code = SmpGallery.status(this.job);
		String text = SmpGallery.text(this.job);
		this.job = null;
		this.busy = false;
		if (code == 200) {
			this.onClose();
			this.minecraft.gui.hud.getChat().addClientSystemMessage(SmpGallery.posted());
			return;
		}
		String why = errorOf(text);
		this.setStatus(code == 0 ? "Couldn't reach the server, try again." : why.isEmpty() ? "Couldn't post it (" + code + ")."
			: "Couldn't post it: " + why, true);
		this.rebuildWidgets();
	}

	private static String errorOf(final String json) {
		if (json == null) {
			return "";
		}
		int i = json.indexOf("\"error\"");
		int a = i < 0 ? -1 : json.indexOf('"', json.indexOf(':', i) + 1);
		int b = a < 0 ? -1 : json.indexOf('"', a + 1);
		return a >= 0 && b > a ? json.substring(a + 1, b) : "";
	}

	private void setStatus(final String text, final boolean error) {
		this.status = text;
		this.statusError = error;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);    // while posting too: removed() hands the upload to chat
	}

	@Override
	public void removed() {
		if (this.job != null) {                        // closed or replaced mid-upload: the answer still gets reported
			SmpGallery.orphan = this.job;
			this.job = null;
			this.busy = false;
		}
		if (this.textureReady) {
			this.minecraft.getTextureManager().release(PREVIEW);
			this.textureReady = false;
		}
		super.removed();
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		graphics.fill(0, 0, this.width, this.height, 0xC0050607);   // dim the world, chat and HUD behind the window
		if (this.job != null && SmpGallery.finished(this.job)
			|| this.sharing != null && SmpGallery.finished(this.sharing)) {
			this.minecraft.execute(this::poll);                     // handled on the game thread, not mid-render
		}
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 10, -1);
		boolean warn = this.shot.debugShown();
		int top = 24;
		int bottom = this.height - 28 - 26 - (warn ? 14 : 4) - (this.status.isEmpty() ? 0 : 12);
		float scale = Math.min((this.width - 40) / (float) this.tw, (bottom - top) / (float) this.th);
		int pw = Math.max(1, (int) (this.tw * Math.min(1f, scale)));
		int ph = Math.max(1, (int) (this.th * Math.min(1f, scale)));
		int px = (this.width - pw) / 2;
		if (this.textureReady && ph > 8) {
			graphics.fill(px - 1, top - 1, px + pw + 1, top + ph + 1, 0xFF4F7A52);
			graphics.blit(RenderPipelines.GUI_TEXTURED, PREVIEW, px, top, 0f, 0f, pw, ph, this.tw, this.th, this.tw, this.th);
		}
		int y = top + ph + 6;
		if (warn) {
			graphics.centeredText(this.font, Component.literal("F3 was open: your coordinates are in this picture"),
				this.width / 2, y, AMBER);
			y += 12;
		}
		if (!this.status.isEmpty()) {
			graphics.centeredText(this.font, Component.literal(this.status), this.width / 2, y, this.statusError ? RED : GREEN);
		}
	}
}
