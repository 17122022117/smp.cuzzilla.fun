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

	/** A 0.6-scale grey label: right-aligned at x (or centred on it), shrunk further to fit maxW GUI px. */
	private static void smallText(final GuiGraphicsExtractor g, final Minecraft mc, final String t, final int x, final int y,
			final int maxW, final boolean rightAligned) {
		float k = Math.min(0.6f, maxW / (float) Math.max(1, mc.font.width(t)));
		float w = mc.font.width(t) * k;
		g.pose().pushMatrix();
		g.pose().translate(rightAligned ? x - w : x - w / 2, y);
		g.pose().scale(k, k);
		g.text(mc.font, t, 0, 0, 0xFFB8B8B8, false);
		g.pose().popMatrix();
	}

	/**
	 * The ammo panel, bottom right (CoD-style): the gun's silhouette, a thin divider, the magazine as a big
	 * three-digit number (leading zeros dimmed, red when low), the reserve small above it, the fire mode below.
	 */
	private static void ammoPanel(final GuiGraphicsExtractor g, final Minecraft mc, final SmpGuns.Gun gun, final int w, final int h) {
		int mag = SmpGunNet.ammo(gun.id), max = (int) SmpGunNet.num(gun.id, "mag", 30), res = SmpGunNet.reserve(gun.id);
		boolean low = max > 2 && mag <= Math.max(1, max / 4);   // a launcher / double-barrel is "1 of 1", never "low"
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
		g.text(mc.font, r, right - mc.font.width(r), ny - 12, 0xFFB8B8B8, false);   // 3 px clear of the digits ("∞" sits low)
		// under the digits: fire mode (+ zoom), never wider than the digits; the gun's name goes under its picture
		// (one right-aligned line of both ran left over the divider and the picture: owner 2026-12-15)
		String mode = (SmpGuns.autoNow(gun.id) ? "AUTO" : "SEMI") + SmpGuns.zoomLabel();
		smallText(g, mc, mode, right, base + 3, numW, true);
		int dx = nx - 6;
		g.fill(dx, ny - 12, dx + 1, base + 8, 0x90FFFFFF);
		int iw = 66, ih = 22;
		g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, gun.hud, dx - 6 - iw, ny - 2, 0f, 0f, iw, ih, 180, 60, 180, 60);
		String name = SmpGunNet.name(gun.id).toUpperCase(java.util.Locale.ROOT);
		smallText(g, mc, name, dx - 6 - iw / 2, base + 3, iw, false);
		if (mag == 0) {
			String t = "RELOAD";
			g.text(mc.font, t, (w - mc.font.width(t)) / 2, h / 2 + 14, 0xFFFF5A4A, true);
		} else if (low) {
			String t = "LOW AMMO";
			g.text(mc.font, t, (w - mc.font.width(t)) / 2, h / 2 + 14, 0xFFFFC040, true);
		}
	}

	private static double nearX, nearZ;
	private static long nearAt;

	private static double hurtX, hurtZ;
	private static long hurtAt;

	/** We were shot from (x, z): a red arc on the screen edge points there for a second. */
	static void hurtFrom(final double x, final double z) {
		hurtX = x;
		hurtZ = z;
		hurtAt = System.currentTimeMillis();
	}

	/** Drawn with the HUD whether or not we hold a gun. True while fading (the HUD redraws). */
	private static long flashAt;
	private static float flashStrength;

	/** A flashbang went off in view (server FLASH): white-out for up to ~4 s and a ringing that fades with it. */
	static void flashed(final float strength) {
		flashAt = System.currentTimeMillis();
		flashStrength = Math.max(0, Math.min(1, strength));
		float vol;
		try {
			vol = Minecraft.getInstance().options.getFinalSoundSourceVolume(net.minecraft.sounds.SoundSource.PLAYERS);
		} catch (Throwable t) {
			vol = 1;
		}
		ring(0.22f * flashStrength * vol, 0.8f + 3.2f * flashStrength);
	}

	static float flashLevel() {
		float secs = 0.6f + 3.4f * flashStrength;                   // how long it takes to see again
		float t = (System.currentTimeMillis() - flashAt) / 1000f;
		if (flashAt == 0 || t > secs) {
			return 0;
		}
		float hold = 0.35f * secs;                                  // full white first, then it clears
		return flashStrength * (t < hold ? 1 : 1 - (t - hold) / (secs - hold));
	}

	/** Sighted in through a scope: black outside a circle (CoD), the eyepiece ring + reticle are the 3D model's. */
	static boolean scopeMask(final GuiGraphicsExtractor g) {
		if (!SmpGuns.scoped()) {
			return false;
		}
		int w = g.guiWidth(), h = g.guiHeight(), cx = w / 2, cy = h / 2;
		int r = (int) (Math.min(w, h) * 0.40f);
		g.fill(0, 0, w, Math.max(0, cy - r), 0xFF000000);
		g.fill(0, Math.min(h, cy + r), w, h, 0xFF000000);
		for (int y = Math.max(0, cy - r); y < Math.min(h, cy + r); y++) {
			int half = (int) Math.sqrt(Math.max(0, r * r - (y - cy + 0.5) * (y - cy + 0.5)));
			g.fill(0, y, cx - half, y + 1, 0xFF000000);
			g.fill(cx + half, y, w, y + 1, 0xFF000000);
		}
		int ink = 0xE0101010;
		switch (SmpGuns.reticle()) {
			case "chevron" -> {                                  // ACOG-style: an inverted V under the aim point, a thin stadia
				for (int k = 0; k < Math.max(4, r / 10); k++) {
					g.fill(cx - k - 1, cy + k, cx - k + 1, cy + k + 2, 0xFFFF5030);
					g.fill(cx + k - 1, cy + k, cx + k + 1, cy + k + 2, 0xFFFF5030);
				}
				g.fill(cx, cy + r / 6, cx + 1, cy + r / 2, ink);
				for (int k = 1; k <= 4; k++) {
					g.fill(cx - 3, cy + r / 6 + k * r / 12, cx + 4, cy + r / 6 + k * r / 12 + 1, ink);
				}
			}
			case "post" -> {                                     // the old German post: a thick post from below, a thin bar
				g.fill(cx - 2, cy, cx + 2, cy + r, ink);
				g.fill(cx - r, cy - 1, cx - r / 6, cy + 2, ink);
				g.fill(cx + r / 6, cy - 1, cx + r, cy + 2, ink);
			}
			default -> {                                         // duplex: fine centre lines, thick outer posts, a lit dot
				int gap = Math.max(3, r / 12);
				g.fill(cx - r, cy, cx - gap, cy + 1, ink);
				g.fill(cx + gap, cy, cx + r, cy + 1, ink);
				g.fill(cx, cy + gap, cx + 1, cy + r, ink);
				g.fill(cx, cy - r, cx + 1, cy - gap, ink);
				g.fill(cx - r, cy - 2, cx - r / 2, cy + 2, ink);
				g.fill(cx + r / 2, cy - 2, cx + r, cy + 2, ink);
				g.fill(cx - 2, cy + r / 2, cx + 2, cy + r, ink);
				g.fill(cx - 1, cy - 1, cx + 1, cy + 1, 0xFFFF3030);
			}
		}
		return true;
	}

	static boolean flashOverlay(final GuiGraphicsExtractor g) {
		float a = flashLevel();
		if (a <= 0) {
			return false;
		}
		g.fill(0, 0, g.guiWidth(), g.guiHeight(), ((int) (Math.min(1, a * 1.05f) * 255) << 24) | 0xFFFFFF);
		return true;
	}

	/** Tinnitus: a high sine that fades out over `secs`. */
	@org.teavm.jso.JSBody(params = {"vol", "secs"}, script = "try {"
		+ " var C = window.__smpFxCtx; if (!C || vol <= 0) return; if (C.state === 'suspended') C.resume();"
		+ " var t = C.currentTime + 0.01, o = C.createOscillator(), g = C.createGain();"
		+ " o.type = 'sine'; o.frequency.setValueAtTime(3300, t); o.frequency.linearRampToValueAtTime(3150, t + secs);"
		+ " g.gain.setValueAtTime(0.0001, t); g.gain.exponentialRampToValueAtTime(vol, t + 0.05);"
		+ " g.gain.exponentialRampToValueAtTime(0.0001, t + secs);"
		+ " o.connect(g); g.connect(C.destination); o.start(t); o.stop(t + secs + 0.05);"
		+ "} catch (e) {}")
	private static native void ring(float vol, float secs);

	static boolean hurtArc(final GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return false;
		}
		long now = System.currentTimeMillis();
		int half = Math.min(g.guiWidth(), g.guiHeight()) / 2;
		// a bullet that only just missed: a pale streak near the screen's edge, gone in half a second
		boolean near = arc(g, mc, nearX, nearZ, now - nearAt, 550, 190, half * 4 / 5, 0xFFE9B0, 10);
		return arc(g, mc, hurtX, hurtZ, now - hurtAt, 1000, 200, half / 2, 0xD01010, 6) || near;
	}

	/** A short curved bar at radius r on the side (x, z) is on. */
	private static boolean arc(final GuiGraphicsExtractor g, final Minecraft mc, final double x, final double z, final long age,
			final int lasts, final int strength, final int r, final int rgb, final int wide) {
		if (age > lasts) {
			return false;
		}
		double ang = Math.toDegrees(Math.atan2(z - mc.player.getZ(), x - mc.player.getX())) - 90 - mc.player.getYRot();
		float rad = (float) Math.toRadians(ang);
		int alpha = (int) (strength * (1 - age / (float) lasts));
		int cx = g.guiWidth() / 2, cy = g.guiHeight() / 2;
		g.pose().pushMatrix();
		g.pose().translate(cx, cy);
		g.pose().rotate(rad);
		for (int i = -wide; i <= wide; i++) {
			float a = (float) Math.toRadians(i * 3);
			int px = (int) (Math.sin(a) * r), py = (int) (-Math.cos(a) * r);
			int th = 3 - Math.abs(i) * 2 / wide;
			g.fill(px - 2, py - th, px + 2, py + th, (alpha << 24) | rgb);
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
		if (shooter == mc.player) {
			ownTracer(mc, new net.minecraft.world.phys.Vec3(x, y, z));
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
		nearMiss(mc, shooter, from, d, len);
	}

	/** Your own bullet's path: small specks from the gun's side of the view to where it stopped (never over the sight). */
	private static void ownTracer(final Minecraft mc, final net.minecraft.world.phys.Vec3 to) {
		net.minecraft.world.phys.Vec3 eye = mc.player.getEyePosition();
		net.minecraft.world.phys.Vec3 look = mc.player.getLookAngle();
		net.minecraft.world.phys.Vec3 right = look.cross(new net.minecraft.world.phys.Vec3(0, 1, 0)).normalize();
		float a = SmpGuns.aimProgress();
		net.minecraft.world.phys.Vec3 from = eye.add(right.scale(0.22 * (1 - a))).add(0, -0.16 - 0.05 * a, 0);
		net.minecraft.world.phys.Vec3 d = to.subtract(from);
		double len = d.length();
		if (len < 4) {
			return;
		}
		net.minecraft.world.phys.Vec3 step = d.scale(1 / len);
		for (double t = 3.5; t < Math.min(len, 90); t += Math.max(1.6, t * 0.12)) {
			net.minecraft.client.particle.Particle p = mc.particleEngine.createParticle(net.minecraft.core.particles.ParticleTypes.END_ROD,
				from.x + step.x * t, from.y + step.y * t, from.z + step.z * t, step.x * 0.3, step.y * 0.3, step.z * 0.3);
			if (p != null) {
				p.scale(0.45f);
				p.setLifetime(3);
			}
		}
	}

	private static final java.util.ArrayDeque<SmpBulletHole> HOLES = new java.util.ArrayDeque<>();
	private static final int MAX_HOLES = 80;
	/** Tests: holes made this session. */
	static int holesMade;

	/** A bullet went into a block (server IMPACT): a spark, dust in the block's own colour, and a hole for a few seconds. */
	static void impact(final double x, final double y, final double z, final int face) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || face < 0 || face > 5) {
			return;
		}
		net.minecraft.core.Direction dir = net.minecraft.core.Direction.from3DDataValue(face);
		double nx = dir.getStepX(), ny = dir.getStepY(), nz = dir.getStepZ();
		net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.containing(x - nx * 0.05, y - ny * 0.05, z - nz * 0.05);
		net.minecraft.world.level.block.state.BlockState state = mc.level.getBlockState(pos);
		if (state.isAir()) {
			return;
		}
		java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
		double px = x + nx * 0.04, py = y + ny * 0.04, pz = z + nz * 0.04;
		int rgb = state.getMapColor(mc.level, pos).col;
		net.minecraft.core.particles.DustParticleOptions dust = new net.minecraft.core.particles.DustParticleOptions(
			rgb == 0 ? 0x9A9A9A : rgb, 1.3f);
		for (int i = 0; i < 5; i++) {              // the puff: thrown off the surface, big enough to see from far away
			double s = 0.12 + i * 0.07;
			mc.level.addParticle(dust, true, true, px + nx * s + r.nextDouble(-0.07, 0.07), py + ny * s + r.nextDouble(-0.07, 0.07),
				pz + nz * s + r.nextDouble(-0.07, 0.07), 0, 0, 0);
		}
		mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.SMOKE, true, true, px, py, pz, nx * 0.06, ny * 0.06 + 0.02, nz * 0.06);
		for (int i = 0; i < 4; i++) {              // sparks
			mc.level.addParticle(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK, true, true, px, py, pz,
				nx * 0.9 + r.nextDouble(-0.6, 0.6), ny * 0.9 + r.nextDouble(-0.6, 0.6), nz * 0.9 + r.nextDouble(-0.6, 0.6));
		}
		if (state.isCollisionShapeFullBlock(mc.level, pos)) {      // a hole in a fence or a flower would float
			HOLES.removeIf(h -> !h.isAlive());
			if (HOLES.size() >= MAX_HOLES) {
				HOLES.pollFirst().remove();
			}
			SmpBulletHole h = SmpBulletHole.make(mc, pos, state, dir, x, y, z);
			if (h != null) {
				mc.particleEngine.add(h);
				HOLES.addLast(h);
				holesMade++;
			}
		}
	}

	/** Bullets that pass within this many blocks of your head crack past you. */
	static final double WHIZZ_RANGE = 3.0;

	/**
	 * A bullet that passed close (not one that hit you: the hurt sound does that): a supersonic crack and a whizz from
	 * the side it went by, louder the closer it was. TaCZ has no fly-by sound, so it's made here (band-passed noise
	 * sweeping down, a 6 ms crack), panned left/right in the listener's view.
	 */
	static void nearMiss(final Minecraft mc, final net.minecraft.world.entity.Entity shooter, final net.minecraft.world.phys.Vec3 from,
			final net.minecraft.world.phys.Vec3 d, final double len) {
		if (mc.player == null || shooter == mc.player) {
			return;
		}
		net.minecraft.world.phys.Vec3 eye = mc.player.getEyePosition();
		double u = eye.subtract(from).dot(d) / (len * len);
		if (u <= 0.02 || u >= 0.97) {                 // behind the shooter, or it stopped at / near us (a hit)
			return;
		}
		net.minecraft.world.phys.Vec3 at = from.add(d.scale(u));
		net.minecraft.world.phys.Vec3 off = at.subtract(eye);
		double dist = off.length();
		if (dist > WHIZZ_RANGE || dist < 0.35) {
			return;
		}
		double yaw = Math.toRadians(mc.player.getYRot());
		double pan = (off.x * -Math.cos(yaw) + off.z * -Math.sin(yaw)) / Math.max(dist, 0.5);   // + = the right
		float vol;
		try {
			vol = mc.options.getFinalSoundSourceVolume(net.minecraft.sounds.SoundSource.PLAYERS);
		} catch (Throwable t) {
			vol = 1;
		}
		nearX = shooter.getX();
		nearZ = shooter.getZ();
		nearAt = System.currentTimeMillis();
		whizz((float) (0.55 * (1 - dist / WHIZZ_RANGE) + 0.1) * vol, (float) Math.max(-1, Math.min(1, pan)));
	}

	@org.teavm.jso.JSBody(params = {"vol", "pan"}, script = "try {"
		+ " var C = window.__smpFxCtx; if (!C || vol <= 0) return; if (C.state === 'suspended') C.resume();"
		+ " var t = C.currentTime + 0.01, dur = 0.24, sr = C.sampleRate;"
		+ " var out = C.destination;"
		+ " if (C.createStereoPanner) { var p = C.createStereoPanner(); p.pan.setValueAtTime(pan, t);"
		+ "   p.pan.linearRampToValueAtTime(pan * 0.35, t + dur); p.connect(C.destination); out = p; }"
		+ " var nb = C.createBuffer(1, Math.floor(sr * dur), sr), nd = nb.getChannelData(0);"
		+ " for (var i = 0; i < nd.length; i++) nd[i] = Math.random() * 2 - 1;"
		+ " var src = C.createBufferSource(); src.buffer = nb;"
		+ " var bp = C.createBiquadFilter(); bp.type = 'bandpass'; bp.Q.value = 2.2;"
		+ " bp.frequency.setValueAtTime(4200, t); bp.frequency.exponentialRampToValueAtTime(650, t + dur);"
		+ " var g = C.createGain(); g.gain.setValueAtTime(0.0001, t); g.gain.exponentialRampToValueAtTime(vol, t + 0.025);"
		+ " g.gain.exponentialRampToValueAtTime(0.0001, t + dur);"
		+ " src.connect(bp); bp.connect(g); g.connect(out); src.start(t); src.stop(t + dur);"
		+ " var cb = C.createBuffer(1, Math.floor(sr * 0.006), sr), cd = cb.getChannelData(0);"
		+ " for (var j = 0; j < cd.length; j++) cd[j] = (Math.random() * 2 - 1) * Math.pow(1 - j / cd.length, 3);"
		+ " var cs = C.createBufferSource(); cs.buffer = cb; var cg = C.createGain(); cg.gain.value = Math.min(1, vol * 1.8);"
		+ " cs.connect(cg); cg.connect(out); cs.start(t);"
		+ "} catch (e) {}")
	private static native void whizz(float vol, float pan);

	/** Our small effects AudioContext, made on the first user gesture (phones only allow audio after one). */
	@org.teavm.jso.JSBody(script = "if (window.__smpFxInit) return; window.__smpFxInit = 1;"
		+ " var mk = function () { try { if (!window.__smpFxCtx) window.__smpFxCtx = new (window.AudioContext || window.webkitAudioContext)();"
		+ "   if (window.__smpFxCtx.state === 'suspended') window.__smpFxCtx.resume(); } catch (e) {} };"
		+ " ['pointerdown', 'keydown', 'touchend'].forEach(function (ev) { window.addEventListener(ev, mk, true); });")
	static native void audioInit();

	/** The ammo counter's content, for the HUD cache fingerprint (redraw when it changes, not every tick). */
	static long hash() {
		SmpGuns.Gun gun = SmpGuns.current();
		if (gun == null) {
			return 0;
		}
		long cross = SmpGuns.aimProgress() > 0.6f ? 99 : Math.round(bloom * 12) * 7L + Math.round(SmpGuns.aimProgress() * 6);
		return gun.id.hashCode() * 31L + SmpGunNet.ammo(gun.id) * 1009L + SmpGunNet.reserve(gun.id) + (SmpGunNet.ready(gun.id) ? 7 : 0) + (SmpGuns.autoNow(gun.id) ? 13 : 0) + SmpGuns.zoomLabel().hashCode() * 17L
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
