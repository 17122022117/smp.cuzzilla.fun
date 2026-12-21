// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;

/**
 * What hangs on a gun and what the gun shows because of it (docs/GUNS-PLAN.md § Attachments): TaCZ's
 * BedrockGunModel (visibility rules), AttachmentRender, BeamRenderer and TextShowRender. The numbers an attachment
 * changes are the server's (except how fast it sights in: the client aims).
 */
final class SmpGunParts {
	static final class Text {
		String text, align;
		int color;
		float scale, max;
	}

	static final class Attach {
		final String id, type;
		int magLevel;
		boolean hasModel, scope, sight, showMount, showMuzzle;
		float[] zooms = {1}, viewsFov = {70};
		float[] lens = lens(null);
		int[] views = {1};
		float heightAdjust;                        // blocks: how much lower the gun sits at the hip with this optic
		String adapter;                            // the gun's own part this one switches on (attachment_adapter)
		float aimAdd, aimPercent, aimMul = 1;
		int laserColor;
		float flashOffset;                         // how much further out the muzzle flash is, blocks
		float laserLength, laserWidth, laserLength3, laserWidth3;    // length 0: no laser
		final Map<String, Text> texts = new HashMap<>();
		Identifier tex;
		// loaded with the model
		SmpGunModel model;
		List<SmpGunModel.Part> world = List.of();  // third person, dropped, and anything that isn't an optic
		SmpOptic optic;

		Attach(final String id, final String type) {
			this.id = id;
			this.type = type;
		}

		/** TaCZ BedrockAttachmentModel.getScopeViewPath. */
		List<SmpGunModel.Bone> viewPath(final int view) {
			List<SmpGunModel.Bone> p = model == null ? null : model.path(view <= 0 ? "scope_view" : "scope_view_" + (view + 1));
			return p != null || model == null ? p : model.path("scope_view");
		}
	}

	/** A gun's parts: what is fitted, else the gun's own default part for that slot. */
	record Look(Map<String, Attach> parts, Map<String, Attach> fitted, int magLevel) {
		Attach optic() {
			return parts.get("scope");
		}
	}

	private static final String[] MOUNTS = {"muzzle", "grip", "laser", "stock"};     // (the optic is drawn first)
	private static Map<String, Attach> all;
	private static final Map<String, Look> LOOKS = new HashMap<>();

	private SmpGunParts() {
	}

	static void reset() {
		all = null;
		LOOKS.clear();
	}

	// ------------------------------------------------------------------ data

	private static float num(final JsonObject o, final String key, final float dflt) {
		return o.has(key) ? o.get(key).getAsFloat() : dflt;
	}

	private static boolean flag(final JsonObject o, final String key, final boolean dflt) {
		return o.has(key) ? o.get(key).getAsBoolean() : dflt;
	}

	private static float[] floats(final JsonArray a) {
		float[] out = new float[a.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = a.get(i).getAsFloat();
		}
		return out;
	}

	/** TaCZ ScopeLensConfig: its defaults (every scope has them, scope_lens or not) and init()'s clamps. Order: distortion,
	 *  aberration, edge width, vignette strength + width, the tint already mixed by its strength (r, g, b), vision mode
	 *  (ScopeVisionMode's ordinal), vision gain, vision noise. */
	static float[] lens(final JsonObject o) {
		int tint = color(o != null && o.has("tint") ? o.get("tint").getAsString() : "#70AEE8", 0x70AEE8);
		float strength = clamp(o, "tint_strength", 0.2f, 0, 1);
		int m = o != null && o.has("vision_mode") && o.get("vision_mode").isJsonPrimitive() ? SmpThermal.mode(o.get("vision_mode").getAsString()) : 0;
		return new float[] {clamp(o, "distortion", 0.05f, 0, 0.2f), clamp(o, "aberration", 0.007f, 0, 0.03f),
			clamp(o, "edge_width", 0.35f, 0, 2), clamp(o, "vignette_strength", 1, 0, 1), clamp(o, "vignette_width", 0.35f, 0, 2),
			1 + ((tint >> 16 & 255) / 255f - 1) * strength, 1 + ((tint >> 8 & 255) / 255f - 1) * strength, 1 + ((tint & 255) / 255f - 1) * strength,
			Math.max(0, m), clamp(o, "vision_gain", 3, 1, 12), clamp(o, "vision_noise", 0.025f, 0, 0.2f)};
	}

	private static float clamp(final JsonObject o, final String key, final float dflt, final float min, final float max) {
		float v = o == null ? dflt : num(o, key, dflt);
		return Float.isFinite(v) ? Math.max(min, Math.min(max, v)) : dflt;
	}

	private static int color(final String hex, final int dflt) {
		try {
			return Integer.decode(hex) & 0xFFFFFF;
		} catch (NumberFormatException e) {
			return dflt;
		}
	}

	static void texts(final JsonObject from, final Map<String, Text> to) {
		for (Map.Entry<String, JsonElement> e : from.entrySet()) {
			JsonObject o = e.getValue().getAsJsonObject();
			Text t = new Text();
			t.text = o.get("text").getAsString();
			t.align = o.has("align") ? o.get("align").getAsString() : "center";
			t.color = 0xFF000000 | color(o.has("color") ? o.get("color").getAsString() : "#FFFFFF", 0xFFFFFF);
			t.scale = num(o, "scale", 1);
			t.max = o.has("rangefinder") ? num(o.getAsJsonObject("rangefinder"), "max_distance", 256) : 0;
			to.put(e.getKey(), t);
		}
	}

	private static Attach parse(final String id, final JsonObject o) {
		Attach a = new Attach(id, o.get("type").getAsString());
		a.hasModel = flag(o, "model", false);
		a.scope = flag(o, "scope", false);
		a.sight = flag(o, "sight", false);
		a.showMount = flag(o, "show_mount", true);
		a.showMuzzle = flag(o, "show_muzzle", false);
		a.adapter = o.has("adapter") ? o.get("adapter").getAsString() : null;
		a.heightAdjust = num(o, "idle_scope_height_adjust", 0) / 16f;
		a.viewsFov = new float[] {num(o, "fov", 70)};
		a.flashOffset = num(o, "muzzle_flash_offset", 0) / 16f;
		a.lens = lens(o.has("scope_lens") && o.get("scope_lens").isJsonObject() ? o.getAsJsonObject("scope_lens") : null);
		if (o.has("zoom") && o.get("zoom").isJsonArray() && o.getAsJsonArray("zoom").size() > 0) {
			a.zooms = floats(o.getAsJsonArray("zoom"));
		}
		if (o.has("views_fov")) {
			a.viewsFov = floats(o.getAsJsonArray("views_fov"));
		}
		if (o.has("views")) {
			float[] v = floats(o.getAsJsonArray("views"));
			a.views = new int[v.length];
			for (int i = 0; i < v.length; i++) {
				a.views[i] = (int) v[i];
			}
		}
		if (o.has("laser") && o.get("laser").isJsonObject()) {        // LaserConfig's defaults
			JsonObject l = o.getAsJsonObject("laser");
			a.laserColor = color(l.has("default_color") ? l.get("default_color").getAsString() : "#FF0000", 0xFF0000);
			a.laserLength = num(l, "length", 25);
			a.laserWidth = num(l, "width", 0.008f);
			a.laserLength3 = num(l, "third_person_length", 2);
			a.laserWidth3 = num(l, "third_person_width", 0.008f);
		}
		if (o.has("text_show")) {
			texts(o.getAsJsonObject("text_show"), a.texts);
		}
		if (o.has("data")) {
			JsonObject d = o.getAsJsonObject("data");
			a.magLevel = (int) num(d, "extended_mag_level", 0);
			if (d.has("ads") && d.get("ads").isJsonObject()) {
				JsonObject m = d.getAsJsonObject("ads");
				a.aimAdd = num(m, "addend", 0);
				a.aimPercent = num(m, "percent", 0);
				a.aimMul = num(m, "multiplier", 1);
			}
		}
		if (a.hasModel) {
			a.tex = Identifier.fromNamespaceAndPath("smpguns", "textures/attachment/" + id + ".png");
		}
		return a;
	}

	static Attach attach(final String id) {
		if (all == null) {
			all = new HashMap<>();
			JsonObject root = SmpGuns.json(Identifier.fromNamespaceAndPath("smpguns", "attachments.json"));
			if (root != null) {
				root.entrySet().forEach(e -> all.put(e.getKey(), parse(e.getKey(), e.getValue().getAsJsonObject())));
			}
		}
		Attach a = all.get(id);
		if (a != null && a.hasModel && a.model == null) {
			JsonObject geo = SmpGuns.json(Identifier.fromNamespaceAndPath("smpguns", "geo/attachment/" + id + ".json"));
			if (geo == null) {
				a.hasModel = false;
				return a;
			}
			a.model = SmpGunModel.parse(geo);
			hide(a.model, "laser_beam", "rangefinder_impact_prediction_pos");
			a.texts.keySet().forEach(t -> hide(a.model, t));
			if (a.scope || a.sight) {
				a.optic = new SmpOptic(a.model, a.scope, a.sight);
				a.optic.lens = a.lens;
				a.world = a.optic.worldParts();
			} else {
				a.world = a.model.snapshot();
			}
		}
		return a;
	}

	static void hide(final SmpGunModel m, final String... bones) {
		for (String b : bones) {
			show(m, b, false);
		}
	}

	private static void show(final SmpGunModel m, final String bone, final boolean visible) {
		SmpGunModel.Bone b = m.bones.get(bone);
		if (b != null) {
			b.hidden = !visible;
		}
	}

	/** "type=id;type=id" from the item (the server keeps it in its PDC, which reaches us in custom_data). */
	static String raw(final ItemStack stack) {
		net.minecraft.world.item.component.CustomData cd = stack == null ? null : stack.get(DataComponents.CUSTOM_DATA);
		return cd == null ? "" : cd.copyTag().getCompoundOrEmpty("PublicBukkitValues").getStringOr("smppolish:attachments", "");
	}

	static Look look(final SmpGuns.Gun g, final String raw) {
		return LOOKS.computeIfAbsent(g.id + "|" + raw, k -> {
			Map<String, Attach> fitted = new HashMap<>(), parts = new HashMap<>();
			g.defaultParts.forEach((type, id) -> {
				Attach a = attach(id);
				if (a != null) {
					parts.put(type, a);
				}
			});
			for (String part : raw.split(";")) {
				int eq = part.indexOf('=');
				Attach a = eq > 0 ? attach(part.substring(eq + 1)) : null;
				if (a != null) {
					fitted.put(a.type, a);
				}
			}
			parts.putAll(fitted);
			return new Look(parts, fitted, parts.containsKey("extended_mag") ? parts.get("extended_mag").magLevel : 0);
		});
	}

	/** A silencer on the muzzle (the id says so: brakes and compensators don't quiet a gun). */
	static boolean silenced(final Look l) {
		Attach mz = l.fitted.get("muzzle");
		return mz != null && mz.id.contains("silencer");
	}

	/** TaCZ AdsModifier: how long sighting in takes with these parts. */
	static long aimMs(final long base, final Look l) {
		float add = 0, percent = 1, mul = 1;
		for (Attach a : l.parts.values()) {
			add += a.aimAdd;
			percent += a.aimPercent;
			mul *= a.aimMul;
		}
		return Math.max(20, Math.round((base + add * 1000) * Math.max(0, percent) * mul));
	}

	// ------------------------------------------------------------------ what the gun shows

	/** BedrockGunModel: sights fold under an optic, the magazine fits its size, covers and stocks follow the parts. */
	static void showFor(final SmpGunModel m, final Look l, final boolean barrel, final boolean magazine) {
		Map<String, Attach> att = l.parts;
		Attach optic = att.get("scope");
		boolean scope = optic != null, under = att.containsKey("grip") || att.containsKey("laser");
		show(m, "bullet_in_barrel", barrel);
		show(m, "bullet_in_mag", magazine);
		show(m, "bullet_chain", magazine);
		show(m, "mount", scope && optic.showMount);
		show(m, "carry", !scope);
		show(m, "sight", !scope);
		show(m, "sight_folded", scope);
		show(m, "handguard_default", !under);
		show(m, "handguard_tactical", under);
		show(m, "mag_standard", l.magLevel == 0);
		for (int i = 1; i <= 3; i++) {
			show(m, "mag_extended_" + i, l.magLevel == i);
		}
		for (String type : MOUNTS) {
			show(m, type + "_default", !att.containsKey(type));
		}
		show(m, "extended_mag_default", !att.containsKey("extended_mag"));
		if (att.containsKey("muzzle")) {
			show(m, "muzzle_default", att.get("muzzle").showMuzzle);
		}
		SmpGunModel.Bone adapters = m.bones.get("attachment_adapter");
		if (adapters != null) {
			for (SmpGunModel.Bone b : adapters.children) {
				b.hidden = true;
				for (Attach a : att.values()) {
					b.hidden &= !b.name.equals(a.adapter);
				}
			}
		}
	}

	// ------------------------------------------------------------------ drawing

	/** First person: the optic, before the gun (its lens decides where the gun may be drawn). */
	static void drawOptic(final SmpGunModel m, final Look l, final PoseStack ps, final SubmitNodeCollector collector,
			final int light, final float aim) {
		Attach a = l.optic();
		List<SmpGunModel.Bone> pos = a == null || a.optic == null ? null : m.path("scope_pos");
		if (pos == null) {
			return;
		}
		ps.pushPose();
		m.boneTransform(pos, ps);
		ps.translate(0, -1.5f, 0);
		SmpThermal.seen((int) a.lens[8]);         // scope_lens.vision_mode
		com.mojang.renderpearl.backend.opengl.SmpLens.vision((int) a.lens[8], SmpThermal.mask());
		a.optic.submit(ps, collector, a.tex, light, aim);
		beam(a, ps, collector, true);
		drawTexts(a.model, a.texts, ps, collector, aim);
		ps.popPose();
	}

	/**
	 * Everything else that is fitted, at its `<type>_pos` bone; not in first person: the optic too. `held` = in a hand
	 * (first person or a player's): only then is a laser on (BeamRenderer.renderLaserBeam draws for firstPerson() and
	 * THIRD_PERSON_RIGHT_HAND and nothing else), so a gun on the ground or in an item frame shines no beam.
	 */
	static void draw(final SmpGunModel m, final Look l, final PoseStack ps, final SubmitNodeCollector collector, final int light,
			final boolean firstPerson, final boolean held) {
		for (String type : MOUNTS) {
			mounted(m, l.parts.get(type), type, ps, collector, light, firstPerson, held);
		}
		if (!firstPerson) {
			mounted(m, l.parts.get("scope"), "scope", ps, collector, light, false, held);
		}
	}

	private static void mounted(final SmpGunModel m, final Attach a, final String type, final PoseStack ps,
			final SubmitNodeCollector collector, final int light, final boolean firstPerson, final boolean held) {
		List<SmpGunModel.Bone> pos = a == null || a.model == null ? null : m.path(type + "_pos");
		if (pos == null) {
			return;
		}
		ps.pushPose();
		m.boneTransform(pos, ps);
		ps.translate(0, -1.5f, 0);
		List<SmpGunModel.Part> parts = a.world;
		collector.submitCustomGeometry(ps, RenderTypes.entityCutoutCull(a.tex),
			(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		if (held) {
			beam(a, ps, collector, firstPerson);
		}
		ps.popPose();
	}

	/** BeamRenderer: a thin box out of the emitter, fading with distance. */
	private static void beam(final Attach a, final PoseStack ps, final SubmitNodeCollector collector, final boolean firstPerson) {
		if (a.laserLength <= 0) {
			return;
		}
		float len = firstPerson ? a.laserLength : a.laserLength3, w = (firstPerson ? a.laserWidth : a.laserWidth3) / 2;
		int head = 0xFF000000 | a.laserColor, tail = a.laserColor;
		for (int i = 1; i < 9; i++) {
			List<SmpGunModel.Bone> path = a.model.path(i == 1 ? "laser_beam" : "laser_beam_" + i);
			if (path == null) {
				break;
			}
			ps.pushPose();
			a.model.boneTransform(path, ps);
			collector.submitCustomGeometry(ps, RenderTypes.lightning(), (pose, vc) -> {
				side(vc, pose, -w, -w, -w, w, len, head, tail);
				side(vc, pose, -w, w, w, w, len, head, tail);
				side(vc, pose, w, w, w, -w, len, head, tail);
				side(vc, pose, w, -w, -w, -w, len, head, tail);
			});
			ps.popPose();
		}
	}

	private static void side(final VertexConsumer vc, final PoseStack.Pose pose, final float x0, final float y0, final float x1,
			final float y1, final float len, final int head, final int tail) {
		vc.addVertex(pose, x0, y0, 0).setColor(head);
		vc.addVertex(pose, x1, y1, 0).setColor(head);
		vc.addVertex(pose, x1, y1, -len).setColor(tail);
		vc.addVertex(pose, x0, y0, -len).setColor(tail);
		vc.addVertex(pose, x0, y0, -len).setColor(tail);          // and seen from inside
		vc.addVertex(pose, x1, y1, -len).setColor(tail);
		vc.addVertex(pose, x1, y1, 0).setColor(head);
		vc.addVertex(pose, x0, y0, 0).setColor(head);
	}

	/** TextShowRender: the ammo counter and the range finder some optics (and guns) carry. */
	static void drawTexts(final SmpGunModel m, final Map<String, Text> texts, final PoseStack ps, final SubmitNodeCollector collector,
			final float aim) {
		for (Map.Entry<String, Text> e : texts.entrySet()) {
			List<SmpGunModel.Bone> path = m.path(e.getKey());
			Text t = e.getValue();
			String s = t.text.replace("%ammo_count%", SmpGuns.ammoText());
			if (s.contains("%rangefinder%")) {
				s = s.replace("%rangefinder%", aim < 0.9f ? "---" : range(t.max));
			}
			if (path == null || s.isBlank()) {
				continue;
			}
			Font font = Minecraft.getInstance().font;
			int width = font.width(s);
			float x = t.align.equals("center") ? -(width / 2) : t.align.equals("right") ? -width : 0;
			ps.pushPose();
			m.boneTransform(path, ps);
			ps.rotate(new Quaternionf().rotationZ((float) Math.PI));
			float k = 0.006666667f;
			ps.scale(k * t.scale, -k * t.scale, -k);
			collector.order(1).submitText(ps, x, -4.5f, Component.literal(s).getVisualOrderText(), false, Font.DisplayMode.NORMAL,
				0xF000F0, t.color, 0, 0);
			ps.popPose();
		}
	}

	private static long rangedAt;
	private static String ranged = "---";

	/** RangefinderManager: blocks to whatever is under the crosshair, looked up every other tick. */
	private static String range(final float max) {
		long now = System.currentTimeMillis();
		Minecraft mc = Minecraft.getInstance();
		if (now - rangedAt < 100 || mc.player == null || mc.level == null) {
			return ranged;
		}
		rangedAt = now;
		net.minecraft.world.phys.Vec3 eye = mc.player.getEyePosition(1), look = mc.player.getViewVector(1), end = eye.add(look.scale(max));
		net.minecraft.world.phys.HitResult block = mc.level.clip(new net.minecraft.world.level.ClipContext(eye, end,
			net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, mc.player));
		double d = block.getType() == net.minecraft.world.phys.HitResult.Type.MISS ? Double.MAX_VALUE : eye.distanceTo(block.getLocation());
		for (net.minecraft.world.entity.Entity e : mc.level.getEntities(mc.player,
				mc.player.getBoundingBox().expandTowards(look.scale(max)).inflate(1), x -> x.isPickable() && !x.isSpectator() && x.isAlive())) {
			java.util.Optional<net.minecraft.world.phys.Vec3> hit = e.getBoundingBox().clip(eye, end);
			if (hit.isPresent()) {
				d = Math.min(d, eye.distanceTo(hit.get()));
			}
		}
		ranged = d == Double.MAX_VALUE ? "---" : String.valueOf(Math.round(d));
		return ranged;
	}
}
