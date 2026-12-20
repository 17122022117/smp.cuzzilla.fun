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
	public static KeyMapping keyReload, keyInspect, keyFireMode, keyZoom;
	private static int zoomStep;            // which of the optic's zoom levels (TaCZ "zoom": [..]), Z cycles
	/** Automatic guns switched to single shots with the fire-mode key (G), per gun id, for this session. */
	private static final java.util.Set<String> SEMI = new java.util.HashSet<>();

	/** Firing automatically right now: an automatic gun not switched to semi. */
	static boolean autoNow(final String id) {
		return SmpGunNet.isAuto(id) && !SEMI.contains(id);
	}

	static final class Gun {
		final String id, tid;
		final SmpGunModel model;
		final Map<String, SmpGunAnim> anims;
		final Map<String, SmpGunAnim> defaults;
		final Identifier texture, hud;
		final List<SmpGunModel.Bone> idlePath, ironPath;
		final String shootSound;
		String silenceSound;                    // TaCZ display sounds.silence: with a silencer on the muzzle
		Map<String, String> soundAlias = Map.of();   // a sound TaCZ never shipped -> a real one (meta.json sound_alias)
		final float ironZoom;
		float flashScale = 0.5f;
		float modelFov = 70;                    // TaCZ display model_fov: first person at the hip
		float[] tpScale = {0.6f, 0.6f, 0.6f};   // display transform.scale.thirdperson
		// TaCZ meta (pack meta.json): the bolt/pump cycles after each shot; when a case flies out; the shell itself
		boolean manual;
		String eject = "shot";
		float ejectS;
		List<SmpGunModel.Part> shellParts;
		Identifier shellTex;
		float[] shellV = {5, 2, 1}, shellR = {1, 1, 0.25f}, shellA = {0, -10, 0}, shellW = {360, -1200, 90};
		float shellLife = 1f;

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
		"attachment_adapter", "scope_pos", "muzzle_pos", "grip_pos", "laser_pos", "stock_pos"};
	/** Mount types drawn at their `<type>_pos` bone (extended mags switch the gun's own magazine bones instead). */
	private static final String[] MOUNTS = {"scope", "muzzle", "grip", "laser", "stock"};

	// ------------------------------------------------------------------ attachments (docs/GUNS-PLAN.md § Attachments)

	static final class Attach {
		final String id, type;
		final int magLevel;
		List<SmpGunModel.Part> parts;      // null: no model (extended mags) or not loaded; hip view
		List<SmpGunModel.Part> lens = List.of();   // the eyepiece shape: a depth-only window, see drawAttachments
		boolean lensGlass;                         // a ringed eyepiece gets dark glass; a holo window is clear already
		List<String> hideBones = List.of();        // per-optic fix (client/guns.json optic_hide_bones: the C79's slats)
		boolean ownGlass;                          // optic_own_glass: no added eyepiece (window + tint) for this optic
		List<SmpGunModel.Part> partsAimed; // optics, sighted in: eyepiece ring + reticle shown
		SmpGunModel model;
		SmpOptic optic;                    // TaCZ's own eyepiece drawing (stencil), else null
		float fov = 70;                    // TaCZ: the gun model's FOV once aimed
		Identifier tex;
		float zoom = 1;
		float[] zooms = {1};
		float heightAdjust;
		boolean scope;                     // a magnified scope (CoD-style black mask around it), not a red dot
		int laserColor;                    // lasers: TaCZ "laser" default_color / length (blocks, fades out)
		float laserLength;

		Attach(final String id, final String type, final int magLevel) {
			this.id = id;
			this.type = type;
			this.magLevel = magLevel;
		}
	}

	private static Map<String, Attach> attachInfo;
	private static final java.util.Set<String> STENCIL_SPIKE = java.util.Set.of("scope_acog_ta31");
	static final Identifier WHITE = Identifier.withDefaultNamespace("textures/block/white_concrete.png");

	/** The held gun's optic when it's drawn with the stencil, else null. */
	private static Attach stencilOptic() {
		Minecraft mc = Minecraft.getInstance();
		if (held == null || mc.player == null || held.model.bones.get("scope_pos") == null) {
			return null;
		}
		Attach o = attachmentsOf(mc.player.getMainHandItem()).get("scope");
		return o != null && o.optic != null ? o : null;
	}

	/** GameRenderer, around the hand pass: 0 = as always, 1 = a sight, 2 = a scope (needs depth + stencil). */
	private static int handStencil() {
		Attach o = stencilOptic();
		return o == null ? 0 : o.scope ? 2 : 1;
	}

	/** Submit space (the hand's pose stack) to view space and back: the model view matrix holds the camera rotation. */
	static Vector3f toView(final Vector3f p) {
		return com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy().transformPosition(p);
	}

	static Matrix4f viewToSubmit() {
		return com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy().invert();
	}

	/** TaCZ applyGunModelFovModifying: the gun model's own FOV at the hip and aimed, eased in. */
	private static double handFov(final double fov) {
		Attach o = stencilOptic();
		if (o == null) {
			return fov;
		}
		double k = aim <= 0 ? 0 : aim >= 1 ? 1 : Math.pow(2, 10 * aim - 10);
		return fov / 70 * (held.modelFov + (o.fov - held.modelFov) * k);
	}

	/** TaCZ's eyepiece bones: ocular, oculars, ocular_ring, ocular_scope*, ocular_sight*. Not "ocular0" (the ACOG's
	 *  rear housing is ordinary geometry: a prefix rule hid it and cut a window through it, owner 2026-12-15). */
	private static final Identifier LENS_TEX = Identifier.withDefaultNamespace("textures/block/white_concrete.png");   // ~flat white, tinted
	private static final int LENS_TINT = 0x7318222E;   // ARGB: ~45 % dark blue-grey glass

	/**
	 * One clean shape for an eyepiece, in the optic's model space. TaCZ's eyepiece masks are stencil-only geometry:
	 * overlapping slices (8x: 8 of them) or a square bigger than the eyepiece (retro 2x), clipped by the stencil. Drawn
	 * as they are, the tint stacked unevenly (streaks) and the square floated outside the scope (owner 2026-12-15). So:
	 * the plane of the largest lens face, centred on the lens; with an eyepiece ring, a disc filling the ring's inside;
	 * without one (holo windows), that largest face alone.
	 */
	/** The last ringed lens lensShape built: centre, plane normal, radius (model space), for clearTunnel. */
	private static org.joml.Vector3f lensC, lensN;
	private static float lensR;

	/**
	 * Faces inside the eyepiece's cylinder near the lens plane go: TaCZ's stencil covered them (the C79 paints solid
	 * black ones in the eyepiece tunnel, a black disc at the hip). Behind the lens the window mask hides things anyway.
	 */
	static List<SmpGunModel.Part> clearTunnel(final List<SmpGunModel.Part> parts) {
		if (lensC == null) {
			return parts;
		}
		List<SmpGunModel.Part> out = new java.util.ArrayList<>();
		for (SmpGunModel.Part p : parts) {
			float[] q = p.quads();
			float[] keep = new float[q.length];
			int n = 0;
			for (int i = 0; i + 31 < q.length; i += 32) {
				boolean inside = true;
				org.joml.Vector3f[] v = new org.joml.Vector3f[4];
				org.joml.Vector3f mid = new org.joml.Vector3f();
				for (int k = 0; k < 4; k++) {
					v[k] = p.pose().transformPosition(q[i + k * 8], q[i + k * 8 + 1], q[i + k * 8 + 2], new org.joml.Vector3f());
					mid.add(v[k]);
					inside &= inTunnel(v[k], 1.5f);
				}
				mid.div(4);
				if (!inside && inTunnel(mid, 3f)) {
					// a cap across the eyepiece (bigger than the ring, so its corners are outside): parallel to the lens
					org.joml.Vector3f fn = new org.joml.Vector3f(v[2]).sub(v[0]).cross(new org.joml.Vector3f(v[3]).sub(v[1]));
					inside = fn.lengthSquared() > 1e-8f && Math.abs(fn.normalize().dot(lensN)) > 0.9f;
				}
				if (!inside) {
					System.arraycopy(q, i, keep, n, 32);
					n += 32;
				}
			}
			out.add(n == q.length ? p : new SmpGunModel.Part(p.pose(), p.normal(), java.util.Arrays.copyOf(keep, n)));
		}
		return out;
	}

	/** Within the eyepiece's radius, and at most `depth` radii in front of / behind the lens plane. */
	private static boolean inTunnel(final org.joml.Vector3f p, final float depth) {
		org.joml.Vector3f v = new org.joml.Vector3f(p).sub(lensC);
		float along = v.dot(lensN);
		v.sub(new org.joml.Vector3f(lensN).mul(along));
		return v.length() < lensR * 0.97f && Math.abs(along) < lensR * depth;
	}

	static List<SmpGunModel.Part> lensShape(final List<SmpGunModel.Part> lens, final List<SmpGunModel.Part> ring) {
		lensC = null;
		List<org.joml.Vector3f> pts = new java.util.ArrayList<>();
		float[] best = null;
		float bestArea = 0;
		org.joml.Vector3f bestN = null;
		for (SmpGunModel.Part p : lens) {
			float[] q = p.quads();
			for (int i = 0; i + 31 < q.length; i += 32) {
				org.joml.Vector3f[] v = new org.joml.Vector3f[4];
				for (int k = 0; k < 4; k++) {
					v[k] = p.pose().transformPosition(q[i + k * 8], q[i + k * 8 + 1], q[i + k * 8 + 2], new org.joml.Vector3f());
					pts.add(v[k]);
				}
				org.joml.Vector3f n = new org.joml.Vector3f(v[2]).sub(v[0]).cross(new org.joml.Vector3f(v[3]).sub(v[1]));
				float area = n.length() / 2;
				if (area > bestArea) {
					bestArea = area;
					bestN = n.normalize();
					best = new float[32];
					for (int k = 0; k < 4; k++) {
						best[k * 8] = v[k].x;
						best[k * 8 + 1] = v[k].y;
						best[k * 8 + 2] = v[k].z;
						best[k * 8 + 3] = 0.5f;
						best[k * 8 + 4] = 0.5f;
						best[k * 8 + 5] = bestN.x;
						best[k * 8 + 6] = bestN.y;
						best[k * 8 + 7] = bestN.z;
					}
				}
			}
		}
		if (best == null) {
			return List.of();
		}
		org.joml.Matrix4f id = new org.joml.Matrix4f();
		org.joml.Matrix3f idN = new org.joml.Matrix3f();
		if (ring.isEmpty()) {
			return List.of(new SmpGunModel.Part(id, idN, twoSided(best)));
		}
		// centre: the lens points' middle, on the plane; radius: the ring's nearest point to it, in the plane
		org.joml.Vector3f c = new org.joml.Vector3f();
		for (org.joml.Vector3f v : pts) {
			c.add(v);
		}
		c.div(pts.size());
		float r = Float.MAX_VALUE;
		for (SmpGunModel.Part p : ring) {
			float[] q = p.quads();
			for (int i = 0; i + 7 < q.length; i += 8) {
				org.joml.Vector3f v = p.pose().transformPosition(q[i], q[i + 1], q[i + 2], new org.joml.Vector3f()).sub(c);
				v.sub(new org.joml.Vector3f(bestN).mul(v.dot(bestN)));   // into the lens plane
				r = Math.min(r, v.length());
			}
		}
		if (r == Float.MAX_VALUE || r < 1e-3f) {
			return List.of(new SmpGunModel.Part(id, idN, twoSided(best)));
		}
		lensC = new org.joml.Vector3f(c);
		lensN = new org.joml.Vector3f(bestN);
		lensR = r;
		org.joml.Vector3f u = new org.joml.Vector3f(Math.abs(bestN.x) < 0.9f ? 1 : 0, Math.abs(bestN.x) < 0.9f ? 0 : 1, 0)
			.cross(bestN).normalize();
		org.joml.Vector3f w = new org.joml.Vector3f(bestN).cross(u).normalize();
		int seg = 32;
		float[] disc = new float[seg * 32];
		for (int i = 0; i < seg; i++) {
			double a0 = Math.PI * 2 * i / seg, a1 = Math.PI * 2 * (i + 1) / seg;
			org.joml.Vector3f p0 = new org.joml.Vector3f(c).add(new org.joml.Vector3f(u).mul((float) Math.cos(a0) * r))
				.add(new org.joml.Vector3f(w).mul((float) Math.sin(a0) * r));
			org.joml.Vector3f p1 = new org.joml.Vector3f(c).add(new org.joml.Vector3f(u).mul((float) Math.cos(a1) * r))
				.add(new org.joml.Vector3f(w).mul((float) Math.sin(a1) * r));
			org.joml.Vector3f[] quad = {c, p0, p1, c};   // a fan slice as a (degenerate) quad
			for (int k = 0; k < 4; k++) {
				int o = i * 32 + k * 8;
				disc[o] = quad[k].x;
				disc[o + 1] = quad[k].y;
				disc[o + 2] = quad[k].z;
				disc[o + 3] = 0.5f;
				disc[o + 4] = 0.5f;
				disc[o + 5] = bestN.x;
				disc[o + 6] = bestN.y;
				disc[o + 7] = bestN.z;
			}
		}
		return List.of(new SmpGunModel.Part(id, idN, twoSided(disc)));
	}

	/** Each quad again with its vertices reversed: seen from either side. */
	private static float[] twoSided(final float[] q) {
		float[] out = java.util.Arrays.copyOf(q, q.length * 2);
		for (int i = 0; i < q.length; i += 32) {
			for (int k = 0; k < 4; k++) {
				System.arraycopy(q, i + (3 - k) * 8, out, q.length + i + k * 8, 8);
				for (int n = 5; n < 8; n++) {
					out[q.length + i + k * 8 + n] = -out[q.length + i + k * 8 + n];
				}
			}
		}
		return out;
	}

	static boolean lensBone(final String name) {
		return name.equals("ocular") || name.equals("oculars") || name.startsWith("ocular_");
	}

	static Attach attach(final String id) {
		if (attachInfo == null) {
			attachInfo = new HashMap<>();
			JsonObject all = json(Identifier.fromNamespaceAndPath("smpguns", "attachments.json"));
			if (all != null) {
				for (Map.Entry<String, com.google.gson.JsonElement> e : all.entrySet()) {
					JsonObject o = e.getValue().getAsJsonObject();
					int level = o.has("data") && o.getAsJsonObject("data").has("extended_mag_level")
						? o.getAsJsonObject("data").get("extended_mag_level").getAsInt() : 0;
					Attach a = new Attach(e.getKey(), o.get("type").getAsString(), level);
					if (o.has("zoom") && o.get("zoom").isJsonArray() && o.getAsJsonArray("zoom").size() > 0) {
						com.google.gson.JsonArray z = o.getAsJsonArray("zoom");
						a.zooms = new float[z.size()];
						for (int i = 0; i < z.size(); i++) {
							a.zooms[i] = z.get(i).getAsFloat();
						}
						a.zoom = a.zooms[0];
					}
					a.scope = o.has("scope") && o.get("scope").getAsBoolean();
					a.fov = o.has("fov") ? o.get("fov").getAsFloat() : 70;
					if (o.has("laser") && o.get("laser").isJsonObject()) {
						JsonObject l = o.getAsJsonObject("laser");
						try {
							a.laserColor = Integer.decode(l.has("default_color") ? l.get("default_color").getAsString() : "0xFF3030");
						} catch (NumberFormatException bad) {
							a.laserColor = 0xFF3030;
						}
						a.laserLength = Math.min(40, l.has("length") ? l.get("length").getAsFloat() : 30);
					}
					a.ownGlass = o.has("own_glass") && o.get("own_glass").getAsBoolean();
					if (o.has("hide_bones") && o.get("hide_bones").isJsonArray()) {
						List<String> hb = new java.util.ArrayList<>();
						o.getAsJsonArray("hide_bones").forEach(bone -> hb.add(bone.getAsString()));
						a.hideBones = hb;
					}
					if (o.has("idle_scope_height_adjust")) {
						a.heightAdjust = o.get("idle_scope_height_adjust").getAsFloat() / 16f;
					}
					if (o.has("model") && o.get("model").getAsBoolean()) {
						a.tex = Identifier.fromNamespaceAndPath("smpguns", "textures/attachment/" + a.id + ".png");
					}
					attachInfo.put(a.id, a);
				}
			}
		}
		Attach a = attachInfo.get(id);
		if (a != null && a.tex != null && a.parts == null) {
			JsonObject geo = json(Identifier.fromNamespaceAndPath("smpguns", "geo/attachment/" + a.id + ".json"));
			if (geo == null) {
				a.parts = List.of();
			} else {
				// per-optic fixes: "bone" hides a bone, "bone#a-b" single cubes (client/guns.json optic_hide_bones)
				java.util.Set<String> skip = new java.util.HashSet<>();
				for (String h : a.hideBones) {
					int at = h.indexOf('#');
					if (at < 0) {
						continue;
					}
					String[] r = h.substring(at + 1).split("-");
					int lo = Integer.parseInt(r[0].trim()), hi = r.length > 1 ? Integer.parseInt(r[1].trim()) : lo;
					for (int i = lo; i <= hi; i++) {
						skip.add(h.substring(0, at) + "#" + i);
					}
				}
				SmpGunModel model = SmpGunModel.parse(geo, skip);
				// an optic's stencil geometry (eyepiece mask, reticle, sight line) is never drawn as cubes (TaCZ
				// BedrockAttachmentModel): until aiming through optics exists it stays hidden
				java.util.Set<String> hide = new java.util.HashSet<>(a.hideBones);
				for (SmpGunModel.Bone b : model.bones.values()) {
					if (hide.contains(b.name) || (lensBone(b.name) && !a.ownGlass) || b.name.startsWith("division") || b.name.startsWith("scope_view")
							|| b.name.startsWith("rangefinder")) {
						b.hidden = true;
					}
				}
				a.parts = model.snapshot();
				List<SmpGunModel.Part> ring = model.snapshotOnly(b -> b.name.equals("ocular_ring"), true);
				if (a.ownGlass) {
					// the C79: TaCZ's eyepiece mask isn't where its eyepiece is, so our window cut the back half of the
					// scope away and the tinted disc floated beside it (owner's recording, 2026-12-16); it has its own glass
					ring = List.of();
				}
				a.lens = a.ownGlass ? List.of() : lensShape(model.snapshotOnly(b -> lensBone(b.name) && !b.name.contains("ring")
						&& !b.name.startsWith("ocular_sight")), ring);
				a.lensGlass = !ring.isEmpty();   // (a tint on a holo's own glass plane z-fought into a grid)
				if (a.lensGlass) {
					a.parts = clearTunnel(a.parts);
				}
				for (SmpGunModel.Bone b : model.bones.values()) {   // sighted in: the eyepiece ring and the reticle
					if (b.name.startsWith("division")) {   // the reticle (red dots); eyepiece disc + ring are TaCZ
						b.hidden = false;                      // stencil masks: a scope's sight picture is the HUD's
					}
				}
				a.partsAimed = model.snapshot();
				a.model = model;
				if (STENCIL_SPIKE.contains(a.id)) {
					a.optic = new SmpOptic(SmpGunModel.parse(geo), a.scope, false);
				}
			}
		}
		return a;
	}

	/** A silencer on the muzzle (the id says so: muzzle_silencer_*; brakes and compensators don't quiet a gun). */
	static boolean silenced(final ItemStack stack) {
		Attach mz = attachmentsOf(stack).get("muzzle");
		return mz != null && mz.id.contains("silencer");
	}

	/** The gun item's attachments: the server keeps "type=id;type=id" in its PDC, which reaches us in custom_data. */
	static Map<String, Attach> attachmentsOf(final ItemStack stack) {
		net.minecraft.world.item.component.CustomData cd = stack == null ? null : stack.get(DataComponents.CUSTOM_DATA);
		if (cd == null) {
			return Map.of();
		}
		String raw = cd.copyTag().getCompoundOrEmpty("PublicBukkitValues").getStringOr("smppolish:attachments", "");
		if (raw.isEmpty()) {
			return Map.of();
		}
		Map<String, Attach> out = new HashMap<>();
		for (String part : raw.split(";")) {
			int eq = part.indexOf('=');
			Attach a = eq > 0 ? attach(part.substring(eq + 1)) : null;
			if (a != null) {
				out.put(a.type, a);
			}
		}
		return out;
	}

	/** TaCZ BedrockGunModel's rules: what the gun shows with these attachments on (sights fold under an optic, ...). */
	private static void showFor(final SmpGunModel m, final Map<String, Attach> att) {
		boolean scope = att.containsKey("scope"), under = att.containsKey("grip") || att.containsKey("laser");
		int mag = att.containsKey("extended_mag") ? att.get("extended_mag").magLevel : 0;
		show(m, "sight", !scope);
		show(m, "carry", !scope);
		show(m, "sight_folded", scope);
		show(m, "mount", scope);
		show(m, "handguard_default", !under);
		show(m, "handguard_tactical", under);
		show(m, "mag_standard", mag == 0);
		for (int i = 1; i <= 3; i++) {
			show(m, "mag_extended_" + i, mag == i);
		}
		for (String type : MOUNTS) {
			show(m, type + "_default", !att.containsKey(type));
		}
	}

	private static void show(final SmpGunModel m, final String bone, final boolean visible) {
		SmpGunModel.Bone b = m.bones.get(bone);
		if (b != null) {
			b.hidden = !visible;
		}
	}

	/** Each mounted attachment's model at its `<type>_pos` bone (TaCZ AttachmentRender). */
	private static void drawAttachments(final SmpGunModel m, final Map<String, Attach> att, final PoseStack ps,
			final SubmitNodeCollector collector, final int light, final boolean aimed, final boolean firstPerson) {
		for (String type : MOUNTS) {
			Attach a = att.get(type);
			List<SmpGunModel.Bone> pos = a == null || a.parts == null || a.parts.isEmpty() ? null : m.path(type + "_pos");
			if (pos == null || firstPerson && a.optic != null && type.equals("scope")) {
				continue;
			}
			ps.pushPose();
			m.boneTransform(pos, ps);
			ps.translate(0, -1.5f, 0);
			List<SmpGunModel.Part> parts = aimed && a.partsAimed != null ? a.partsAimed : a.parts;
			// not while sighted in: the window would hide what sits behind the glass, i.e. a red dot's reticle (it
			// vanished as the aim finished, owner 2026-12-16); magnified scopes hand over to the HUD picture there anyway
			if (firstPerson && !aimed && !a.lens.isEmpty()) {
				// TaCZ makes the eyepiece a window with a stencil pass (which we don't have): the disc goes down first as
				// depth only, so the scope's dark insides behind it fail the depth test and the world shows through, as
				// in TaCZ (at full aim the FOV zoom does the magnifying). Owner 2026-12-15.
				final List<SmpGunModel.Part> lens = a.lens;
				collector.order(-1).submitCustomGeometry(ps, RenderTypes.waterMask(),
					(pose, vc) -> SmpGunModel.draw(lens, pose, vc, light, OverlayTexture.NO_OVERLAY));
				// ...and the disc itself as dark glass on top (a plain window read as a hollow tube end)
				if (a.lensGlass) collector.order(1).submitCustomGeometry(ps, RenderTypes.entityTranslucent(LENS_TEX),
					(pose, vc) -> SmpGunModel.draw(lens, pose, vc, light, OverlayTexture.NO_OVERLAY, LENS_TINT));
			}
			// translucent: optics' lenses are semi-transparent pixels (tinted glass); cutout drew them solid black, a dark
			// disc filling the view at the hip (owner 2026-12-15)
			collector.submitCustomGeometry(ps, RenderTypes.entityTranslucent(a.tex),
				(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
			List<SmpGunModel.Bone> beam = a.laserLength > 0 && a.model != null ? a.model.path("laser_beam") : null;
			if (beam != null) {                // the laser: a bright line out of the emitter, fading with distance
				a.model.boneTransform(beam, ps);
				int rgb = a.laserColor;
				float len = a.laserLength;
				collector.submitCustomGeometry(ps, RenderTypes.lightning(), (pose, vc) -> laserBeam(vc, pose, rgb, len));
			}
			ps.popPose();
		}
	}
	private static final Map<String, Gun> CACHE = new HashMap<>();
	private static final Map<String, Boolean> FAILED = new HashMap<>();
	private static Map<String, String> roster;
	private static JsonObject meta;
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
	/** Until then a held sprint key doesn't start a sprint (LocalPlayer.webNoSprint): firing, reloading. */
	private static long noSprintUntil;
	private static long sprintStop;          // sprint-to-fire: the gun comes up before it fires
	// manual action (bolt / pump): the cycle starts a moment after the shot; the case flies out during it
	private static long boltAt, ejectAt;
	// tube reload (shotguns, the Kar98k): intro, a loop per round, end; a shot with rounds in ends it
	private static boolean tubeReload;
	private static int tubeLoops;
	/** Ejected cases in flight (first person): spawn time, random part of the throw, pose frozen at the port. */
	private static final class Shell {
		final long t;
		final float rx, ry, rz;
		Matrix4f pose;
		org.joml.Matrix3f normal;

		Shell(final long t, final float[] r) {
			this.t = t;
			this.rx = (float) Math.random() * r[0];
			this.ry = (float) Math.random() * r[1];
			this.rz = (float) Math.random() * r[2];
		}
	}
	private static final java.util.ArrayDeque<Shell> SHELLS = new java.util.ArrayDeque<>();

	private SmpGuns() {
	}

	public static void install() {
		Minecraft.webGunHeld = () -> current() != null;
		Minecraft.webGunClicks = SmpGuns::clicks;
		FirstPersonHandsAndItemsRenderer.webGunHands = SmpGuns::submit;
		net.minecraft.client.renderer.entity.layers.ItemInHandLayer.webGunItem = SmpGuns::thirdPerson;
		net.minecraft.client.renderer.entity.player.AvatarRenderer.webGunPose = s -> gunId(s) != null;
		SmpGunNet.install();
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
		net.minecraft.client.renderer.GameRenderer.webNoBob = () -> stencilOptic() != null;
		net.minecraft.client.Camera.webHudFov = SmpGuns::handFov;
	}

	// the animation's "camera" bone (TaCZ CameraAnimationObject): shots and reloads move the view a little
	private static float camX, camY, camZ;
	private static long camAt;

	private static void cameraShake(final PoseStack ps) {
		if (System.currentTimeMillis() - camAt > 150 || camX == 0 && camY == 0 && camZ == 0) {
			return;                            // no gun drawn in first person lately (F5, a screen, no gun)
		}
		ps.rotate(new Quaternionf().rotationXYZ(camX, camY, -camZ));   // TaCZ CameraRotateListener: z negated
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
			if (display.has("sounds") && display.getAsJsonObject("sounds").has("silence")) {
				g.silenceSound = display.getAsJsonObject("sounds").get("silence").getAsString().replace("tacz:", "smpguns:");
			}
			try {
				com.google.gson.JsonArray t = display.getAsJsonObject("transform").getAsJsonObject("scale").getAsJsonArray("thirdperson");
				g.tpScale = new float[] {t.get(0).getAsFloat(), t.get(1).getAsFloat(), t.get(2).getAsFloat()};
			} catch (Throwable ignored) {
				// no transform block: TaCZ's default 0.6
			}
			if (display.has("model_fov")) {
				g.modelFov = display.get("model_fov").getAsFloat();
			}
			if (display.has("muzzle_flash") && display.getAsJsonObject("muzzle_flash").has("scale")) {
				g.flashScale = display.getAsJsonObject("muzzle_flash").get("scale").getAsFloat();
			}
			loadShell(g, display, meta.has(tid) ? meta.getAsJsonObject(tid) : new JsonObject());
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

	private static float[] vec3(final JsonObject o, final String key, final float[] dflt) {
		if (o == null || !o.has(key) || !o.get(key).isJsonArray()) {
			return dflt;
		}
		com.google.gson.JsonArray a = o.getAsJsonArray(key);
		return new float[] {a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()};
	}

	/** The ejected case: TaCZ's display "shell" physics + the shell model the pack ships for this gun (meta.json). */
	private static void loadShell(final Gun g, final JsonObject display, final JsonObject m) {
		if (m.has("sound_alias")) {
			Map<String, String> al = new HashMap<>();
			for (Map.Entry<String, JsonElement> e : m.getAsJsonObject("sound_alias").entrySet()) {
				al.put(e.getKey(), e.getValue().getAsString());
			}
			g.soundAlias = al;
		}
		g.manual = m.has("bolt") && "manual_action".equals(m.get("bolt").getAsString());
		g.eject = m.has("eject") ? m.get("eject").getAsString() : "shot";
		g.ejectS = m.has("eject_s") ? m.get("eject_s").getAsFloat() : 0;
		JsonObject d = display.has("shell") && display.get("shell").isJsonObject() ? display.getAsJsonObject("shell") : null;
		if (d == null || !m.has("shell")) {
			g.eject = "none";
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
		if (geo == null) {
			g.eject = "none";
			return;
		}
		g.shellParts = SmpGunModel.parse(geo).snapshot();
		g.shellTex = Identifier.fromNamespaceAndPath("smpguns", "textures/shell/" + s.get("texture").getAsString() + ".png");
	}

	/** After a resource reload (the gun pack arrived or changed). */
	public static void reset() {
		CACHE.clear();
		FAILED.clear();
		roster = null;
		meta = null;
		attachInfo = null;
		pistolDefaults = rifleDefaults = null;
		SHELLS.clear();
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
		if (uses > 0 && interact()) {
			return;
		}
		if (attacks > 0) {
			tryFire(g);
		}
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
			|| b == net.minecraft.world.level.block.Blocks.FLETCHING_TABLE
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

	private static void tryFire(final Gun g) {
		long now = System.currentTimeMillis();
		Minecraft mc = Minecraft.getInstance();
		if (mc.player != null && mc.player.isSprinting()) {
			mc.player.setSprinting(false);     // firing ends the sprint; the gun needs a moment to come up
			sprintStop = now;
		}
		noSprintUntil = Math.max(noSprintUntil, now + 350);   // a held sprint key waits (it used to restart the delay)
		if (tubeReload && SmpGunNet.ammo(g.id) > 0 && now - lastShot >= SmpGunNet.fireIntervalMs(g.id)) {
			tubeReload = false;                // a shot ends a tube reload; the rounds already in stay (the server agrees)
			action = null;
		}
		if (now - sprintStop < 160 || busy(now) || boltAt != 0 || !SmpGunNet.ready(g.id) || now - lastShot < SmpGunNet.fireIntervalMs(g.id)) {
			return;
		}
		lastShot = now;
		ItemStack hand = mc.player != null ? mc.player.getMainHandItem() : ItemStack.EMPTY;
		if (SmpGunNet.ammo(g.id) == 0 || hand.isDamageableItem() && hand.getDamageValue() >= hand.getMaxDamage() - 1) {
			// empty, or worn out (survival: the server says so too; the bench repairs it)
			sound("smpguns:dry_fire");
			return;
		}
		play(g, "shoot");
		if (silenced(hand) && g.silenceSound != null) {
			sound(g.silenceSound);             // suppressed: TaCZ's own silenced shot, and no muzzle flash (CoD)
		} else {
			flash();
			if (g.shootSound != null) {
				sound(g.shootSound);
			}
		}
		SmpGunNet.shoot(g.id, aim > 0.5f, (int) (now ^ (now >>> 17)));
		SmpGunFx.recoil(g.id, aim);
		if (g.manual && g.anim("bolt") != null) {
			boltAt = now + 250;                // TaCZ: the bolt/pump comes after the shot's kick
			if ("bolt".equals(g.eject)) {
				ejectAt = boltAt + (long) (g.ejectS * 1000);
			}
		} else if ("shot".equals(g.eject)) {
			eject(now);
		}
	}

	private static void eject(final long now) {
		Gun g = held;
		if (g == null || g.shellParts == null) {
			return;
		}
		if (SHELLS.size() > 24) {
			SHELLS.pollFirst();
		}
		SHELLS.addLast(new Shell(now, g.shellR));
	}

	/** Reload / draw / inspect lock firing; a running shoot animation doesn't (the fire rate does). */
	private static boolean busy(final long now) {
		// closing a tube (pump / bolt forward after the last shell) is cosmetic: every round is already in, so a shot cuts it
		if (action == null || "shoot".equals(action) || "inspect".equals(action) || "reload_end".equals(action)) {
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
			boltAt = ejectAt = 0;
			zoomStep = 0;
			tubeReload = false;
			SHELLS.clear();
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
		if (mc.gui.screen() == null && mc.options.keyAttack.isDown() && autoNow(g.id)) {
			tryFire(g);
		}
		aimHeld = mc.gui.screen() == null && (mc.options.keyUse.isDown() || aimToggle);
		aimPrev = aim;
		float target = aimHeld && !busy(now) ? 1 : 0;
		aim += (target - aim) * Math.min(1, dt * 12);     // ~0.25 s to sight in
		if (Math.abs(target - aim) < 0.004f) {
			aim = target;                  // all the way: a scope's lens opens with it
		}
		while (keyReload != null && keyReload.consumeClick()) {
			reloadNow();
		}
		while (keyZoom != null && keyZoom.consumeClick()) {          // optics with several zoom levels
			Attach optic = mc.player != null ? attachmentsOf(mc.player.getMainHandItem()).get("scope") : null;
			if (optic != null && optic.zooms.length > 1) {
				zoomStep = (zoomStep + 1) % optic.zooms.length;
				sound("smpguns:fire_select");
			}
		}
		while (keyFireMode != null && keyFireMode.consumeClick()) {
			if (SmpGunNet.isAuto(g.id) && !busy(now)) {       // only guns that can do both
				if (!SEMI.remove(g.id)) {
					SEMI.add(g.id);
				}
				sound("smpguns:fire_select");
			}
		}
		while (keyInspect != null && keyInspect.consumeClick()) {
			if (!busy(now) && aim < 0.1f) {
				play(g, SmpGunNet.ammo(g.id) == 0 ? "inspect_empty" : "inspect");
			}
		}
		if (boltAt != 0 && now >= boltAt) {
			boltAt = 0;
			play(g, aim > 0.5f && g.anim("bolt_scope") != null ? "bolt_scope" : "bolt");
		}
		if (ejectAt != 0 && now >= ejectAt) {
			ejectAt = 0;
			eject(now);
		}
		// timed sounds of the running animation (mag out, mag in, bolt ...)
		if (action != null) {
			SmpGunAnim a = g.anim(action);
			float t = (now - actionStart) / 1000f;
			if (a != null) {
				for (Map.Entry<Float, String> e : a.sounds.subMap(soundCursor, false, t, true).entrySet()) {
					String id = e.getValue();
					String key = id.startsWith("smpguns:") ? id.replace("smpguns:", "tacz:") : id;
					String alias = g.soundAlias.get(key);
					if (alias != null) {
						sound(alias);
					} else if (id.indexOf(':') > 0) {
						sound(id);
					}
				}
				soundCursor = t;
				if (a.done(t)) {
					action = null;
					if (tubeReload) {
						tubeNext(g);
					}
				}
			}
		}
		SmpGunFx.frame(dt);
	}

	/** LocalPlayer.canStartSprinting: not while a shot or a reload is going on (with a gun in hand). */
	static boolean noSprint() {
		long now = System.currentTimeMillis();
		return held != null && (now < noSprintUntil || action != null && action.startsWith("reload") && busy(now));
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
		boltAt = 0;
		if (Minecraft.getInstance().player != null) {
			Minecraft.getInstance().player.setSprinting(false);   // a reload ends the sprint and holds it until it's done
		}
		JsonObject tube = SmpGunNet.tube(g.id);
		if (tube != null && g.anim("reload_loop") != null) {
			// the same count the server works out (GunMath.Tube): as many as fit and are carried
			int mag = Math.max(0, SmpGunNet.ammo(g.id)), cap = (int) SmpGunNet.num(g.id, "mag", 1);
			int n = Math.max(0, Math.min(cap - mag, SmpGunNet.reserve(g.id)));
			boolean chambers = mag == 0 && tube.has("chambers") && tube.get("chambers").getAsBoolean();
			tubeLoops = n - (chambers && n > 0 ? 1 : 0);
			tubeReload = true;
			String intro = mag == 0 ? (g.anim("reload_intro_empty") != null ? "reload_intro_empty"
				: g.anim("reload_empty_intro") != null ? "reload_empty_intro" : "reload_intro") : "reload_intro";
			play(g, intro);
		} else {
			play(g, SmpGunNet.ammo(g.id) == 0 ? "reload_empty" : "reload_tactical");
		}
		SmpGunNet.reload(g.id);
	}

	/** Tube reload: after the intro / a loop, the next loop or the end. */
	private static void tubeNext(final Gun g) {
		if (tubeLoops > 0) {
			tubeLoops--;
			play(g, "reload_loop");
		} else {
			tubeReload = false;
			play(g, "reload_end");
		}
	}

	/** Aim progress for the FOV hook (0 hip, 1 sighted in). */
	static float aimProgress() {
		return held == null ? 0 : aim;
	}

	/** Sighted in through a magnified scope right now (the HUD blacks out around it). */
	static boolean scoped() {
		Minecraft mc = Minecraft.getInstance();
		if (held == null || mc.player == null || aim < 0.92f) {
			return false;
		}
		Attach optic = attachmentsOf(mc.player.getMainHandItem()).get("scope");
		return optic != null && optic.scope && optic.optic == null;
	}

	/** The fitted scope's reticle style for the HUD sight picture: chevron (prism scopes), post (old glass), duplex. */
	static String reticle() {
		Minecraft mc = Minecraft.getInstance();
		Attach optic = mc.player != null ? attachmentsOf(mc.player.getMainHandItem()).get("scope") : null;
		String id = optic == null ? "" : optic.id;
		if (id.matches(".*(acog|hamr|elcan|c79|pso).*")) {
			return "chevron";
		}
		return id.matches(".*(1866|1873|98k|retro).*") ? "post" : "duplex";
	}

	/** "  4.25x" for the ammo panel when a magnified optic is fitted (Z cycles levels), else "". */
	static String zoomLabel() {
		Minecraft mc = Minecraft.getInstance();
		Attach optic = held != null && mc.player != null ? attachmentsOf(mc.player.getMainHandItem()).get("scope") : null;
		if (optic == null || optic.zooms.length == 0) {
			return "";
		}
		float z = optic.zooms[Math.floorMod(zoomStep, optic.zooms.length)];
		return z <= 1 ? "" : "  " + (Math.round(z * 100) / 100f) + "x";
	}

	/** ADS zoom: the optic's (TaCZ attachment "zoom"), else the gun's iron sights. */
	static float ironZoom() {
		if (held == null) {
			return 1;
		}
		Minecraft mc = Minecraft.getInstance();
		Attach optic = mc.player != null ? attachmentsOf(mc.player.getMainHandItem()).get("scope") : null;
		if (optic == null) {
			return held.ironZoom;
		}
		float z = optic.zooms[Math.floorMod(zoomStep, optic.zooms.length)];
		return z > 1 ? z : held.ironZoom;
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
		SmpGunModel.Bone cam = m.bones.get("camera");
		if (cam != null) {
			float k = 1 - 0.5f * aim;          // sighted in: half the shake (it would throw the sight picture off)
			camX = cam.ex * k;
			camY = cam.ey * k;
			camZ = cam.ez * k;
			camAt = now;
		}
		float a = aimPrev + (aim - aimPrev) * partialTicks;
		ps.pushPose();
		SmpGunFx.applyViewModel(ps);               // recoil kick + sway on the model
		ps.translate(0, 1.5f, 0);
		ps.rotate(new Quaternionf().rotationZ((float) Math.PI));
		ps.translate(0, 1.5f, 0);
		Map<String, Attach> att = Minecraft.getInstance().player != null ? attachmentsOf(Minecraft.getInstance().player.getMainHandItem()) : Map.of();
		Attach optic = att.get("scope");
		List<SmpGunModel.Bone> aimPath = g.ironPath;
		if (optic != null && optic.model != null && m.path("scope_pos") != null && optic.model.path("scope_view") != null) {
			// TaCZ FirstPersonRenderGunEvent: the gun's scope_pos path, then the optic's own scope_view
			aimPath = new java.util.ArrayList<>(m.path("scope_pos"));
			aimPath.addAll(optic.model.path("scope_view"));
		}
		Matrix4f view = lerpView(SmpGunModel.viewInverse(g.idlePath), SmpGunModel.viewInverse(aimPath), a);
		if (optic != null) {
			view.m31(view.m31() + optic.heightAdjust * (1 - a));   // idle_scope_height_adjust
		}
		ps.last().pose().mul(view);
		ps.translate(0, -1.5f, 0);
		int light = playerState.avatarRenderState.lightCoords;
		if (optic != null && optic.scope && optic.optic == null && a > 0.92f) {
			ps.popPose();                      // sighted in through a magnified scope: the HUD draws the sight picture
			return true;
		}
		showFor(m, att);
		if (optic != null && optic.optic != null && m.path("scope_pos") != null) {
			ps.pushPose();
			m.boneTransform(m.path("scope_pos"), ps);
			ps.translate(0, -1.5f, 0);
			optic.optic.submit(ps, collector, optic.tex, light, a);
			ps.popPose();
		}
		List<SmpGunModel.Part> parts = m.snapshot();   // frozen now: the callback runs later in the frame
		collector.submitCustomGeometry(ps, RenderTypes.entityCutout(g.texture),
			(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		drawAttachments(m, att, ps, collector, light, a > 0.92f, true);
		muzzleFlash(g, m, ps, collector, now);
		shells(g, m, ps, collector, light, now);
		arm(m, "lefthand_pos", false, ps, collector, playerState, light);
		arm(m, "righthand_pos", true, ps, collector, playerState, light);
		ps.popPose();
		return true;
	}

	/**
	 * Ejected cases (TaCZ ShellRender): each takes the ejection port's pose the first frame it's drawn and then flies on
	 * its own, thrown sideways and up, spinning, falling: v·t + ½·a·t² in the port's frame.
	 */
	private static void shells(final Gun g, final SmpGunModel m, final PoseStack ps, final SubmitNodeCollector collector,
			final int light, final long now) {
		if (g.shellParts == null || SHELLS.isEmpty()) {
			return;
		}
		long life = (long) (g.shellLife * 1000);
		while (!SHELLS.isEmpty() && now - SHELLS.peekFirst().t > life) {
			SHELLS.pollFirst();
		}
		List<SmpGunModel.Bone> port = m.path("shell");
		final var type = RenderTypes.entityCutout(g.shellTex);
		for (Shell s : SHELLS) {
			if (s.pose == null) {
				ps.pushPose();
				if (port != null) {
					m.boneTransform(port, ps);
				}
				s.pose = new Matrix4f(ps.last().pose());
				s.normal = new org.joml.Matrix3f(ps.last().normal());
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
			collector.submitCustomGeometry(p, type, (pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
		}
	}

	private static void laserBeam(final com.mojang.blaze3d.vertex.VertexConsumer vc, final PoseStack.Pose pose, final int rgb,
			final float len) {
		float w = 0.008f;
		int head = 0xC0 << 24 | rgb & 0xFFFFFF, tail = rgb & 0xFFFFFF;          // alpha fades to nothing
		for (int k = 0; k < 2; k++) {                                          // two crossed strips along -z
			float x = k == 0 ? w : 0, y = k == 0 ? 0 : w;
			vc.addVertex(pose, -x, -y, 0).setColor(head);
			vc.addVertex(pose, x, y, 0).setColor(head);
			vc.addVertex(pose, x, y, -len).setColor(tail);
			vc.addVertex(pose, -x, -y, -len).setColor(tail);
		}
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
		Map<String, Attach> att = attachmentsOf(stack);
		showFor(m, att);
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
		drawAttachments(m, att, ps, collector, light, false, false);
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
