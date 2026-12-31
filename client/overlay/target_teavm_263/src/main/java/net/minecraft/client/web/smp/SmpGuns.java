package net.minecraft.client.web.smp;

import com.google.gson.JsonElement;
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
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Guns, client side (docs/GUNS-PLAN.md). A held item whose item_model is smp:gun/&lt;id&gt; is a gun: it's drawn with
 * its TaCZ model and animations (pack smp-guns.zip, namespace smpguns), attack fires and use aims (Minecraft's
 * handleKeybinds hands the clicks over: no swing, no block breaking), R reloads, I inspects.
 *
 * This class loads the guns, knows which one is in hand (SmpGunHold) and draws it: SmpGunView says where, SmpGunParts
 * adds what is fitted, SmpOptic draws the sight. Firing is predicted: animation, sound and recoil happen on the click;
 * the shot goes to the server on smp:gun (SmpGunNet), which decides the damage and confirms hits. Until its spec table
 * arrives (or on a server without guns) the gun still draws and animates but doesn't fire.
 */
public final class SmpGuns {
	public static KeyMapping keyReload, keyInspect, keyFireMode, keyZoom;
	/** Automatic guns switched to single shots with the fire-mode key (G), per gun id, for this session. */
	private static final java.util.Set<String> SEMI = new java.util.HashSet<>();

	/** Firing automatically right now: an automatic gun not switched to semi. */
	static boolean autoNow(final String id) {
		return SmpGunNet.isAuto(id) && !SEMI.contains(id);
	}

	static final class Gun {
		final String id;
		final SmpGunModel model;
		final Map<String, SmpGunAnim> anims;    // TaCZ's default rig under the gun's own
		final Identifier texture, hud;
		final List<SmpGunModel.Bone> idlePath, ironPath;
		String shootSound, silenceSound;        // TaCZ display sounds; "silence" with a silencer on the muzzle
		final Map<String, String> sounds = new HashMap<>();      // draw, put_away, reload_empty ... (those that exist)
		Map<String, String> soundAlias = Map.of();   // a sound TaCZ never shipped -> a real one (meta.json sound_alias)
		float ironZoom = 1.2f, flashScale = 0.5f;
		float modelFov = 70, aimedFov = 70;     // the gun model's own field of view at the hip, over the iron sights
		boolean renew;                          // sights in along TaCZ's "renew" curves (ads.json)
		boolean canSlide;
		String script = "default_state_machine";
		final SmpLua.Table params = new SmpLua.Table();
		final Map<String, String> defaultParts = new HashMap<>();   // slot -> the part it comes with (folded stock, rail covers)
		float[] handScale = {0.6f, 0.6f, 0.6f}, groundScale = handScale, frameScale = {1.2f, 1.2f, 1.2f};
		List<SmpGunModel.Part> shellParts;
		Identifier shellTex;
		float[] shellV = {5, 2, 1}, shellR = {1, 1, 0.25f}, shellA = {0, -10, 0}, shellW = {360, -1200, 90};
		float shellLife = 1f;

		Gun(final String id, final String tid, final SmpGunModel model, final Map<String, SmpGunAnim> anims) {
			this.id = id;
			this.model = model;
			this.anims = anims;
			this.texture = Identifier.fromNamespaceAndPath("smpguns", "textures/gun/" + tid + ".png");
			this.hud = Identifier.fromNamespaceAndPath("smpguns", "textures/gun/hud/" + tid + ".png");
			this.idlePath = model.path("idle_view");
			this.ironPath = model.path("iron_view");
		}

		/** The gun's animation script, fresh: it keeps its state in itself. */
		SmpLua.Table script() {
			SmpLua lua = new SmpLua(n -> text("lua/" + n.replaceFirst("^tacz_", "") + ".lua"));
			SmpGunMachine.constants(lua);
			return (SmpLua.Table) lua.run(script, text("lua/" + script + ".lua"));
		}
	}

	/** TaCZ bones that aren't drawn as cubes: the arm placeholders (the player's own arms go there), the muzzle flash
	 *  (only on a shot), ejected shells, where attachments go. */
	private static final String[] HIDDEN = {"lefthand_pos", "righthand_pos", "muzzle_flash", "shell", "shell_1", "shell_2", "shell_3",
		"scope_pos", "muzzle_pos", "grip_pos", "laser_pos", "stock_pos", "laser_beam", "ammo_count_text_show_pos"};
	static final Identifier WHITE = Identifier.withDefaultNamespace("textures/block/white_concrete.png");

	private static final Map<String, Gun> CACHE = new HashMap<>();
	private static final Map<String, Boolean> FAILED = new HashMap<>();
	private static final Map<String, List<SmpGunModel.Part>> WORLD = new HashMap<>();   // gun + parts -> at rest
	private static Map<String, String> roster;
	private static JsonObject meta;
	private static Map<String, SmpGunAnim> pistolDefaults, rifleDefaults;

	private SmpGuns() {
	}

	public static void install() {
		Minecraft.webGunHeld = () -> current() != null;
		Minecraft.webGunClicks = SmpGuns::clicks;
		FirstPersonHandsAndItemsRenderer.webGunHands = SmpGuns::submit;
		net.minecraft.client.renderer.entity.layers.ItemInHandLayer.webGunItem = (s, ps, c, light) -> world(s, ps, c, light, "thirdperson_hand");
		net.minecraft.client.renderer.entity.ItemEntityRenderer.webGunItem = (s, ps, c, light) -> world(s, ps, c, light, "ground");
		net.minecraft.client.renderer.entity.ItemFrameRenderer.webGunItem = (s, ps, c, light) -> world(s, ps, c, light, "fixed");
		net.minecraft.client.renderer.entity.player.AvatarRenderer.webGunPose = s -> gunId(s) != null;
		SmpGunNet.install();
		SmpThermal.install();       // thermal sights: heat sources into a mask
		SmpOut.install();           // one output with a limiter for all game sound
		SmpGunFx.audioInit();
		net.minecraft.client.renderer.GameRenderer.webCameraShake = SmpGuns::cameraShake;
		net.minecraft.client.renderer.GameRenderer.webHandStencil = SmpGuns::handStencil;
		net.minecraft.client.renderer.GameRenderer.webHandPass = kind -> {
			if (kind > 0) {
				com.mojang.renderpearl.backend.opengl.SmpStencil.begin(kind == 2);
			} else {
				com.mojang.renderpearl.backend.opengl.SmpStencil.end();
			}
		};
		net.minecraft.client.renderer.GameRenderer.webNoBob = () -> shown() != null;
		net.minecraft.client.Camera.webHudFov = SmpGuns::handFov;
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
			if (meta == null) {
				meta = json(Identifier.fromNamespaceAndPath("smpguns", "meta.json"));
				if (meta == null) {
					meta = new JsonObject();
				}
			}
			JsonObject display = json(Identifier.fromNamespaceAndPath("smpguns", "display/" + tid + ".json"));
			JsonObject geo = json(Identifier.fromNamespaceAndPath("smpguns", "geo/" + tid + ".json"));
			JsonObject anim = json(Identifier.fromNamespaceAndPath("smpguns", "anim/" + tid + ".json"));
			if (display == null || geo == null || anim == null || !meta.has(tid)) {
				FAILED.put(id, true);   // pack not loaded (yet): SmpPacks reloads resources when it arrives → reset()
				return null;
			}
			boolean pistol = display.has("use_default_animation") && "pistol".equals(display.get("use_default_animation").getAsString());
			Map<String, SmpGunAnim> anims = new HashMap<>(defaults(pistol));
			anims.putAll(SmpGunAnim.parseAll(anim));
			SmpGunModel model = SmpGunModel.parse(geo);
			SmpGunParts.hide(model, HIDDEN);
			SmpGunModel.Bone extra = model.bones.get("additional_magazine");
			if (extra != null) {
				extra.hidden = true;
				extra.borrows = model.bones.get("magazine");
			}
			g = new Gun(id, tid, model, anims);
			if (display.has("sounds")) {
				g.sounds.putAll(sounds(display.getAsJsonObject("sounds")));
				g.shootSound = g.sounds.get("shoot");
				g.silenceSound = g.sounds.get("silence");
			}
			JsonObject tf = display.has("transform") ? display.getAsJsonObject("transform") : null, sc = tf != null && tf.has("scale") ? tf.getAsJsonObject("scale") : null;
			g.handScale = vec3(sc, "thirdperson", g.handScale);
			g.groundScale = vec3(sc, "ground", g.groundScale);
			g.frameScale = vec3(sc, "fixed", g.frameScale);
			g.ironZoom = display.has("iron_zoom") ? display.get("iron_zoom").getAsFloat() : g.ironZoom;
			g.modelFov = display.has("model_fov") ? display.get("model_fov").getAsFloat() : g.modelFov;
			g.aimedFov = display.has("zoom_model_fov") ? display.get("zoom_model_fov").getAsFloat() : g.modelFov;
			g.renew = display.has("ads_preset");
			if (display.has("muzzle_flash") && display.getAsJsonObject("muzzle_flash").has("scale")) {
				g.flashScale = display.getAsJsonObject("muzzle_flash").get("scale").getAsFloat();
			}
			loadMeta(g, display, meta.getAsJsonObject(tid));
			CACHE.put(id, g);
			return g;
		} catch (Throwable t) {
			System.out.println("[smp] gun " + id + ": " + t);
			FAILED.put(id, true);
			return null;
		}
	}

	private static Map<String, String> sounds(final JsonObject o) {
		Map<String, String> out = new HashMap<>();
		for (Map.Entry<String, JsonElement> e : o.entrySet()) {
			String s = e.getValue().getAsString().replace("tacz:", "smpguns:");
			if (Minecraft.getInstance().getSoundManager().getSoundEvent(Identifier.parse(s)) != null) {
				out.put(e.getKey(), s);
			}
		}
		return out;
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

	private static float[] vec3(final JsonObject o, final String key, final float[] dflt) {
		if (o == null || !o.has(key) || !o.get(key).isJsonArray()) {
			return dflt;
		}
		com.google.gson.JsonArray a = o.getAsJsonArray(key);
		return new float[] {a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()};
	}

	/** What tools/guns_pack.py collected from TaCZ's data: the script, the parts it comes with, the ejected case. */
	private static void loadMeta(final Gun g, final JsonObject display, final JsonObject m) {
		g.script = m.get("script").getAsString();
		g.canSlide = m.has("can_slide") && m.get("can_slide").getAsBoolean();
		m.getAsJsonObject("params").entrySet().forEach(e -> g.params.rawSet(e.getKey(), e.getValue().getAsDouble()));
		m.getAsJsonObject("default_parts").entrySet().forEach(e -> g.defaultParts.put(e.getKey(), e.getValue().getAsString()));
		if (m.has("sound_alias")) {
			g.soundAlias = new HashMap<>();
			m.getAsJsonObject("sound_alias").entrySet().forEach(e -> g.soundAlias.put(e.getKey(), e.getValue().getAsString()));
		}
		JsonObject d = display.has("shell") && display.get("shell").isJsonObject() ? display.getAsJsonObject("shell") : null;
		if (d == null || !m.has("shell")) {
			return;
		}
		g.shellV = vec3(d, "initial_velocity", g.shellV);
		g.shellR = vec3(d, "random_velocity", g.shellR);
		g.shellA = vec3(d, "acceleration", g.shellA);
		g.shellW = vec3(d, "angular_velocity", g.shellW);
		if (d.has("living_time")) {
			g.shellLife = Math.min(3, d.get("living_time").getAsFloat());
		}
		JsonObject s = m.getAsJsonObject("shell");
		JsonObject geo = json(Identifier.fromNamespaceAndPath("smpguns", "geo/shell/" + s.get("geo").getAsString() + ".json"));
		if (geo != null) {
			g.shellParts = SmpGunModel.parse(geo).snapshot();
			g.shellTex = Identifier.fromNamespaceAndPath("smpguns", "textures/shell/" + s.get("texture").getAsString() + ".png");
		}
	}

	/** After a resource reload (the gun pack arrived or changed). */
	public static void reset() {
		CACHE.clear();
		FAILED.clear();
		WORLD.clear();
		TEXT.clear();
		SmpGunParts.reset();
		roster = null;
		meta = null;
		pistolDefaults = rifleDefaults = null;
		held = out = null;
	}

	private static final Map<String, String> TEXT = new HashMap<>();

	/** A text file of the pack (the animation scripts), or null. */
	private static String text(final String path) {
		return TEXT.computeIfAbsent(path, k -> {
			try (Reader in = Minecraft.getInstance().getResourceManager().getResource(Identifier.fromNamespaceAndPath("smpguns", path))
					.orElseThrow().openAsReader()) {
				StringBuilder b = new StringBuilder();
				char[] buf = new char[8192];
				for (int n; (n = in.read(buf)) > 0;) {
					b.append(buf, 0, n);
				}
				return b.toString();
			} catch (Exception e) {
				System.out.println("[smp] gun asset " + path + ": " + e);
				return null;
			}
		});
	}

	static JsonObject json(final Identifier id) {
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

	private static SmpGunHold held, out;            // in hand (or coming up); on its way out
	private static long putAwayEnd;                 // when the last gun was gone: what's in hand now comes up from below
	private static final SmpGunActions.Keys KEYS = new SmpGunActions.Keys();
	private static int presses;
	private static boolean aimToggle;               // the touch Aim button / a pad button
	private static boolean useTaken;                // this right-click opened a door: it doesn't aim
	private static float aim;                       // 0 hip, 1 sighted in
	private static long lastFrame;

	private static void clicks(final int attacks, final int uses) {   // uses: aiming is read from keyUse.isDown()
		if (uses > 0 && interact()) {
			useTaken = true;
			return;
		}
		presses += attacks;
	}

	/**
	 * Right-click with a gun aims, except at something you open or press (a chest, a door, the Gunsmith's Bench, a
	 * button): that still works, so nobody has to put the gun away to open a door or to get it repaired. Sneaking keeps
	 * vanilla's sneak rule (no block use).
	 */
	private static boolean interact() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null || mc.gameMode == null || mc.player.isShiftKeyDown()
				|| !(mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult bh)
				|| bh.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
			return false;
		}
		net.minecraft.world.level.block.state.BlockState st = mc.level.getBlockState(bh.getBlockPos());
		net.minecraft.world.level.block.Block b = st.getBlock();
		boolean opens = st.getMenuProvider(mc.level, bh.getBlockPos()) != null
			|| b == net.minecraft.world.level.block.Blocks.FLETCHING_TABLE || gunBench(mc, bh.getBlockPos(), st)
			|| b instanceof net.minecraft.world.level.block.DoorBlock || b instanceof net.minecraft.world.level.block.TrapDoorBlock
			|| b instanceof net.minecraft.world.level.block.FenceGateBlock || b instanceof net.minecraft.world.level.block.ButtonBlock
			|| b instanceof net.minecraft.world.level.block.LeverBlock || b instanceof net.minecraft.world.level.block.ChestBlock
			|| b instanceof net.minecraft.world.level.block.BarrelBlock || b instanceof net.minecraft.world.level.block.ShulkerBoxBlock
			|| b instanceof net.minecraft.world.level.block.EnderChestBlock || b instanceof net.minecraft.world.level.block.BedBlock;
		if (!opens) {
			return false;
		}
		mc.gameMode.useItemOn(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND, bh);
		return true;
	}

	private static final Identifier BENCH_MODEL = Identifier.fromNamespaceAndPath("smp", "gun_bench");

	/**
	 * The Gunsmith's Bench block (smp-polish GunBench): a polished deepslate block wearing an item display of the bench
	 * model. The block alone can't tell it from plain deepslate, the display can.
	 */
	private static boolean gunBench(Minecraft mc, net.minecraft.core.BlockPos pos,
			net.minecraft.world.level.block.state.BlockState st) {
		if (!st.is(net.minecraft.world.level.block.Blocks.POLISHED_DEEPSLATE)) {
			return false;
		}
		ItemStack it = SmpLookAt.smpLook(mc, pos);
		return it != null && BENCH_MODEL.equals(it.get(DataComponents.ITEM_MODEL));
	}

	/** The gun to draw in first person right now, or null. */
	private static SmpGunHold shown() {
		return out != null ? out : held != null && held.started() ? held : null;
	}

	/** Every frame (SmpLock.frame). */
	public static void frame() {
		Minecraft mc = Minecraft.getInstance();
		long now = System.currentTimeMillis();
		float dt = lastFrame == 0 ? 0 : Math.min(0.1f, (now - lastFrame) / 1000f);
		lastFrame = now;
		SmpGunNet.drain();
		if (mc.player == null) {
			held = out = null;
			SmpGunHold.forget();
			return;
		}
		ItemStack hand = mc.player.getMainHandItem();
		Gun g = current();
		int slot = mc.player.getInventory().getSelectedSlot();
		if (held == null ? g != null : g != held.gun || slot != held.slot || !held.known && SmpGunNet.ready(g.id)) {
			change(mc, g, slot, hand, now);
		}
		if (out != null) {
			out.frame(now, KEYS);
			if (now >= out.gone || g == null && (mc.options.keyAttack.isDown() || mc.player.isUsingItem())) {
				putAwayEnd = now;
				out = null;
			}
		}
		boolean free = mc.gui.screen() == null;
		if (!mc.options.keyUse.isDown()) {
			useTaken = false;
		}
		KEYS.presses = held != null && held.known && free ? presses : 0;
		presses = 0;
		KEYS.fire = held != null && held.known && free && mc.options.keyAttack.isDown();
		KEYS.aim = free && !useTaken && mc.options.keyUse.isDown() || aimToggle;
		KEYS.moving = !mc.player.isMovingSlowly() && mc.player.input.getMoveVector().length() > 0.01f;
		keys(now);
		if (held != null) {
			held.wear(hand);
			if (mc.player.isSprinting() && !held.actions.maySprint(now, KEYS)) {
				mc.player.setSprinting(false);       // the gun needs both hands; it comes up over its sprint time
			}
			KEYS.sprinting = mc.player.isSprinting() && !mc.player.isMovingSlowly();
			held.frame(now, KEYS);
		}
		float lowered = Math.max(0, aim - dt / 0.15f);
		aim = held != null && held.started() ? Math.max(held.actions.aim(), lowered) : lowered;
		SmpGunFx.frame(dt);
	}

	/** Another gun, another slot, or none: the one in hand is put away first, then the new one comes up (TaCZ). */
	private static void change(final Minecraft mc, final Gun g, final int slot, final ItemStack hand, final long now) {
		long at = out != null ? out.gone : now;
		if (held != null) {
			boolean stillThere = held.gun == load(gunId(mc.player.getInventory().getItem(held.slot)));
			if (held.started() && stillThere && (g != held.gun || slot != held.slot)) {
				at = now + held.putAway(now);
				out = held;
			} else {
				held.quiet();                       // dropped, or only its numbers are new
			}
			aimToggle = false;
		}
		held = g == null ? null : new SmpGunHold(g, slot, hand, at);
	}

	private static void keys(final long now) {
		while (keyReload != null && keyReload.consumeClick()) {
			if (!SmpCarNet.menuKey(held != null)) {       // in a car the same key opens the car menu (a passenger with a gun reloads)
				reloadNow();
			}
		}
		while (keyZoom != null && keyZoom.consumeClick()) {          // the optic's other sight or zoom level
			SmpCarInput.tapDown = true;                              // (at the wheel: a gear down)
			if (held != null && held.nextSight()) {
				SmpGunHold.play("smpguns:fire_select");
			}
		}
		while (keyFireMode != null && keyFireMode.consumeClick()) {
			if (held != null && SmpGunNet.isAuto(held.gun.id)) {     // only guns that can do both
				if (!SEMI.remove(held.gun.id)) {
					SEMI.add(held.gun.id);
				}
				SmpGunHold.play("smpguns:fire_select");
				held.actions.fireSelect(now);
			}
		}
		while (keyInspect != null && keyInspect.consumeClick()) {
			if (held != null) {
				held.actions.inspect(now);
			}
		}
	}

	/** LocalPlayer.canStartSprinting: not while aiming, firing or reloading with a gun. */
	static boolean noSprint() {
		return held != null && !held.actions.maySprint(System.currentTimeMillis(), KEYS);
	}

	static void toggleAim() {
		aimToggle = !aimToggle;
	}

	/** R / the touch Reload button / a pad button. Pressed too early it happens as soon as the hands are free. */
	static void reloadNow() {
		if (held != null && held.known) {
			int in = held.actions.magazine();
			if (held.reserve() <= 0 && in >= 0 && in < held.actions.magazineCap()) {
				SmpGunNet.nothingToLoad(held.gun.id);       // no reload to play: the server says what is missing
				return;
			}
			held.actions.reload();
			if (held.actions.t.exitAimOnReload) {
				aimToggle = false;
			}
		}
	}

	/** Aim progress (0 hip, 1 sighted in). */
	static float aimProgress() {
		return aim;
	}

	/** An inspect is on: no crosshair over it (the scripts say so). */
	static boolean hideCrosshair() {
		return held != null && held.machine.hideCrosshair;
	}

	static String ammoText() {
		return held == null ? "" : String.valueOf(Math.max(0, held.ammo()));
	}

	/** "  4.25x" for the ammo panel when a magnified optic is fitted (Z cycles levels), else "". */
	static String zoomLabel() {
		float z = held == null || held.look.optic() == null ? 1 : held.zoom();
		return z <= 1 ? "" : "  " + (Math.round(z * 100) / 100f) + "x";
	}

	/** How much the view is magnified right now (1 = not). */
	static float zoomNow() {
		SmpGunHold h = shown();
		return SmpGunView.worldZoom(h == null || h.gun.renew, h == null ? 0 : aim, h == null ? 1 : h.zoom(), System.currentTimeMillis());
	}

	/** How much of the optic's zoom the view itself hasn't done yet (1 = all done, sighted in). */
	static float zoomLeft() {
		SmpGunHold h = shown();
		return h == null ? 1 : h.zoom() / Math.max(1, zoomNow());
	}

	static double lastHandFov = 70;

	/** The gun model's own field of view. */
	private static double handFov(final double fov) {
		SmpGunHold h = shown();
		return lastHandFov = h == null ? fov : fov / 70 * SmpGunView.modelFov(h.gun.renew, aim, h.gun.modelFov, h.aimedFov(), System.currentTimeMillis());
	}

	/** GameRenderer, around the hand pass: 0 = as always, 1 = a sight, 2 = a scope (needs depth + stencil). */
	private static int handStencil() {
		SmpGunHold h = shown();
		SmpGunParts.Attach o = h == null || h.gun.model.bones.get("scope_pos") == null ? null : h.look.optic();
		return o == null || o.optic == null ? 0 : o.scope ? 2 : 1;
	}

	/** Submit space (the hand's pose stack) to view space and back: the model view matrix holds the camera rotation. */
	static Vector3f toView(final Vector3f p) {
		return com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy().transformPosition(p);
	}

	static Matrix4f viewToSubmit() {
		return com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy().invert();
	}

	/** The animation's "camera" bone: shots and reloads move the view a little (TaCZ: with view bobbing on, and less
	 *  the closer the view is zoomed in). World and hand both. */
	private static void cameraShake(final PoseStack ps) {
		SmpGunHold h = shown();
		if (h == null || h.machine.camera.w == 1 || !Minecraft.getInstance().options.bobView().get()
				|| !Minecraft.getInstance().options.getCameraType().isFirstPerson()) {
			return;
		}
		float k = 1 - aim + aim / (float) Math.sqrt(Math.max(1, h.zoom()));
		Quaternionf q = new Quaternionf(h.machine.camera);
		ps.rotate(new Quaternionf().slerp(q, k));
	}

	// ------------------------------------------------------------------ drawing

	private static boolean submit(final float partialTicks, final PoseStack ps, final SubmitNodeCollector collector,
			final PlayerRenderState playerState, final FirstPersonHandsAndItemsRenderState state) {
		SmpGunHold h = shown();
		long now = System.currentTimeMillis();
		var player = Minecraft.getInstance().player;
		if (h == null || player == null) {
			if (held == null && now - putAwayEnd < 200) {              // after a gun, the next item comes up from below
				state.mainHandHeight = state.oldMainHandHeight = Math.min(state.mainHandHeight, (now - putAwayEnd) / 200f);
			}
			return held != null;                                       // (nothing between two guns)
		}
		Gun g = h.gun;
		SmpGunModel m = g.model;
		h.pose(m);
		float a = SmpGunView.aim(aim, now);
		SmpGunView.sway(m.bones.get("root"), a, state.viewXRot - state.xBob, state.viewYRot - state.yBob, player.onGround(),
			(float) (player.getY() - player.yOld), now);
		SmpGunParts.Attach optic = m.bones.get("scope_pos") == null ? null : h.look.optic();
		ps.pushPose();
		ps.translate(0, 1.5f, 0);
		ps.rotate(new Quaternionf().rotationZ((float) Math.PI));
		ps.translate(0, 1.5f, 0);
		Matrix4f pose = ps.last().pose();
		pose.mul(SmpGunView.position(g, optic, h.view(), a, optic == null ? g : optic, now));
		pose.translate(0, -1.5f, 0);
		SmpGunView.constrain(m, pose, com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy(), h.machine.holdMove, h.machine.holdTurn, a);
		ps.last().normal().set(new Matrix3f(pose));
		int light = playerState.avatarRenderState.lightCoords;
		SmpGunParts.drawOptic(m, h.look, ps, collector, light, aim);
		List<SmpGunModel.Part> parts = m.snapshot();   // frozen now: the callback runs later in the frame
		collector.submitCustomGeometry(ps, RenderTypes.entityCutoutCull(g.texture),
			(p, vc) -> SmpGunModel.draw(parts, p, vc, light, OverlayTexture.NO_OVERLAY));
		SmpGunParts.draw(m, h.look, ps, collector, light, true, true);
		muzzleFlash(h, m, ps, collector, now);
		shells(h, m, ps, collector, light, now);
		arm(m, "lefthand_pos", false, ps, collector, playerState, light);
		arm(m, "righthand_pos", true, ps, collector, playerState, light);
		ps.popPose();
		return true;
	}

	/**
	 * Ejected cases (TaCZ ShellRender): each takes the ejection port's pose the first frame it's drawn and then flies on
	 * its own, thrown sideways and up, spinning, falling: v·t + ½·a·t² in the port's frame.
	 */
	private static void shells(final SmpGunHold h, final SmpGunModel m, final PoseStack ps, final SubmitNodeCollector collector,
			final int light, final long now) {
		Gun g = h.gun;
		for (SmpGunHold.Shell s : h.shells) {
			if (s.pose == null) {
				List<SmpGunModel.Bone> port = m.path(s.port == 0 ? "shell" : "shell_" + s.port);
				if (port == null) {
					continue;
				}
				ps.pushPose();
				m.boneTransform(port, ps);
				s.pose = new Matrix4f(ps.last().pose());
				s.normal = new Matrix3f(ps.last().normal());
				ps.popPose();
			}
			float t = (now - s.t) / 1000f;
			float x = (g.shellV[0] + s.rx) * t + 0.5f * g.shellA[0] * t * t;
			float y = (g.shellV[1] + s.ry) * t + 0.5f * g.shellA[1] * t * t;
			float z = (g.shellV[2] + s.rz) * t + 0.5f * g.shellA[2] * t * t;
			PoseStack p = new PoseStack();
			p.last().pose().set(s.pose);
			p.last().normal().set(s.normal);
			p.translate(-x, -y, z);
			p.rotate(new Quaternionf().rotationX((float) Math.toRadians(-t * g.shellW[0])));
			p.rotate(new Quaternionf().rotationY((float) Math.toRadians(-t * g.shellW[1])));
			p.rotate(new Quaternionf().rotationZ((float) Math.toRadians(t * g.shellW[2])));
			p.translate(0, -1.5f, 0);
			List<SmpGunModel.Part> parts = g.shellParts;
			collector.submitCustomGeometry(p, RenderTypes.entityCutoutCull(g.shellTex),
				(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		}
	}

	private static final Identifier FLASH = Identifier.fromNamespaceAndPath("smpguns", "textures/flash/common_muzzle_flash.png");
	private static long flashAt;
	private static float flashSpin;

	static void flash() {
		flashAt = System.currentTimeMillis();
		flashSpin = (float) (Math.random() * Math.PI * 2);
	}

	/** Two crossed additive quads at the muzzle (or the end of what is fitted there) for one or two frames. */
	private static void muzzleFlash(final SmpGunHold h, final SmpGunModel m, final PoseStack ps, final SubmitNodeCollector collector,
			final long now) {
		long age = now - flashAt;
		List<SmpGunModel.Bone> path = m.path("muzzle_flash");
		if (age > 55 || path == null) {
			return;
		}
		float k = 1 - age / 55f;
		float size = h.gun.flashScale * (0.8f + 0.4f * k);
		SmpGunParts.Attach mz = h.look.parts().get("muzzle");
		ps.pushPose();
		m.boneTransform(path, ps);
		ps.translate(0, 0, mz == null ? 0 : -mz.flashOffset);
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
	 * A gun in the world, at rest, as its TaCZ model (GunItemTransforms): in someone's hand (other players, ourselves in F5:
	 * `at` = thirdperson_hand), on the ground (ground) or in an item frame (fixed). The pose stack is where vanilla would
	 * draw the item's centre. False = not a gun / not loaded: vanilla draws the item.
	 */
	private static boolean world(final ItemStack stack, final PoseStack ps, final SubmitNodeCollector collector, final int light,
			final String at) {
		String id = gunId(stack);
		Gun g = id == null ? null : load(id);
		if (g == null) {
			return false;
		}
		if (collector == null) {
			return true;                        // (only asking)
		}
		SmpGunModel m = g.model;
		for (SmpGunModel.Bone b : m.bones.values()) {
			b.resetAnim();
		}
		String raw = SmpGunParts.raw(stack);
		SmpGunParts.Look look = SmpGunParts.look(g, raw);
		List<SmpGunModel.Part> parts = WORLD.computeIfAbsent(id + "|" + raw, k -> {
			SmpGunParts.showFor(m, look, true, true);
			if (m.bones.get("additional_magazine") != null) {
				m.bones.get("additional_magazine").hidden = true;
			}
			return m.snapshot();
		});
		float[] sc = at.equals("ground") ? g.groundScale : at.equals("fixed") ? g.frameScale : g.handScale;
		ps.pushPose();
		ps.translate(0, 1.5f, 0);             // vanilla's builtin/entity (-0.5) + TaCZ's (0.5, 2.0, 0.5)
		ps.scale(-1, -1, 1);
		ps.translate(0, 1.5f, 0);
		List<SmpGunModel.Bone> path = m.path(at);
		for (int i = path == null ? -1 : path.size() - 1; i >= 0; i--) {
			SmpGunModel.Bone b = path.get(i);
			ps.rotate(new Quaternionf().rotationX(-b.xRot));
			ps.rotate(new Quaternionf().rotationY(-b.yRot));
			ps.rotate(new Quaternionf().rotationZ(-b.zRot));
			ps.translate(-b.x * sc[0] / 16f, (b.parent != null ? -b.y / 16f : 1.5f - b.y / 16f) * sc[1], -b.z * sc[2] / 16f);
		}
		ps.scale(sc[0], sc[1], sc[2]);        // GunItemTransforms.applyScale, around (0, 1.5, 0)
		ps.translate(0, -1.5f, 0);
		collector.submitCustomGeometry(ps, RenderTypes.entityCutoutCull(g.texture),
			(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		SmpGunParts.draw(m, look, ps, collector, light, false, !at.equals("ground") && !at.equals("fixed"));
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
}
