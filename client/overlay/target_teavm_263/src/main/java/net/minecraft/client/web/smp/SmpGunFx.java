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
		float v = SmpGunNet.num(gun, "recoil_v", 1.2f) * (1 - 0.5f * aim);   // sighted in: half the kick
		float h = SmpGunNet.num(gun, "recoil_h", 0.4f) * (1 - 0.5f * aim);
		kickLeftPitch += v;
		kickLeftYaw += (float) ((Math.random() * 2 - 1) * h);
		modelKick = Math.min(1, modelKick + 0.6f);
		bloom = Math.min(1, bloom + 0.25f);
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
		double speed = mc.player.getDeltaMovement().horizontalDistance();
		float moveBloom = mc.player.onGround() ? (float) Math.min(0.5, speed * 2.5) : 0.7f;
		bloom = Math.max(moveBloom, bloom * (float) Math.pow(0.02, dt));
	}

	private static float bloom;   // 0..1: recent shots + movement open the crosshair

	/** Hud.extractCrosshair: with a gun, ours instead of vanilla's (true = handled). */
	static boolean crosshair(final GuiGraphicsExtractor g) {
		SmpGuns.Gun gun = SmpGuns.current();
		if (gun == null) {
			return false;
		}
		float a = SmpGuns.aimProgress();
		if (a > 0.6f) {
			return true;                    // sighted in: the sight is the crosshair
		}
		int alpha = (int) (230 * (1 - a / 0.6f));
		float spread = SmpGunNet.num(gun.id, "spread_hip", 2f);
		int gap = Math.round(3 + spread * 1.5f + bloom * 9);
		int cx = g.guiWidth() / 2, cy = g.guiHeight() / 2, len = 5;
		int c = (alpha << 24) | 0xFFFFFF, sh = ((alpha * 2 / 3) << 24);
		int[][] bars = {{cx - gap - len, cy, len, 1}, {cx + gap + 1, cy, len, 1}, {cx, cy - gap - len, 1, len}, {cx, cy + gap + 1, 1, len}};
		for (int[] b : bars) {
			g.fill(b[0] - 1, b[1] - 1, b[0] + b[2] + 1, b[1] + b[3] + 1, sh);
			g.fill(b[0], b[1], b[0] + b[2], b[1] + b[3], c);
		}
		return true;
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

	private static double hurtX, hurtZ;
	private static long hurtAt;

	/** We were shot from (x, z): a red arc on the screen edge points there for a second. */
	static void hurtFrom(final double x, final double z) {
		hurtX = x;
		hurtZ = z;
		hurtAt = System.currentTimeMillis();
	}

	/** Drawn with the HUD whether or not we hold a gun. True while fading (the HUD redraws). */
	static boolean hurtArc(final GuiGraphicsExtractor g) {
		long age = System.currentTimeMillis() - hurtAt;
		Minecraft mc = Minecraft.getInstance();
		if (age > 1000 || mc.player == null) {
			return false;
		}
		double ang = Math.toDegrees(Math.atan2(hurtZ - mc.player.getZ(), hurtX - mc.player.getX())) - 90 - mc.player.getYRot();
		float rad = (float) Math.toRadians(ang);
		int alpha = (int) (200 * (1 - age / 1000f));
		int cx = g.guiWidth() / 2, cy = g.guiHeight() / 2, r = Math.min(cx, cy) / 2;
		g.pose().pushMatrix();
		g.pose().translate(cx, cy);
		g.pose().rotate(rad);
		for (int i = -6; i <= 6; i++) {          // a short curved bar at radius r, pointing at the shooter
			float a = (float) Math.toRadians(i * 3);
			int px = (int) (Math.sin(a) * r), py = (int) (-Math.cos(a) * r);
			int th = 3 - Math.abs(i) / 3;
			g.fill(px - 2, py - th, px + 2, py + th, (alpha << 24) | 0xD01010);
		}
		g.pose().popMatrix();
		return true;
	}

	/** Someone else fired near us: the server already played the 3p shot sound; this is for the muzzle flash/tracer. */
	static void remoteShot(final int entity, final String gun, final double x, final double y, final double z) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}
		net.minecraft.world.entity.Entity shooter = mc.level.getEntity(entity);
		if (shooter == null) {
			return;
		}
		// tracer: bright specks from just in front of the shooter's eyes to where the bullet stopped
		net.minecraft.world.phys.Vec3 from = shooter.getEyePosition().add(shooter.getLookAngle().scale(0.8));
		net.minecraft.world.phys.Vec3 to = new net.minecraft.world.phys.Vec3(x, y, z);
		net.minecraft.world.phys.Vec3 d = to.subtract(from);
		double len = d.length();
		if (len < 1) {
			return;
		}
		net.minecraft.world.phys.Vec3 step = d.scale(1 / len);
		for (double t = 0; t < Math.min(len, 80); t += 1.2) {
			mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.END_ROD, from.x + step.x * t, from.y + step.y * t,
				from.z + step.z * t, step.x * 0.02, step.y * 0.02, step.z * 0.02);
		}
		// a puff of smoke at the muzzle
		mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.SMOKE, from.x, from.y, from.z, 0, 0.01, 0);
	}

	/** The ammo counter's content, for the HUD cache fingerprint (redraw when it changes, not every tick). */
	static long hash() {
		SmpGuns.Gun gun = SmpGuns.current();
		if (gun == null) {
			return 0;
		}
		long cross = SmpGuns.aimProgress() > 0.6f ? 99 : Math.round(bloom * 12) * 7L + Math.round(SmpGuns.aimProgress() * 6);
		return gun.id.hashCode() * 31L + SmpGunNet.ammo(gun.id) * 1009L + SmpGunNet.reserve(gun.id) + (SmpGunNet.ready(gun.id) ? 7 : 0)
			+ cross * 100_003L;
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
