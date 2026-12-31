// SMP proximity voice for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Options → SMP Settings... → Voice...: how this player talks (owner: players choose). Settings live in this browser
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

	/** The "SMP Settings..." hub. */
	public static final class Hub extends Screen {
		private final Screen parent;

		public Hub(final Screen parent) {
			super(Component.literal("SMP Settings"));
			this.parent = parent;
		}

		@Override
		protected void init() {
			int x = this.width / 2 - 100;
			// on a short GUI (phones at GUI scale 3) the column moves up and tightens, never over the title (COVL-14)
			this.install = SmpFullscreen.canInstall();             // one row more while the browser offers the app
			int rows = this.install ? 8 : 7, credit = this.install && SmpCarPack.present() ? 21 : 0;
			int step = Math.max(21, Math.min(24, (this.height - 30 - 24 - credit) / rows));
			int top = Math.max(28, Math.min(this.height / 2 - (this.install ? 82 : 70), this.height - 26 - (rows - 1) * step - 6 - credit));
			this.addRenderableWidget(Button.builder(Component.literal("Skins..."),
				b -> this.minecraft.gui.setScreen(new SmpSkinScreen(this))).bounds(x, top, 200, 20).build());
			this.addRenderableWidget(Button.builder(Component.literal("Voice..."),
				b -> this.minecraft.gui.setScreen(new SmpVoiceScreen(this))).bounds(x, top + step, 200, 20).build());
			Button schem = this.addRenderableWidget(Button.builder(Component.literal("Schematics..."),
				b -> this.minecraft.gui.setScreen(new SmpSchematicScreen(this))).bounds(x, top + 2 * step, 200, 20).build());
			schem.active = this.minecraft.level != null;            // a guide needs a world to stand in
			this.addRenderableWidget(Button.builder(Component.literal("Map, waypoints & HUD..."),
				b -> this.minecraft.gui.setScreen(new SmpHudScreen(this))).bounds(x, top + 3 * step, 200, 20).build());
			Button friends = this.addRenderableWidget(Button.builder(Component.literal("Friends..."),
				b -> this.minecraft.gui.setScreen(new SmpFriendsScreen(this))).bounds(x, top + 4 * step, 200, 20).build());
			friends.active = SmpFriends.on();                        // the season worlds only
			this.addRenderableWidget(Button.builder(Component.literal("TVs..."),
				b -> this.minecraft.gui.setScreen(new SmpTvSettings(this, 0))).bounds(x, top + 5 * step, 200, 20).build());
			if (this.install) {
				this.addRenderableWidget(Button.builder(Component.literal("Install app..."), b -> SmpFullscreen.askInstall())
					.tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal("smp.cuzzilla.fun in its own window, with its own icon")))
					.bounds(x, top + 6 * step, 200, 20).build());
			}
			this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
				.bounds(x, top + (rows - 1) * step + 6, 200, 20).build());
		}

		private boolean install;

		@Override
		public void tick() {
			super.tick();
			if (this.install != SmpFullscreen.canInstall()) {       // offered late, installed, or turned down
				this.rebuildWidgets();
			}
		}

		@Override
		public void onClose() {
			this.minecraft.gui.setScreen(this.parent);
		}

		@Override
		public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
			super.extractRenderState(graphics, mouseX, mouseY, a);
			graphics.centeredText(this.font, this.title, this.width / 2, 15, -1);
			if (SmpCarPack.present()) {                          // a condition of the authors' permission: always credited
				int y = this.height - 21;
				graphics.centeredText(this.font, "Cars: Immersive Vehicles by DonBruce64, Mr_Mulle and the", this.width / 2, y, GREY);
				graphics.centeredText(this.font, "Immersive Vehicles team, used with their permission", this.width / 2, y + 10, GREY);
			}
		}
	}

	/** Per-player volume (only for you): everyone near you, nearest first, a 0-200% slider each (0 = muted). */
	public static final class People extends Screen {
		private static final int ROWS = 6;
		private final Screen parent;
		private int page;

		public People(final Screen parent) {
			super(Component.literal("People nearby"));
			this.parent = parent;
		}

		private static java.util.List<String> nearby() {
			java.util.List<String> out = new java.util.ArrayList<>();
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([A-Za-z0-9_]{1,16})\"").matcher(SmpVoice.get("nearby"));
			while (m.find()) {
				out.add(m.group(1));
			}
			return out;
		}

		private final class Vol extends AbstractSliderButton {
			private final String name;

			Vol(final int x, final int y, final String name, final double v) {
				super(x, y, 200, 20, Component.empty(), v / 2.0);
				this.name = name;
				this.updateMessage();
			}

			@Override
			protected void updateMessage() {
				int pct = (int) Math.round(this.value * 200);
				this.setMessage(Component.literal(this.name + ": " + (pct == 0 ? "muted" : pct + "%")));
			}

			@Override
			protected void applyValue() {
				SmpVoice.set("vol:" + this.name, Double.toString(this.value * 2.0));
			}
		}

		@Override
		protected void init() {
			java.util.List<String> names = nearby();
			int pages = Math.max(1, (names.size() + ROWS - 1) / ROWS);
			this.page = Math.min(this.page, pages - 1);
			int x = this.width / 2 - 100, y = 40;
			for (int i = this.page * ROWS; i < Math.min(names.size(), (this.page + 1) * ROWS); i++) {
				double v;
				try {
					v = Double.parseDouble(SmpVoice.get("vol:" + names.get(i)));
				} catch (NumberFormatException e) {
					v = 1.0;
				}
				this.addRenderableWidget(new Vol(x, y, names.get(i), v));
				y += 24;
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
			this.addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> this.rebuildWidgets())
				.bounds(this.width / 2 - 100, this.height - 52, 98, 20).build());
			this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose())
				.bounds(this.width / 2 + 2, this.height - 52, 98, 20).build());
		}

		@Override
		public void onClose() {
			this.minecraft.gui.setScreen(this.parent);
		}

		@Override
		public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float a) {
			super.extractRenderState(graphics, mouseX, mouseY, a);
			graphics.centeredText(this.font, this.title, this.width / 2, 15, -1);
			if (nearby().isEmpty()) {
				graphics.centeredText(this.font, Component.literal("Nobody within voice range right now."), this.width / 2, 60, GREY);
			} else {
				graphics.centeredText(this.font, Component.literal("Only you hear the change. 0 mutes someone just for you."),
					this.width / 2, this.height - 70, GREY);
			}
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
		int l = this.width / 2 - 155, r = this.width / 2 + 5, y = 30;                // rows 22 apart: seven rows + the status line fit a 240-high GUI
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
		y += 22;
		this.keyButton(l, y, "pttKey", "Push-to-talk");
		this.keyButton(r, y, "muteKey", "Mute");
		y += 22;
		this.keyButton(l, y, "deafenKey", "Deafen");
		this.addRenderableWidget(Button.builder(Component.literal("Test microphone"), b -> SmpVoice.askMic())
			.bounds(r, y, 150, 20).build());
		y += 22;
		this.addRenderableWidget(new Slider(l, y, "micVol", "Mic volume", 2.0, this.num("micVol", 1.0)));
		this.addRenderableWidget(new Slider(r, y, "voiceVol", "Voice volume", 2.0, this.num("voiceVol", 1.0)));
		y += 22;
		this.addRenderableWidget(new Slider(l, y, "threshold", "Activation level", 0.2, this.num("threshold", 0.02)));
		y += 22;                                             // right of the slider: the mic meter (extractRenderState; COVL-7)
		this.addRenderableWidget(Button.builder(Component.literal("People nearby..."),
			b -> this.minecraft.gui.setScreen(new People(this))).bounds(r, y, 150, 20).build());
		// voice acoustics (owner 2026-12-10): caves echo, water and walls muffle, the edge of range crackles
		boolean acoustics = !"false".equals(SmpVoice.get("acoustics"));
		this.addRenderableWidget(Button.builder(Component.literal("Acoustics: " + (acoustics ? "ON" : "OFF")), b -> {
			SmpVoice.set("acoustics", acoustics ? "false" : "true");
			this.rebuildWidgets();
		}).tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
			"Voices echo in caves, sound muffled underwater and through walls, and crackle at the edge of range")))
			.bounds(l, y, 150, 20).build());
		y += 22;                                             // hand radios (owner 2026-12-21): calls have their own volume
		this.addRenderableWidget(new Slider(l, y, "radioVol", "Radio volume", 2.0, this.num("radioVol", 1.0)));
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
		int barX = this.width / 2 + 5, barY = 30 + 22 * 4 + 6, barW = 150;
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

	@Override
	protected void rebuildWidgets() {          // the clicked (now removed) button must not keep focus: Enter would press it (COVL-9)
		super.rebuildWidgets();
		SmpHud.unfocusLater(this);
	}
}
