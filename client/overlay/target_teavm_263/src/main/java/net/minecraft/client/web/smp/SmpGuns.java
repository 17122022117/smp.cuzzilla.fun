package net.minecraft.client.web.smp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.Reader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Guns, client side (docs/GUNS-PLAN.md). A held item whose item_model is smp:gun/&lt;id&gt; is a gun: it's drawn with
 * its TaCZ model and animations (pack smp-guns.zip, namespace smpguns), attack fires and use aims (Minecraft's
 * handleKeybinds hands the clicks over: no swing, no block breaking), R reloads, I inspects.
 *
 * Firing is predicted: the animation, sound and recoil happen on the click; the shot goes to the server on smp:gun
 * (SmpGunNet), which decides the damage and confirms hits. Stats come from the server's spec table; until it arrives
 * (or on a server without guns) the gun still draws and animates but doesn't fire.
 */
public final class SmpGuns {
	public static KeyMapping keyReload, keyInspect;

	static final class Gun {
		final String id, tid;
		final SmpGunModel model;
		final Map<String, SmpGunAnim> anims;
		final Map<String, SmpGunAnim> defaults;
		final Identifier texture, hud;
		final List<SmpGunModel.Bone> idlePath, ironPath;
		final String shootSound;
		final float ironZoom;
		float flashScale = 0.5f;
		float[] tpScale = {0.6f, 0.6f, 0.6f};   // display transform.scale.thirdperson

		Gun(final String id, final String tid, final SmpGunModel model, final Map<String, SmpGunAnim> anims,
				final Map<String, SmpGunAnim> defaults, final Identifier texture, final String shootSound, final float ironZoom) {
			this.id = id;
			this.tid = tid;
			this.model = model;
			this.anims = anims;
			this.defaults = defaults;
			this.texture = texture;
			this.hud = Identifier.fromNamespaceAndPath("smpguns", "textures/gun/hud/" + tid + ".png");
			this.idlePath = model.path("idle_view");
			this.ironPath = model.path("iron_view");
			this.shootSound = shootSound;
			this.ironZoom = ironZoom;
		}

		SmpGunAnim anim(final String name) {
			SmpGunAnim a = anims.get(name);
			return a != null ? a : defaults.get(name);
		}
	}

	/** TaCZ bones that aren't drawn as cubes: the arm placeholders (the player's own arms go there), the muzzle flash
	 *  (only on a shot), ejected shells, attachments we don't have (extended mags, tactical handguard, folded sight). */
	private static final String[] HIDDEN = {"lefthand_pos", "righthand_pos", "muzzle_flash", "shell", "additional_magazine",
		"mag_extended_1", "mag_extended_2", "mag_extended_3", "handguard_tactical", "sight_folded", "attachment_adapter"};
	private static final Map<String, Gun> CACHE = new HashMap<>();
	private static final Map<String, Boolean> FAILED = new HashMap<>();
	private static Map<String, String> roster;
	private static Map<String, SmpGunAnim> pistolDefaults, rifleDefaults;

	// state
	private static Gun held;
	private static int heldSlot = -1;
	private static String action;          // draw / shoot / reload_* / inspect / null
	private static long actionStart;
	private static float soundCursor;       // last animation time whose sounds were played
	private static boolean aimHeld, aimToggle;   // toggle: the touch Aim button / a pad button
	private static float aim, aimPrev;      // 0..1
	private static long lastFrame;
	private static long lastShot;
	// movement track (TaCZ's default rigs): idle / walk_* / run, cross-faded under the action
	private static String move = "idle", movePrev = "idle";
	private static long moveSince;
	private static long sprintStop;          // sprint-to-fire: the gun comes up before it fires

	private SmpGuns() {
	}

	public static void install() {
		Minecraft.webGunHeld = () -> current() != null;
		Minecraft.webGunClicks = SmpGuns::clicks;
		FirstPersonHandsAndItemsRenderer.webGunHands = SmpGuns::submit;
		net.minecraft.client.renderer.entity.layers.ItemInHandLayer.webGunItem = SmpGuns::thirdPerson;
		net.minecraft.client.renderer.entity.player.AvatarRenderer.webGunPose = s -> gunId(s) != null;
		SmpGunNet.install();
	}

	// ------------------------------------------------------------------ what's held

	/** Our gun id of an item (item_model smp:gun/&lt;id&gt;), or null. */
	static String gunId(final ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return null;
		}
		Identifier model = stack.get(DataComponents.ITEM_MODEL);
		if (model == null || !"smp".equals(model.getNamespace()) || !model.getPath().startsWith("gun/")) {
			return null;
		}
		return model.getPath().substring(4);
	}

	/** The loaded gun in the main hand, or null (not a gun, or its assets aren't there yet). */
	static Gun current() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return null;
		}
		String id = gunId(mc.player.getMainHandItem());
		return id == null ? null : load(id);
	}

	private static Gun load(final String id) {
		Gun g = CACHE.get(id);
		if (g != null || FAILED.containsKey(id)) {
			return g;
		}
		try {
			if (roster == null) {
				roster = new HashMap<>();
				JsonObject r = json(Identifier.fromNamespaceAndPath("smpguns", "roster.json"));
				if (r != null) {
					r.entrySet().forEach(e -> roster.put(e.getKey(), e.getValue().getAsString()));
				}
			}
			String tid = roster.get(id);
			if (tid == null) {
				FAILED.put(id, true);
				return null;
			}
			JsonObject display = json(Identifier.fromNamespaceAndPath("smpguns", "display/" + tid + ".json"));
			JsonObject geo = json(Identifier.fromNamespaceAndPath("smpguns", "geo/" + tid + ".json"));
			JsonObject anim = json(Identifier.fromNamespaceAndPath("smpguns", "anim/" + tid + ".json"));
			if (display == null || geo == null || anim == null) {
				FAILED.put(id, true);   // pack not loaded (yet): SmpPacks reloads resources when it arrives → reset()
				return null;
			}
			boolean pistol = display.has("use_default_animation") && "pistol".equals(display.get("use_default_animation").getAsString());
			Map<String, SmpGunAnim> defaults = pistol ? defaults(true) : defaults(false);
			String shoot = display.has("sounds") && display.getAsJsonObject("sounds").has("shoot")
					? display.getAsJsonObject("sounds").get("shoot").getAsString().replace("tacz:", "smpguns:") : null;
			float zoom = display.has("iron_zoom") ? display.get("iron_zoom").getAsFloat() : 1.2f;
			SmpGunModel model = SmpGunModel.parse(geo);
			for (String h : HIDDEN) {
				SmpGunModel.Bone b = model.bones.get(h);
				if (b != null) {
					b.hidden = true;
				}
			}
			g = new Gun(id, tid, model, SmpGunAnim.parseAll(anim), defaults,
					Identifier.fromNamespaceAndPath("smpguns", "textures/gun/" + tid + ".png"), shoot, zoom);
			try {
				com.google.gson.JsonArray t = display.getAsJsonObject("transform").getAsJsonObject("scale").getAsJsonArray("thirdperson");
				g.tpScale = new float[] {t.get(0).getAsFloat(), t.get(1).getAsFloat(), t.get(2).getAsFloat()};
			} catch (Throwable ignored) {
				// no transform block: TaCZ's default 0.6
			}
			if (display.has("muzzle_flash") && display.getAsJsonObject("muzzle_flash").has("scale")) {
				g.flashScale = display.getAsJsonObject("muzzle_flash").get("scale").getAsFloat();
			}
			CACHE.put(id, g);
			return g;
		} catch (Throwable t) {
			System.out.println("[smp] gun " + id + ": " + t);
			FAILED.put(id, true);
			return null;
		}
	}

	private static Map<String, SmpGunAnim> defaults(final boolean pistol) {
		if (pistol && pistolDefaults == null || !pistol && rifleDefaults == null) {
			JsonObject a = json(Identifier.fromNamespaceAndPath("smpguns", "anim/" + (pistol ? "pistol" : "rifle") + "_default.json"));
			Map<String, SmpGunAnim> m = a != null ? SmpGunAnim.parseAll(a) : new HashMap<>();
			if (pistol) {
				pistolDefaults = m;
			} else {
				rifleDefaults = m;
			}
		}
		return pistol ? pistolDefaults : rifleDefaults;
	}

	/** After a resource reload (the gun pack arrived or changed). */
	public static void reset() {
		CACHE.clear();
		FAILED.clear();
		roster = null;
		pistolDefaults = rifleDefaults = null;
		held = null;
	}

	private static JsonObject json(final Identifier id) {
		try {
			Optional<Resource> r = Minecraft.getInstance().getResourceManager().getResource(id);
			if (r.isEmpty()) {
				return null;
			}
			try (Reader in = r.get().openAsReader()) {
				JsonReader reader = new JsonReader(in);
				reader.setLenient(true);   // TaCZ display files carry // comments
				return JsonParser.parseReader(reader).getAsJsonObject();
			}
		} catch (Throwable t) {
			System.out.println("[smp] gun asset " + id + ": " + t);
			return null;
		}
	}

	// ------------------------------------------------------------------ input + state

	private static void clicks(final int attacks, final int uses) {   // uses: aiming is read from keyUse.isDown()
		Gun g = current();
		if (g == null) {
			return;
		}
		if (attacks > 0) {
			tryFire(g);
		}
	}

	private static void tryFire(final Gun g) {
		long now = System.currentTimeMillis();
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null && mc.player.isSprinting()) {
			mc.player.setSprinting(false);     // firing ends the sprint; the gun needs a moment to come up
			sprintStop = now;
		}
		if (now - sprintStop < 160 || busy(now) || !SmpGunNet.ready(g.id) || now - lastShot < SmpGunNet.fireIntervalMs(g.id)) {
			return;
		}
		lastShot = now;
		if (SmpGunNet.ammo(g.id) == 0) {
			sound("smpguns:dry_fire");
			return;
		}
		play(g, "shoot");
		flash();
		if (g.shootSound != null) {
			sound(g.shootSound);
		}
		SmpGunNet.shoot(g.id, aim > 0.5f, (int) (now ^ (now >>> 17)));
		SmpGunFx.recoil(g.id, aim);
	}

	/** Reload / draw / inspect lock firing; a running shoot animation doesn't (the fire rate does). */
	private static boolean busy(final long now) {
		if (action == null || "shoot".equals(action) || "inspect".equals(action)) {
			return false;
		}
		SmpGunAnim a = held != null ? held.anim(action) : null;
		return a != null && !a.done((now - actionStart) / 1000f);
	}

	private static void play(final Gun g, final String name) {
		action = g.anim(name) != null ? name : null;
		actionStart = System.currentTimeMillis();
		soundCursor = -1;
	}

	private static void sound(final String id) {
		try {
			Minecraft.getInstance().getSoundManager().play(
				SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(Identifier.parse(id)), 1f, 1f));
		} catch (Throwable t) {
			System.out.println("[smp] gun sound " + id + ": " + t);
		}
	}

	/** Every frame (SmpLock.frame). */
	public static void frame() {
		Minecraft mc = Minecraft.getInstance();
		long now = System.currentTimeMillis();
		float dt = lastFrame == 0 ? 0 : Math.min(0.1f, (now - lastFrame) / 1000f);
		lastFrame = now;
		SmpGunNet.drain();
		Gun g = current();
		int slot = mc.player != null ? mc.player.getInventory().getSelectedSlot() : -1;
		if (g != held || slot != heldSlot) {
			held = g;
			heldSlot = slot;
			aim = aimPrev = 0;
			aimHeld = aimToggle = false;
			if (g != null) {
				play(g, "draw");
			} else {
				action = null;
			}
		}
		if (g == null) {
			return;
		}
		String want = movement(mc);
		if (!want.equals(move)) {
			movePrev = move;
			move = want;
			moveSince = now;
		}
		// full auto: held attack keeps firing at the gun's rate (the server re-checks the rate)
		if (mc.gui.screen() == null && mc.options.keyAttack.isDown() && SmpGunNet.isAuto(g.id)) {
			tryFire(g);
		}
		aimHeld = mc.gui.screen() == null && (mc.options.keyUse.isDown() || aimToggle);
		aimPrev = aim;
		float target = aimHeld && !busy(now) ? 1 : 0;
		aim += (target - aim) * Math.min(1, dt * 12);     // ~0.25 s to sight in
		while (keyReload != null && keyReload.consumeClick()) {
			reloadNow();
		}
		while (keyInspect != null && keyInspect.consumeClick()) {
			if (!busy(now) && aim < 0.1f) {
				play(g, SmpGunNet.ammo(g.id) == 0 ? "inspect_empty" : "inspect");
			}
		}
		// timed sounds of the running animation (mag out, mag in, bolt ...)
		if (action != null) {
			SmpGunAnim a = g.anim(action);
			float t = (now - actionStart) / 1000f;
			if (a != null) {
				for (Map.Entry<Float, String> e : a.sounds.subMap(soundCursor, false, t, true).entrySet()) {
					sound(e.getValue());
				}
				soundCursor = t;
				if (a.done(t)) {
					action = null;
				}
			}
		}
		SmpGunFx.frame(dt);
	}

	private static String movement(final Minecraft mc) {
		if (mc.player == null) {
			return "idle";
		}
		if (mc.player.isSprinting() && aim < 0.1f) {
			return "run";
		}
		double v = mc.player.getDeltaMovement().horizontalDistance();
		if (v < 0.03 || !mc.player.onGround()) {
			return "idle";
		}
		if (aim > 0.5f) {
			return "walk_aiming";
		}
		float fwd = mc.player.input.getMoveVector().y, side = mc.player.input.getMoveVector().x;
		return fwd < -0.1f ? "walk_backward" : Math.abs(side) > Math.abs(fwd) ? "walk_sideway" : "walk_forward";
	}

	static void toggleAim() {
		aimToggle = !aimToggle;
	}

	/** R / the touch Reload button / a pad button: reload unless something else is playing or the mag is full. */
	static void reloadNow() {
		Gun g = current();
		long now = System.currentTimeMillis();
		if (g == null || busy(now) || SmpGunNet.ammo(g.id) >= (int) SmpGunNet.num(g.id, "mag", 1e9f)) {
			return;
		}
		aimToggle = false;
		play(g, SmpGunNet.ammo(g.id) == 0 ? "reload_empty" : "reload_tactical");
		SmpGunNet.reload(g.id);
	}

	/** Aim progress for the FOV hook (0 hip, 1 sighted in). */
	static float aimProgress() {
		return held == null ? 0 : aim;
	}

	static float ironZoom() {
		return held == null ? 1 : held.ironZoom;
	}

	// ------------------------------------------------------------------ drawing

	private static boolean submit(final float partialTicks, final PoseStack ps, final SubmitNodeCollector collector,
			final PlayerRenderState playerState, final FirstPersonHandsAndItemsRenderState state) {
		Gun g = held;
		if (g == null || g != current()) {
			return false;
		}
		long now = System.currentTimeMillis();
		SmpGunModel m = g.model;
		for (SmpGunModel.Bone b : m.bones.values()) {
			b.resetAnim();
		}
		SmpGunAnim idle = g.anim("static_idle");
		if (idle != null) {
			idle.apply(m, 0, 1);
		}
		float mt = (now % 600000L) / 1000f;   // movement tracks loop on one clock
		float fade = Math.min(1, (now - moveSince) / 200f);
		SmpGunAnim prev = g.anim(movePrev), cur = g.anim(move);
		if (prev != null && fade < 1) {
			prev.apply(m, mt, 1);
		}
		if (cur != null) {
			cur.apply(m, mt, prev != null && fade < 1 ? fade : 1);
		}
		if (action != null) {
			SmpGunAnim a = g.anim(action);
			if (a != null) {
				a.apply(m, (now - actionStart) / 1000f, 1);
			}
		}
		float a = aimPrev + (aim - aimPrev) * partialTicks;
		ps.pushPose();
		SmpGunFx.applyViewModel(ps);               // recoil kick + sway on the model
		ps.translate(0, 1.5f, 0);
		ps.rotate(new Quaternionf().rotationZ((float) Math.PI));
		ps.translate(0, 1.5f, 0);
		ps.last().pose().mul(lerpView(SmpGunModel.viewInverse(g.idlePath), SmpGunModel.viewInverse(g.ironPath), a));
		ps.translate(0, -1.5f, 0);
		int light = playerState.avatarRenderState.lightCoords;
		List<SmpGunModel.Part> parts = m.snapshot();   // frozen now: the callback runs later in the frame
		collector.submitCustomGeometry(ps, RenderTypes.entityCutout(g.texture),
			(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		muzzleFlash(g, m, ps, collector, now);
		arm(m, "lefthand_pos", false, ps, collector, playerState, light);
		arm(m, "righthand_pos", true, ps, collector, playerState, light);
		ps.popPose();
		return true;
	}

	private static final Identifier FLASH = Identifier.fromNamespaceAndPath("smpguns", "textures/flash/common_muzzle_flash.png");
	private static long flashAt;
	private static float flashSpin;

	static void flash() {
		flashAt = System.currentTimeMillis();
		flashSpin = (float) (Math.random() * Math.PI * 2);
	}

	/** Two crossed additive quads at the muzzle for one or two frames (TaCZ's muzzle_flash bone). */
	private static void muzzleFlash(final Gun g, final SmpGunModel m, final PoseStack ps, final SubmitNodeCollector collector,
			final long now) {
		long age = now - flashAt;
		List<SmpGunModel.Bone> path = m.path("muzzle_flash");
		if (age > 55 || path == null) {
			return;
		}
		float k = 1 - age / 55f;
		float size = g.flashScale * (0.8f + 0.4f * k);
		ps.pushPose();
		m.boneTransform(path, ps);
		ps.rotate(new Quaternionf().rotationZ(flashSpin));
		collector.submitCustomGeometry(ps, RenderTypes.eyes(FLASH), (pose, vc) -> {
			int c = ((int) (255 * k) << 24) | 0xFFFFFF;
			// facing along the barrel (a star seen from behind) + one along it (the side flame)
			quad(vc, pose, -size, -size, 0, size, -size, 0, size, size, 0, -size, size, 0, c);
			quad(vc, pose, 0, -size, -size * 1.6f, 0, -size, size * 0.2f, 0, size, size * 0.2f, 0, size, -size * 1.6f, c);
		});
		ps.popPose();
	}

	private static void quad(final com.mojang.blaze3d.vertex.VertexConsumer vc, final PoseStack.Pose pose, final float x0,
			final float y0, final float z0, final float x1, final float y1, final float z1, final float x2, final float y2,
			final float z2, final float x3, final float y3, final float z3, final int color) {
		vc.addVertex(pose, x0, y0, z0).setColor(color).setUv(0, 1).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0).setNormal(pose, 0, 0, 1);
		vc.addVertex(pose, x1, y1, z1).setColor(color).setUv(1, 1).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0).setNormal(pose, 0, 0, 1);
		vc.addVertex(pose, x2, y2, z2).setColor(color).setUv(1, 0).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0).setNormal(pose, 0, 0, 1);
		vc.addVertex(pose, x3, y3, z3).setColor(color).setUv(0, 0).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0).setNormal(pose, 0, 0, 1);
	}

	/**
	 * ItemInHandLayer: a gun in someone's hand (other players, or ourselves in F5) as its TaCZ model, in TaCZ's
	 * third-person transform (GunItemTransforms: builtin/entity item, thirdperson_hand view bone, display scale), at rest
	 * (static_idle). False = not a gun / not loaded: vanilla draws the item.
	 */
	public static boolean thirdPerson(final ItemStack stack, final PoseStack ps, final SubmitNodeCollector collector,
			final int light) {
		String id = gunId(stack);
		Gun g = id == null ? null : load(id);
		if (g == null) {
			return false;
		}
		SmpGunModel m = g.model;
		for (SmpGunModel.Bone b : m.bones.values()) {
			b.resetAnim();
		}
		SmpGunAnim idle = g.anim("static_idle");
		if (idle != null) {
			idle.apply(m, 0, 1);
		}
		List<SmpGunModel.Part> parts = m.snapshot();
		ps.pushPose();
		ps.translate(0, 1.5f, 0);             // vanilla's builtin/entity (-0.5) + TaCZ's (0.5, 2.0, 0.5)
		ps.scale(-1, -1, 1);
		float[] sc = g.tpScale;
		ps.translate(0, 1.5f, 0);
		List<SmpGunModel.Bone> path = m.path("thirdperson_hand");
		if (path != null) {
			for (int i = path.size() - 1; i >= 0; i--) {
				SmpGunModel.Bone b = path.get(i);
				ps.rotate(new Quaternionf().rotationX(-b.xRot));
				ps.rotate(new Quaternionf().rotationY(-b.yRot));
				ps.rotate(new Quaternionf().rotationZ(-b.zRot));
				if (b.parent != null) {
					ps.translate(-b.x * sc[0] / 16f, -b.y * sc[1] / 16f, -b.z * sc[2] / 16f);
				} else {
					ps.translate(-b.x * sc[0] / 16f, (1.5f - b.y / 16f) * sc[1], -b.z * sc[2] / 16f);
				}
			}
		}
		ps.translate(0, -1.5f, 0);
		ps.translate(0, 1.5f, 0);             // GunItemTransforms.applyScale
		ps.scale(sc[0], sc[1], sc[2]);
		ps.translate(0, -1.5f, 0);
		collector.submitCustomGeometry(ps, RenderTypes.entityCutout(g.texture),
			(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		ps.popPose();
		return true;
	}

	/** The player's own arm (skin + sleeve) where the gun's hand bone is (TaCZ LeftHandRender / RightHandRender). */
	private static void arm(final SmpGunModel m, final String bone, final boolean right, final PoseStack ps,
			final SubmitNodeCollector collector, final PlayerRenderState playerState, final int light) {
		List<SmpGunModel.Bone> path = m.path(bone);
		net.minecraft.client.renderer.entity.state.AvatarRenderState ars = playerState.avatarRenderState;
		if (path == null || ars == null || ars.isInvisible) {
			return;
		}
		for (SmpGunModel.Bone b : path) {
			if (b != path.get(path.size() - 1) && b.hidden) {
				return;   // a hidden parent hides the hand too
			}
		}
		ps.pushPose();
		m.boneTransform(path, ps);
		ps.rotate(new Quaternionf().rotationZ((float) Math.PI));
		net.minecraft.client.renderer.entity.player.AvatarRenderer<?> r =
			Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(ars);
		Identifier skin = ars.skin.body().texturePath();
		if (right) {
			r.renderRightHand(ps, collector, light, skin, ars.showRightSleeve);
		} else {
			r.renderLeftHand(ps, collector, light, skin, ars.showLeftSleeve);
		}
		ps.popPose();
	}

	/** TaCZ MathUtil.applyMatrixLerp from identity: translation lerped, rotation slerped. */
	private static Matrix4f lerpView(final Matrix4f idle, final Matrix4f iron, final float t) {
		if (t <= 0.001f) {
			return idle;
		}
		Vector3f ti = idle.getTranslation(new Vector3f()), tr = iron.getTranslation(new Vector3f());
		Quaternionf qi = idle.getUnnormalizedRotation(new Quaternionf()).normalize();
		Quaternionf qr = iron.getUnnormalizedRotation(new Quaternionf()).normalize();
		return new Matrix4f().translation(ti.lerp(tr, t)).rotate(qi.slerp(qr, t));
	}
}
