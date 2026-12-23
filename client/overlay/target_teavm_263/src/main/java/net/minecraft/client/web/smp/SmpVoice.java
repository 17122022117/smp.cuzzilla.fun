// SMP proximity voice for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.teavm.jso.JSBody;

/**
 * Proximity voice, game side (docs/QOL3-PLAN.md V). Everything audio lives in client/smp-voice.js (inlined into the
 * page): this class only tells it, every frame, where the camera is and where the other players' heads are (for 3D
 * panning), what the air between them is like (voice acoustics, owner 2026-12-10: underwater, caves, walls), and
 * bridges the Options → Voice screen to its settings.
 * Called from WebMain's frame loop (client/apply_smp.py anchored edit).
 */
public final class SmpVoice {
	private static boolean inWorld;
	private static int frameNo;
	/** Per other player: acoustics flags (1 underwater, 2 in a cave, 4 walls between us), refreshed every 5 frames. */
	private static final java.util.Map<String, Integer> flags = new java.util.HashMap<>();
	private static final double ACOUSTIC_RANGE = 52.0;

	private SmpVoice() {
	}

	public static void frame() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.level == null || mc.player == null || mc.gameRenderer == null) {
			if (inWorld) {
				pose(null);
				inWorld = false;
				SmpVoiceHud.update("");
				SmpVoiceTags.update("");
			}
			return;
		}
		inWorld = true;
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 c = cam.position();
		StringBuilder sb = new StringBuilder(160 + 48 * mc.level.players().size());
		sb.append("{\"me\":\"").append(json(mc.player.getScoreboardName()))
			.append("\",\"x\":").append(r(c.x)).append(",\"y\":").append(r(c.y)).append(",\"z\":").append(r(c.z))
			.append(",\"yaw\":").append(r(cam.yRot())).append(",\"pitch\":").append(r(cam.xRot()))
			.append(",\"fov\":").append(mc.options.fov().get())
			.append(",\"hidden\":").append(mc.gui.hud.isHidden())
			.append(",\"screen\":").append(mc.gui.screen() != null)
			.append(",\"typing\":").append(typing(mc))
			.append(",\"dead\":").append(mc.player.isDeadOrDying())
			.append(",\"lw\":").append(cam.getFluidInCamera() == FogType.WATER)
			.append(",\"lc\":").append(cave(mc, BlockPos.containing(c)))
			.append(",\"p\":[");
		boolean refresh = (frameNo++ % 5) == 0;
		Entity viewer = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
		boolean first = true;
		for (AbstractClientPlayer p : mc.level.players()) {
			if (p == mc.player) {
				continue;
			}
			if (!first) {
				sb.append(',');
			}
			first = false;
			String name = p.getScoreboardName();
			Integer f = flags.get(name);
			if (refresh || f == null) {
				f = acoustics(mc, viewer, c, p);
				flags.put(name, f);
			}
			sb.append("[\"").append(json(name)).append("\",").append(r(p.getX())).append(',')
				.append(r(p.getY() + p.getBbHeight())).append(',').append(r(p.getZ())).append(',').append(f).append(']');
		}
		sb.append("]}");
		String back = pose(sb.toString());                       // "own HUD \u0002 other players' marks"
		int cut = back.indexOf('\u0002');
		SmpVoiceHud.update(cut < 0 ? back : back.substring(0, cut));
		SmpVoiceTags.update(cut < 0 ? "" : back.substring(cut + 1));
		SmpVoiceHud.publish(mc);
	}

	/** Keys are text right now (chat, a sign, a book, an anvil or search box) or a key is being picked: no push-to-talk. */
	private static boolean typing(final Minecraft mc) {
		net.minecraft.client.gui.screens.Screen s = mc.gui.screen();
		return s != null && (s instanceof net.minecraft.client.gui.screens.ChatScreen
			|| s instanceof net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
			|| s instanceof net.minecraft.client.gui.screens.inventory.BookEditScreen
			|| s instanceof net.minecraft.client.gui.screens.options.controls.KeyBindsScreen
			|| org.lwjgl.sdl.SDLKeyboard.SDL_TextInputActive(mc.getWindow().handle()));
	}

	/** Deep and dark enough to echo: below sea level with (almost) no sky light. A house is not a cave. */
	private static boolean cave(final Minecraft mc, final BlockPos at) {
		return at.getY() < 60 && mc.level.getBrightness(LightLayer.SKY, at) <= 2;
	}

	private static int acoustics(final Minecraft mc, final Entity viewer, final Vec3 cam, final AbstractClientPlayer p) {
		Vec3 eye = p.getEyePosition();
		if (eye.distanceToSqr(cam) > ACOUSTIC_RANGE * ACOUSTIC_RANGE) {
			return 0;                                         // out of earshot anyway: no clip walk
		}
		int f = 0;
		if (p.isEyeInFluid(FluidTags.WATER)) {
			f |= 1;
		}
		if (cave(mc, BlockPos.containing(eye))) {
			f |= 2;
		}
		HitResult hit = mc.level.clip(new ClipContext(cam, eye, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, viewer));
		if (hit.getType() == HitResult.Type.BLOCK && hit.getLocation().distanceToSqr(eye) > 0.36) {
			f |= 4;
		}
		return f;
	}

	private static String r(final double v) {
		return Double.toString(Math.round(v * 100.0) / 100.0);
	}

	/** Hands the pose over; returns what the HUD should show (SmpVoiceHud.update, "" on phones and outside a world), then
	 * \u0002 and the other players' marks beside their name tags (SmpVoiceTags.update). */
	@JSBody(params = {"s"}, script = "if (!window.__smpVoice) { return ''; } var r = window.__smpVoice.pose(s);"
		+ " return typeof r === 'string' ? r : '';")
	private static native String pose(String s);

	// ------------------------------------------------------------------ settings bridge (SmpVoiceScreen)

	@JSBody(params = {"k"}, script = "try { var v = window.__smpVoice ? window.__smpVoice.get(k) : null;"
		+ " return v === null || v === undefined ? '' : String(v); } catch (e) { return ''; }")
	static native String get(String key);

	@JSBody(params = {"k", "v"}, script = "if (window.__smpVoice) { window.__smpVoice.set(k, v); }")
	static native void set(String key, String value);

	/** Mic input level 0..1 (for the activation threshold meter); 0 without a mic. */
	@JSBody(script = "return window.__smpVoice ? window.__smpVoice.level() : 0;")
	static native double level();

	/** "talking", "idle", "muted", "deafened", "nomic", "off". */
	@JSBody(script = "return window.__smpVoice ? window.__smpVoice.state() : 'off';")
	static native String state();

	/** Ask for the microphone now (a click in the screen is the user gesture browsers want). */
	@JSBody(script = "if (window.__smpVoice) { window.__smpVoice.askMic(); }")
	static native void askMic();

	/** Options: "SMP Settings..." opens a small hub (one button slot in the vanilla Options grid). */
	public static LayoutElement optionsButton(final Screen parent) {
		return Button.builder(Component.literal("SMP Settings..."),
			b -> Minecraft.getInstance().gui.setScreen(new SmpVoiceScreen.Hub(parent))).width(150).build();
	}

	/** A name inside a JSON string: quotes, backslashes and control characters escaped (an NPC can be called anything). */
	static String json(final String s) {
		StringBuilder b = new StringBuilder(s.length() + 8);
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"' || c == '\\') {
				b.append('\\').append(c);
			} else if (c < 0x20) {
				b.append(String.format("\\u%04x", (int) c));
			} else {
				b.append(c);
			}
		}
		return b.toString();
	}
}
