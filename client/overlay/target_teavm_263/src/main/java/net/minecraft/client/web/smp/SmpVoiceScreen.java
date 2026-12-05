// SMP proximity voice for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Options → Skins & Voice... → Voice...: how this player talks (owner: players choose). Settings live in this browser
 * (localStorage, through client/smp-voice.js): on/off, mode (push-to-talk / voice activation / always on), the
 * push-to-talk, mute and deafen keys, mic + voice volume, the activation threshold (with a live mic meter).
 */
public final class SmpVoiceScreen extends Screen {
	private static final int GREY = -6250336;
	private static final int GREEN = -7351906;    // brand glow #8fd19e
	private static final int RED = -4173747;      // brand blood #c0504d

	private final Screen parent;
	private String waitingFor;                     // key setting being rebound, or null

	public SmpVoiceScreen(final Screen parent) {
		super(Component.literal("Voice"));
		this.parent = parent;
	}

	/** The "Skins & Voice..." hub. */
	public static final class Hub extends Screen {
		private final Screen parent;

		public Hub(final Screen parent) {
			super(Component.literal("Skins & Voice"));
			this.parent = parent;
		}

		@Override
		protected void init() {
			int x = this.width / 2 - 100;
			this.addRenderableWidget(Button.builder(Component.literal("Skins..."),
				b -> this.minecraft.gui.setScreen(new SmpSkinScreen(this))).bounds(x, this.height / 2 - 34, 200, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Voice..."),
				b -> this.minecraft.gui.setScreen(new SmpVoiceScreen(this))).bounds(x, this.height / 2 - 10, 200, 20).build());
			this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
				.bounds(x, this.height / 2 + 24, 200, 20).build());
		}

		@Override
		public void onClose() {
			this.minecraft.gui.setScreen(this.parent);
		}

		@Override
		public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
			super.extractRenderState(graphics, mouseX, mouseY, a);
			graphics.centeredText(this.font, this.title, this.width / 2, 15, -1);
		}
	}

	private static String modeLabel(final String m) {
		return switch (m) {
			case "vad" -> "Voice activation";
			case "always" -> "Always on";
			default -> "Push-to-talk";
		};
	}

	private static String keyLabel(final String code) {
		if (code == null || code.isEmpty()) {
			return "none";
		}
		return code.startsWith("Key") ? code.substring(3) : code.startsWith("Digit") ? code.substring(5) : code;
	}

	private double num(final String key, final double def) {
		try {
			return Double.parseDouble(SmpVoice.get(key));
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private final class Slider extends AbstractSliderButton {
		private final String key;
		private final String label;
		private final double max;

		Slider(final int x, final int y, final String key, final String label, final double max, final double value) {
			super(x, y, 150, 20, Component.empty(), value / max);
			this.key = key;
			this.label = label;
			this.max = max;
			this.updateMessage();
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.literal(this.label + ": " + Math.round(this.value * this.max * 100) + "%"));
		}

		@Override
		protected void applyValue() {
			SmpVoice.set(this.key, Double.toString(this.value * this.max));
		}
	}

	@Override
	protected void init() {
		int l = this.width / 2 - 155, r = this.width / 2 + 5, y = 36;
		boolean on = !"false".equals(SmpVoice.get("on"));
		String mode = SmpVoice.get("mode");
		this.addRenderableWidget(Button.builder(Component.literal("Voice chat: " + (on ? "ON" : "OFF")), b -> {
			SmpVoice.set("on", on ? "false" : "true");
			if (!on) {
				SmpVoice.askMic();
			}
			this.rebuildWidgets();
		}).bounds(l, y, 150, 20).build());
		this.addRenderableWidget(Button.builder(Component.literal("Talk: " + modeLabel(mode)), b -> {
			String next = "ptt".equals(mode) || mode.isEmpty() ? "vad" : "vad".equals(mode) ? "always" : "ptt";
			SmpVoice.set("mode", next);
			if (!"ptt".equals(next)) {
				SmpVoice.askMic();
			}
			this.rebuildWidgets();
		}).bounds(r, y, 150, 20).build());
		y += 24;
		this.keyButton(l, y, "pttKey", "Push-to-talk");
		this.keyButton(r, y, "muteKey", "Mute");
		y += 24;
		this.keyButton(l, y, "deafenKey", "Deafen");
		this.addRenderableWidget(Button.builder(Component.literal("Test microphone"), b -> SmpVoice.askMic())
			.bounds(r, y, 150, 20).build());
		y += 24;
		this.addRenderableWidget(new Slider(l, y, "micVol", "Mic volume", 2.0, this.num("micVol", 1.0)));
		this.addRenderableWidget(new Slider(r, y, "voiceVol", "Voice volume", 2.0, this.num("voiceVol", 1.0)));
		y += 24;
		this.addRenderableWidget(new Slider(l, y, "threshold", "Activation level", 0.2, this.num("threshold", 0.02)));
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
			.bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());
	}

	private void keyButton(final int x, final int y, final String key, final String label) {
		boolean waiting = key.equals(this.waitingFor);
		this.addRenderableWidget(Button.builder(Component.literal(label + ": " + (waiting ? "> press a key <" : keyLabel(SmpVoice.get(key)))), b -> {
			this.waitingFor = key;
			SmpVoice.set("rebind", key);           // smp-voice.js takes the next key press (browser key codes)
			this.rebuildWidgets();
		}).bounds(x, y, 150, 20).build());
	}

	@Override
	public void tick() {
		super.tick();
		if (this.waitingFor != null && SmpVoice.get("rebind").isEmpty()) {
			this.waitingFor = null;
			this.rebuildWidgets();
		}
	}

	@Override
	public void onClose() {
		SmpVoice.set("rebind", "");
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, this.title, this.width / 2, 15, -1);
		String st = SmpVoice.state();
		double lvl = SmpVoice.level();
		int barX = this.width / 2 + 5, barY = 36 + 24 * 4 + 6, barW = 150;
		graphics.fill(barX, barY, barX + barW, barY + 8, 0xFF202326);
		int fillW = (int) Math.min(barW, lvl * barW * 5);
		int thr = (int) Math.min(barW, this.num("threshold", 0.02) * barW * 5);
		graphics.fill(barX, barY, barX + fillW, barY + 8, lvl >= this.num("threshold", 0.02) ? GREEN : GREY);
		graphics.fill(barX + thr, barY - 2, barX + thr + 1, barY + 10, -1);
		String line = switch (st) {
			case "nomic" -> "No microphone: allow it in the browser (lock icon in the address bar), then Test microphone.";
			case "off" -> "Voice chat is off.";
			case "muted" -> "You're muted.";
			case "deafened" -> "You're deafened (you hear nobody and nobody hears you).";
			case "talking" -> "You're talking.";
			default -> "Ready. Players within 48 blocks hear you; voices come from where people stand.";
		};
		graphics.centeredText(this.font, Component.literal(line), this.width / 2, this.height - 56,
			"nomic".equals(st) ? RED : "talking".equals(st) ? GREEN : GREY);
	}
}
