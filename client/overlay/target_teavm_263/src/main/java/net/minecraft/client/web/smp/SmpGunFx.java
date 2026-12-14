package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import org.joml.Quaternionf;

/**
 * Guns: how a shot feels (docs/GUNS-PLAN.md § Design pillars 1). Camera recoil (a kick spread over a few frames, then
 * most of it settles back), the view model's kick, ADS zoom, the hitmarker / headshot / kill confirm the server
 * answers with, and the ammo counter. Numbers per gun come from the server's spec table (SmpGunNet.num).
 */
final class SmpGunFx {
	private static float kickLeftPitch, kickLeftYaw;   // degrees still to apply to the camera this burst
	private static float recoverPitch;                 // degrees to give back once firing stops
	private static float modelKick;                    // 0..1, decays
	private static long lastShot;
	private static long markerUntil;
	private static int markerKind;                     // 1 hit, 2 head, 3 kill
	/** ADS: the view zooms by the gun's zoom (server spec, else TaCZ's iron_zoom) ... */
	private static final java.util.function.DoubleUnaryOperator FOV = fov -> fov / zoomNow();
	/** ... and the mouse slows by the same factor, so a flick covers the same part of the screen (CoD's 1:1 ADS). */
	private static final java.util.function.DoubleUnaryOperator SENS = sens -> sens / zoomNow();

	private static double zoomNow() {
		float a = SmpGuns.aimProgress();
		if (a <= 0) {
			return 1;
		}
		SmpGuns.Gun g = SmpGuns.current();
		double z = g != null ? SmpGunNet.num(g.id, "zoom", SmpGuns.ironZoom()) : 1;
		return 1 + (z - 1) * a;
	}

	private SmpGunFx() {
	}

	/** A predicted shot: vertical kick (+ a little random yaw), less while aiming down sights. */
	static void recoil(final String gun, final float aim) {
		float v = SmpGunNet.num(gun, "recoil_v", 1.2f) * (1 - 0.35f * aim);
		float h = SmpGunNet.num(gun, "recoil_h", 0.4f) * (1 - 0.35f * aim);
		kickLeftPitch += v;
		kickLeftYaw += (float) ((Math.random() * 2 - 1) * h);
		modelKick = Math.min(1, modelKick + 0.6f);
		lastShot = System.currentTimeMillis();
	}

	static void frame(final float dt) {
		Minecraft mc = Minecraft.getInstance();
		// set every frame: webcraft's mod loader may reset them (mods are locked out, so they're ours)
		Camera.webFovModifier = FOV;
		net.minecraft.client.MouseHandler.webTurnSensitivityHook = SENS;
		if (mc.player == null) {
			return;
		}
		// the kick arrives over ~60 ms (snappy, not a teleport), most of it settles back after the burst
		float step = Math.min(1, dt * 18);
		float dp = kickLeftPitch * step, dy = kickLeftYaw * step;
		kickLeftPitch -= dp;
		kickLeftYaw -= dy;
		recoverPitch += dp * 0.7f;
		if (System.currentTimeMillis() - lastShot > 140 && recoverPitch > 0.01f) {
			float back = recoverPitch * Math.min(1, dt * 7);
			recoverPitch -= back;
			dp -= back;
		}
		if (dp != 0 || dy != 0) {
			mc.player.turn(dy / 0.15, -dp / 0.15);   // Entity.turn scales by 0.15 (mouse units)
		}
		modelKick *= (float) Math.pow(0.0005, dt);  // gone in ~0.3 s
	}

	/** The view model's kick: back and up, then home. */
	static void applyViewModel(final PoseStack ps) {
		if (modelKick > 0.001f) {
			ps.translate(0, 0, 0.06f * modelKick);
			ps.rotate(new Quaternionf().rotationX((float) Math.toRadians(2.5f * modelKick)));
		}
	}

	/** Server answer to one of our shots: 0 miss, 1 hit, 2 headshot, 3 kill. */
	static void confirm(final int seq, final byte kind, final float damage) {
		if (kind <= 0) {
			return;
		}
		markerKind = kind;
		markerUntil = System.currentTimeMillis() + (kind == 3 ? 600 : 250);
		String s = kind == 3 ? "smpguns:kill" : kind == 2 ? "smpguns:head_hit" : "smpguns:flesh_hit";
		try {
			Minecraft.getInstance().getSoundManager().play(
				SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(Identifier.parse(s)), 1f, kind == 3 ? 1f : 0.7f));
		} catch (Throwable t) {
			System.out.println("[smp] gun confirm sound: " + t);
		}
	}

	/**
	 * The ammo panel, bottom right (CoD-style): the gun's silhouette, a thin divider, the magazine as a big
	 * three-digit number (leading zeros dimmed, red when low), the reserve small above it, the fire mode below.
	 */
	private static void ammoPanel(final GuiGraphicsExtractor g, final Minecraft mc, final SmpGuns.Gun gun, final int w, final int h) {
		int mag = SmpGunNet.ammo(gun.id), max = (int) SmpGunNet.num(gun.id, "mag", 30), res = SmpGunNet.reserve(gun.id);
		boolean low = mag <= Math.max(1, max / 4);
		int right = w - 10, base = h - 12;
		// magazine: 3 digits at 2x, dimmed leading zeros
		String digits = String.format(java.util.Locale.ROOT, "%03d", Math.min(999, Math.max(0, mag)));
		int lead = 0;
		while (lead < 2 && digits.charAt(lead) == '0') {
			lead++;
		}
		int numW = mc.font.width(digits) * 2;
		int nx = right - numW, ny = base - 18;
		g.pose().pushMatrix();
		g.pose().translate(nx, ny);
		g.pose().scale(2f, 2f);
		int bright = low ? 0xFFFF5A4A : 0xFFFFFFFF;
		g.text(mc.font, digits.substring(0, lead), 0, 0, 0x66FFFFFF, false);
		g.text(mc.font, digits.substring(lead), mc.font.width(digits.substring(0, lead)), 0, bright, false);
		g.pose().popMatrix();
		// reserve above the number's right end, fire mode + gun name under it
		String r = res >= 999 ? "∞" : String.valueOf(res);
		g.text(mc.font, r, right - mc.font.width(r), ny - 9, 0xFFB8B8B8, false);
		String mode = (SmpGunNet.isAuto(gun.id) ? "AUTO" : "SEMI") + "  " + SmpGunNet.name(gun.id).toUpperCase(java.util.Locale.ROOT);
		g.pose().pushMatrix();
		g.pose().translate(right - mc.font.width(mode) * 0.6f, base + 2);
		g.pose().scale(0.6f, 0.6f);
		g.text(mc.font, mode, 0, 0, 0xFFB8B8B8, false);
		g.pose().popMatrix();
		// divider + the gun's silhouette (TaCZ hud picture, 180 x 60)
		int dx = nx - 6;
		g.fill(dx, ny - 9, dx + 1, base + 6, 0x90FFFFFF);
		int iw = 66, ih = 22;
		g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, gun.hud, dx - 6 - iw, ny - 2, 0f, 0f, iw, ih, 180, 60, 180, 60);
		if (mag == 0) {
			String t = "RELOAD";
			g.text(mc.font, t, (w - mc.font.width(t)) / 2, h / 2 + 14, 0xFFFF5A4A, true);
		} else if (low) {
			String t = "LOW AMMO";
			g.text(mc.font, t, (w - mc.font.width(t)) / 2, h / 2 + 14, 0xFFFFC040, true);
		}
	}

	/** Someone else fired near us: the server already played the 3p shot sound; this is for the muzzle flash/tracer. */
	static void remoteShot(final int entity, final String gun, final double x, final double y, final double z) {
	}

	/** The ammo counter's content, for the HUD cache fingerprint (redraw when it changes, not every tick). */
	static long hash() {
		SmpGuns.Gun gun = SmpGuns.current();
		if (gun == null) {
			return 0;
		}
		return gun.id.hashCode() * 31L + SmpGunNet.ammo(gun.id) * 1009L + SmpGunNet.reserve(gun.id) + (SmpGunNet.ready(gun.id) ? 7 : 0);
	}

	/** HUD (SmpHud.draw): hitmarker at the crosshair, ammo bottom right. True while the marker is animating. */
	static boolean hud(final GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		SmpGuns.Gun gun = SmpGuns.current();
		if (gun == null) {
			return false;
		}
		int w = g.guiWidth(), h = g.guiHeight();
		long now = System.currentTimeMillis();
		boolean moving = false;
		if (now < markerUntil) {
			int c = markerKind == 3 ? 0xFFFF4040 : markerKind == 2 ? 0xFFFFD040 : 0xFFFFFFFF;
			int cx = w / 2, cy = h / 2, r = markerKind == 3 ? 7 : 5;
			for (int i = 2; i <= r; i++) {      // four short diagonal ticks
				g.fill(cx - i, cy - i, cx - i + 1, cy - i + 1, c);
				g.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, c);
				g.fill(cx - i, cy + i, cx - i + 1, cy + i + 1, c);
				g.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, c);
			}
			moving = true;
		}
		if (SmpGunNet.ready(gun.id) && SmpGunNet.ammo(gun.id) >= 0) {
			ammoPanel(g, mc, gun, w, h);
		}
		return moving;
	}
}
