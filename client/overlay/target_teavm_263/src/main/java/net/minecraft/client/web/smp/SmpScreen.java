// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Replaces the title screen, server list, disconnect screen and every other "outside the SMP" screen.
 * Only Reconnect and Options. Auto-(re)connects when the server was unreachable; waits for the player after a
 * kick or a deliberate disconnect.
 */
public final class SmpScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int RED = -43691;
	private static final int[] BACKOFF_SECONDS = {3, 10, 20, 30, 60};
	/** smp.cuzzilla.fun wordmark in the brand colours (docs/BRANDING.md): SMP. glow, CUZZILLA text, .FUN iron. */
	private static final Component WORDMARK = Component.empty()
		.append(Component.literal("SMP.").withColor(0x8FD19E))
		.append(Component.literal("CUZZILLA").withColor(0xE9ECEF))
		.append(Component.literal(".FUN").withColor(0x9AA3A8));
	private static int failures;

	/** LoadingOverlay.webLogo: the wordmark, centred, about as wide as Mojang's logo was. */
	public static void loadingWordmark(final net.minecraft.client.gui.GuiGraphicsExtractor g, final int cx, final int cy,
			final int height, final float alpha) {
		try {
			net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
			int w = mc.font.width(WORDMARK);
			if (w <= 0) {
				return;                          // fonts not loaded yet (first boot: the page's own splash covers it)
			}
			float scale = Math.max(1f, (height * 3.2f) / w);
			int a = Math.round(Math.max(0, Math.min(1, alpha)) * 255);
			if (a < 8) {
				return;
			}
			g.pose().pushMatrix();
			g.pose().translate(cx - w * scale / 2f, cy - 4 * scale);
			g.pose().scale(scale, scale);
			g.text(mc.font, WORDMARK.getVisualOrderText(), 0, 0, (a << 24) | 0xFFFFFF, false);
			g.pose().popMatrix();
		} catch (Throwable t) {
			System.out.println("[smp] loading wordmark: " + t);
		}
	}

	private final Component status;
	private final boolean error;
	private boolean auto;
	private boolean first;                 // the start's own connecting screen
	private int countdownTicks;

	private SmpScreen(final Component status, final boolean error, final boolean auto, final int delaySeconds) {
		super(Component.literal("smp.cuzzilla.fun"));
		this.status = status;
		this.error = error;
		this.auto = auto;
		this.countdownTicks = Math.max(1, delaySeconds * 20);
	}

	/** First boot (no quick-play) or anything odd before ever joining: connect right away. */
	static SmpScreen connecting() {
		SmpScreen s = new SmpScreen(Component.literal("Connecting to smp.cuzzilla.fun…"), false, true, 0);
		s.first = true;
		return s;
	}

	/** Couldn't reach / was dropped before joining (server restarting, network): retry with backoff. */
	static SmpScreen failed(final Component why) {
		// banned / not in the Discord / season not open / login ran out: say so and stop retrying (forever, before)
		String reason = refusal(SmpLock.serverAddress());
		if (reason != null) {
			failures = 0;
			return stopped(Component.literal(reason));
		}
		int delay = BACKOFF_SECONDS[Math.min(failures, BACKOFF_SECONDS.length - 1)];
		failures++;
		return new SmpScreen(why, true, true, delay);
	}

	/** Kicked, or left via the pause menu: show why and wait for Reconnect. */
	static SmpScreen stopped(final Component why) {
		return new SmpScreen(why, false, false, 0);
	}

	/** The player landed here with a Reconnect button to press, not the start on its way in (SmpMenu: a picture). Cancel on
	 *  the first connecting screen comes back here too. */
	boolean isReconnect() {
		return !this.first || !this.auto;
	}

	static void resetBackoff() {
		failures = 0;
	}

	@Override
	protected void init() {
		int x = this.width / 2 - 100;
		int y = this.height / 2 + 24;
		this.addRenderableWidget(Button.builder(Component.literal("Reconnect"), b -> this.connectNow()).bounds(x, y, 200, 20).build());
		this.addRenderableWidget(Button.builder(Component.translatable("menu.options"),
			b -> this.minecraft.gui.setScreen(new OptionsScreen(this, this.minecraft.options))).bounds(x, y + 24, 200, 20).build());
	}

	private void connectNow() {
		this.auto = false; // coming back here (e.g. Cancel on the connect screen) must not loop
		String address = SmpLock.serverAddress();
		ServerData data = new ServerData("smp.cuzzilla.fun", address, ServerData.Type.OTHER);
		ConnectScreen.startConnecting(this, this.minecraft, ServerAddress.parseString(address), data, false, null);
	}

	@Override
	public void tick() {
		if (this.auto && --this.countdownTicks <= 0) {
			this.connectNow();
		}
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return false;
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		int cx = this.width / 2;
		int y = this.height / 2 - 64;
		graphics.pose().pushMatrix();
		graphics.pose().translate(cx, y);
		graphics.pose().scale(2.0F, 2.0F);
		graphics.centeredText(this.font, WORDMARK, 0, 0, -1);
		graphics.pose().popMatrix();
		y += 28;
		List<FormattedCharSequence> lines = this.font.split(this.status, Math.min(this.width - 40, 320));
		for (int i = 0; i < Math.min(lines.size(), 5); i++) {
			graphics.centeredText(this.font, lines.get(i), cx, y, this.error ? RED : GREY);
			y += 10;
		}
		if (this.auto) {
			int seconds = Math.max(1, (this.countdownTicks + 19) / 20);
			graphics.centeredText(this.font, Component.literal("Retrying in " + seconds + "s"), cx, this.height / 2 + 8, GREY);
		}
		String credit = "Powered by webcraft (github.com/chiikabu/webcraft)";
		int x = SmpTouch.keyboardButton(this.width) + 2;           // on touch screens: beside that button, not under it
		graphics.text(this.font, x + this.font.width(credit) <= this.width ? credit : "Powered by webcraft", x, this.height - 10, GREY);
	}

	/** The gateway's reason when it would refuse this connection (null = transient: keep retrying). Small and rare
	 *  (only after a failed connect), so a synchronous request is fine here. */
	@org.teavm.jso.JSBody(params = "server", script = "try { var p = '/connect';"
		+ " try { p = new URL(server).pathname; } catch (e) {}"
		+ " var x = new XMLHttpRequest(); x.open('GET', '/connect-status?path=' + encodeURIComponent(p), false); x.send();"
		+ " if (x.status !== 200) { return null; } var d = JSON.parse(x.responseText);"
		+ " return d && d.ok === false && typeof d.reason === 'string' ? d.reason : null; } catch (e) { return null; }")
	private static native String refusal(String server);
}
