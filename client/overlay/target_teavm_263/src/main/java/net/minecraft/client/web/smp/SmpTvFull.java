// SMP: a TV's picture over the whole window, with one bar under it. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

/**
 * The player lies in front of the canvas (SmpTv.full), nothing of ours over it; this screen is only the bar and the black
 * around it. The chat key opens the chat beside a smaller picture, voice goes on. Esc, the same key, a hit, or leaving end it.
 */
final class SmpTvFull extends Screen {
	static final int BAR = 26;

	SmpTvFull() {
		super(Component.literal("TV"));
	}

	private boolean again;

	private static boolean offers() {
		return SmpTvNet.stands() || SmpTvNet.gaveUp();
	}

	@Override
	public void tick() {
		super.tick();
		if (this.again != offers()) {
			this.rebuildWidgets();                       // "Try again" comes and goes
		}
	}

	@Override
	protected void init() {
		this.again = offers();
		int y = this.height - BAR + 3, leave = 54, vol = Math.min(80, this.width / 5);
		this.addRenderableWidget(Button.builder(Component.literal("Leave"), b -> SmpTv.closeFull()).bounds(this.width - leave - 3, y, leave, 20).build());
		this.addRenderableWidget(new SmpTvSettings.Volume(this.width - leave - vol - 6, y, vol));
		this.addRenderableWidget(Button.builder(Component.literal("Chat"), b -> this.chat()).bounds(this.width - leave - vol - 43, y, 34, 20).build());
		if (this.again) {      // (in the bar, never over the picture: an ad has its own buttons there)
			this.addRenderableWidget(Button.builder(Component.literal("Try again"), b -> SmpTvNet.again()).bounds(this.width - leave - vol - 103, y, 57, 20).build());
		}
	}

	private void chat() {
		this.minecraft.gui.setScreen(new ChatScreen("", false));
	}

	@Override
	public boolean keyPressed(final KeyEvent e) {
		if (SmpTv.keyFull != null && SmpTv.keyFull.matches(e)) {
			SmpTv.closeFull();
			return true;
		}
		if (this.minecraft.options.keyChat.matches(e)) {
			this.minecraft.execute(this::chat);          // (after this key press: its letter isn't typed into the chat)
			return true;
		}
		return super.keyPressed(e);
	}

	@Override
	public void onClose() {
		SmpTv.closeFull();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float a) {
		g.fill(0, 0, this.width, this.height, 0xFF000000);
		super.extractRenderState(g, mouseX, mouseY, a);
		long now = System.currentTimeMillis();
		SmpTvNet.Tv t = SmpTvNet.playing;
		int room = this.width - 54 - Math.min(80, this.width / 5) - 54 - (this.again ? 60 : 0), y = this.height - BAR + 9;
		String line;
		int color = SmpHudKit.TEXT;
		if (now - SmpTvNet.chatAt < 8000 && SmpTvNet.chatAt >= SmpTvNet.newsAt) {
			line = SmpTvNet.chat;
		} else if (now - SmpTvNet.newsAt < 5000) {
			line = SmpTvNet.news;
			color = SmpHudKit.GLOW;
		} else if (t == null) {
			line = "that was the last one";
			color = SmpHudKit.IRON;
		} else if (!SmpTvNet.why().isEmpty()) {
			line = SmpTvNet.needsTap ? "tap the picture to start it" : SmpTvNet.whyOnPage();
			color = SmpHudKit.EMBER;
		} else {
			line = SmpTvScreen.time(t.position()) + (t.length > 0 ? " / " + SmpTvScreen.time(t.length) : "") + "  " + t.title;
		}
		int left = SmpFullscreen.touchOnly() ? this.width * 13 / 200 + 2 : 6;     // (a phone's keyboard button sits in that corner)
		g.text(this.font, SmpHudKit.fit(this.font, line, room - left), left, y, color);
		if (t != null && t.length > 0) {
			int w = (int) (this.width * Math.min(1, t.position() / (double) t.length));
			g.fill(0, this.height - BAR, this.width, this.height - BAR + 1, 0xFF26312B);
			g.fill(0, this.height - BAR, w, this.height - BAR + 1, SmpHudKit.GLOW);
		}
	}
}
