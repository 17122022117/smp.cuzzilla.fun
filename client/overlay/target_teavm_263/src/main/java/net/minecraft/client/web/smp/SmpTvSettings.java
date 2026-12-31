// SMP: videos on TVs, yes or no, and how loud (asked once before the first one; Options › SMP Settings › TVs).
// Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

final class SmpTvSettings extends Screen {
	/** (YouTube's rules want its API Services named here, with both links) */
	private static final String[] WORDS = {"TVs here play videos from YouTube, in YouTube's own player.",
		"YouTube then sees your internet address, and may show ads,", "like on its own site. Without it you only see the title.",
		"This uses YouTube API Services: YouTube's terms and", "Google's privacy policy apply. We store only your answer."};
	private final Screen parent;
	private final int tv;                           // the TV that was clicked: its page comes next (0 = opened from the settings)

	SmpTvSettings(final Screen parent, final int tv) {
		super(Component.literal(tv != 0 ? "Watch videos on TVs?" : "TVs"));
		this.parent = parent;
		this.tv = tv;
		SmpTvNet.load();
	}

	/** Your own volume for TVs, 0-100 %. */
	static final class Volume extends AbstractSliderButton {
		Volume(final int x, final int y, final int w) {
			super(x, y, w, 20, Component.empty(), SmpTvNet.volume);
			this.updateMessage();
		}

		@Override
		protected void updateMessage() {
			int v = (int) Math.round(this.value * 100);
			this.setMessage(Component.literal(this.getWidth() < 90 ? (v == 0 ? "muted" : v + "%") : "TV volume: " + (v == 0 ? "muted" : v + "%")));
		}

		@Override
		protected void applyValue() {
			SmpTvNet.volume = this.value;
			SmpTvNet.pressed();
			SmpTvNet.save();
		}
	}

	private int textTop() {
		return Math.max(26, this.height / 2 - 76);
	}

	private void set(final int consent) {
		SmpTvNet.consent = consent;
		SmpTvNet.save();
		if (this.tv != 0) {
			this.minecraft.gui.setScreen(new SmpTvScreen(this.tv));
		} else {
			this.rebuildWidgets();
		}
	}

	private void links(final int x, final int y) {
		this.addRenderableWidget(Button.builder(Component.literal("YouTube's terms"), b -> open("https://www.youtube.com/t/terms")).bounds(x, y, 98, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Google privacy"), b -> open("https://policies.google.com/privacy")).bounds(x + 102, y, 98, 20).build());
	}

	@org.teavm.jso.JSBody(params = "url", script = "if (window.__smpOpen) { window.__smpOpen(url); }")
	static native void open(String url);

	@Override
	protected void init() {
		int x = this.width / 2 - 100, y = textTop() + WORDS.length * 11 + 10;
		if (this.tv != 0) {
			this.addRenderableWidget(Button.builder(Component.literal("Yes, play them"), b -> this.set(1)).bounds(x, y, 200, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("No, only titles"), b -> this.set(2)).bounds(x, y + 24, 200, 20).build());
			this.links(x, y + 48);
			return;
		}
		this.addRenderableWidget(Button.builder(Component.literal("Videos on TVs: " + (SmpTvNet.consent == 1 ? "ON" : "OFF")),
			b -> this.set(SmpTvNet.consent == 1 ? 2 : 1)).bounds(x, y, 200, 20).build());
		this.addRenderableWidget(new Volume(x, y + 24, 200));
		this.links(x, y + 48);
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).bounds(x, y + 72, 200, 20).build());
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);       // (closed without an answer: it is asked again at the next TV)
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		if (this.minecraft.level != null) {
			g.fill(0, 0, this.width, this.height, 0xB0050607);
		}
		super.extractRenderState(g, mouseX, mouseY, a);
		int y = textTop();
		g.centeredText(this.font, this.title, this.width / 2, y - 18, -1);
		for (int i = 0; i < WORDS.length; i++) {
			g.centeredText(this.font, SmpHudKit.fit(this.font, WORDS[i], this.width - 8), this.width / 2, y + i * 11, i < 3 ? SmpHudKit.TEXT : SmpHudKit.IRON);
		}
	}
}
