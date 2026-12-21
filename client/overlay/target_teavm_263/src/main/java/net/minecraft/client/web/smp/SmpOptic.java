// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import org.joml.Vector3f;

/**
 * An optic in first person, drawn the way TaCZ does it (BedrockAttachmentModel): the eyepiece ("ocular") goes into the
 * stencil, the body is drawn around it, a circle that grows with the aim opens a scope's glass, and the reticle
 * ("division") only shows inside. Ours: the glass shows where the gun points (SmpLens), lightly tinted (TaCZ: solid dark); TaCZ's lens effect (edge
 * distortion, colour fringes, vignette, tint) is SmpLens's too. Everything is submitted before the gun, which then can't cover the lens.
 */
final class SmpOptic {
	static final Pattern OCULAR = Pattern.compile("^(ocular|ocular_sight|ocular_scope)(_(\\d+))?$");
	private static final int FIRST_ORDER = -64;    // the gun and arms are order 0
	private static final float HIP_ZOOM = 2;       // the most a scope magnifies at the hip: its picture comes from the screen's
	private static final int AFTER_GUN = 32, AGAIN = 64;

	private final List<SmpGunModel.Part> ring, body, rest;
	private final List<SmpGunModel.Bone> oculars = new ArrayList<>(), divisions = new ArrayList<>();
	private final List<List<SmpGunModel.Part>> ocularParts = new ArrayList<>(), divisionParts = new ArrayList<>();
	private final List<Boolean> scopeOcular = new ArrayList<>();
	private final SmpGunModel model;
	final boolean scope, sight;
	float[] lens = SmpGunParts.lens(null);         // TaCZ scope_lens (SmpGunParts.lens)

	SmpOptic(final SmpGunModel model, final boolean scope, final boolean sight) {
		this.model = model;
		this.scope = scope;
		this.sight = sight;
		TreeMap<Integer, SmpGunModel.Bone> byNumber = new TreeMap<>();
		for (Map.Entry<String, SmpGunModel.Bone> e : model.bones.entrySet()) {
			Matcher m = OCULAR.matcher(e.getKey());
			if (m.matches()) {
				byNumber.put(m.group(3) == null ? 1 : Integer.parseInt(m.group(3)), e.getValue());
			}
		}
		oculars.addAll(byNumber.values());
		for (int i = 1; model.bones.get(i == 1 ? "division" : "division_" + i) != null; i++) {
			divisions.add(model.bones.get(i == 1 ? "division" : "division_" + i));
		}
		SmpGunModel.Bone bodyBone = model.bones.get("scope_body"), ringBone = model.bones.get("ocular_ring");
		List<SmpGunModel.Bone> special = new ArrayList<>(oculars);
		special.addAll(divisions);
		if (bodyBone != null) {
			special.add(bodyBone);
		}
		if (ringBone != null) {
			special.add(ringBone);
		}
		special.forEach(b -> b.hidden = true);     // each is drawn at its own step only
		for (SmpGunModel.Bone b : oculars) {
			ocularParts.add(only(b));
			scopeOcular.add(b.name.startsWith("ocular_scope"));
		}
		for (SmpGunModel.Bone b : divisions) {
			divisionParts.add(only(b));
		}
		body = only(bodyBone);
		ring = only(ringBone);
		rest = model.snapshot();
	}

	private List<SmpGunModel.Part> only(final SmpGunModel.Bone b) {
		if (b == null) {
			return List.of();
		}
		b.hidden = false;
		List<SmpGunModel.Part> out = model.snapshotUnder(b);
		b.hidden = true;
		return out;
	}

	/** Third person, dropped, in a frame: body and eyepiece ring, no lens (TaCZ BedrockAttachmentModel.render). */
	List<SmpGunModel.Part> worldParts() {
		List<SmpGunModel.Part> out = new ArrayList<>(body);
		out.addAll(ring);
		out.addAll(rest);
		return out;
	}

	/** ps: the optic's model space; aim 0..1 opens a scope's eyepiece. */
	void submit(final PoseStack ps, final SubmitNodeCollector collector, final Identifier tex, final int light, final float aim) {
		Step s = new Step(ps, collector, tex, light);
		boolean both = scope && sight;
		if (scope) {
			s.draw("always", 0, ring);
			mark(s, both);
			s.draw("equal", 0, body);
			if (both) {
				mark(s, false);
			}
			scopeLenses(s, both, aim);
		} else {
			mark(s, false);
			for (int i = 0; i < divisionParts.size(); i++) {
				s.draw("equal", i + 1, divisionParts.get(i));
			}
			s.draw("always", 0, body);
			s.draw("always", 0, ring);             // (no sight in the pack has one; TaCZ wouldn't draw it either)
		}
		s.draw("always", 0, rest);
		if (sight) {
			dotOverGun(s);
		}
	}

	/**
	 * Ours, not TaCZ's: a dot is light on its glass, so it shows over what stands behind the glass. TaCZ draws it before the
	 * gun, and a front post that doesn't fold (M4, Vector) hides it. The glass is marked again where nothing is in front
	 * of it (a hand, the optic's own hood), and the dot drawn there.
	 */
	private void dotOverGun(final Step s) {
		s.order = AFTER_GUN;
		for (int i = 0; i < ocularParts.size() && i < divisionParts.size(); i++) {
			if (!scopeOcular.get(i)) {
				s.draw("mark", AGAIN + i + 1, ocularParts.get(i));
				s.draw("over", AGAIN + i + 1, divisionParts.get(i));
			}
		}
	}

	/** TaCZ renderOcularStencil: each eyepiece's number where it's visible, the last one first. */
	private void mark(final Step s, final boolean scopes) {
		for (int i = ocularParts.size() - 1; i >= 0; i--) {
			if (scopeOcular.get(i) == scopes) {
				s.draw("mark", i + 1, ocularParts.get(i));
			}
		}
	}

	/** TaCZ renderOcularAndDivision. `selective`: an optic with a scope and a sight: only scope eyepieces open. */
	private void scopeLenses(final Step s, final boolean selective, final float aim) {
		for (int i = 0; i < ocularParts.size(); i++) {
			if (!selective || scopeOcular.get(i)) {
				s.circle(i + 1, model.path(oculars.get(i).name), aim);
			}
		}
		for (int i = 0; i < ocularParts.size(); i++) {
			if (!selective || scopeOcular.get(i)) {
				lookThrough(s, ocularParts.get(i), aim, lens);
				s.draw("view", i + 1, ocularParts.get(i));
			}
		}
		for (int i = 0; i < ocularParts.size() && i < divisionParts.size(); i++) {
			if (selective && !scopeOcular.get(i)) {
				s.draw("equal", i + 1, divisionParts.get(i));
			} else {
				s.draw("glass", i + 1, ocularParts.get(i));                  // glass outside the circle, see SmpStencil
				s.draw("equal", ~(i + 1) & 255, divisionParts.get(i));       // the reticle inside it
			}
		}
	}

	/**
	 * Tells SmpLens where this eyepiece is on the screen and what it shows: at the hip the world around the crosshair,
	 * magnified; sighted in exactly what is behind it, because then the whole view is zoomed (the reticle must be true).
	 */
	private static final float[] SIDE = new float[11];     // a sensor seen from the side: its lens without edge effects

	private static void lookThrough(final Step s, final List<SmpGunModel.Part> eyepiece, final float aim, final float[] lens) {
		float minX = 9, minY = 9, maxX = -9, maxY = -9;
		float f = 1 / (float) Math.tan(Math.toRadians(SmpGuns.lastHandFov) / 2);
		Vector3f v = new Vector3f();
		for (SmpGunModel.Part p : eyepiece) {
			float[] q = p.quads();
			for (int i = 0; i < q.length; i += 8) {
				p.pose().transformPosition(v.set(q[i], q[i + 1], q[i + 2]));
				Vector3f e = SmpGuns.toView(s.ps.last().pose().transformPosition(v));
				if (e.z > -0.01f) {
					if (com.mojang.renderpearl.backend.opengl.SmpLens.sensor()) {
						// a thermal sight's screen stays a screen: the whole view, unshifted (the stencil says where). Its
						// outline can't be placed from here, so no edge effects (TaCZ shows dark glass at this angle anyway)
						System.arraycopy(lens, 0, SIDE, 0, SIDE.length);
						SIDE[0] = SIDE[1] = SIDE[2] = SIDE[3] = 0;
						com.mojang.renderpearl.backend.opengl.SmpLens.aim(0, 0, 4, 4, 0, 0, 1, SIDE);
					} else {
						com.mojang.renderpearl.backend.opengl.SmpLens.off();   // beside or behind the eye: plain glass
					}
					return;
				}
				float x = e.x / -e.z * f, y = e.y / -e.z * f;
				minX = Math.min(minX, x);
				maxX = Math.max(maxX, x);
				minY = Math.min(minY, y);
				maxY = Math.max(maxY, y);
			}
		}
		float x = (minX + maxX) / 2, y = (minY + maxY) / 2, k = aim * aim * (3 - 2 * aim);
		com.mojang.renderpearl.backend.opengl.SmpLens.aim(x, y, (maxX - minX) / 2, (maxY - minY) / 2, x * k, y * k,
			Math.max(1, Math.min(HIP_ZOOM, SmpGuns.zoomLeft())), lens);
	}

	private final class Step {
		final PoseStack ps;
		final SubmitNodeCollector collector;
		final Identifier tex;
		final int light;
		int order = FIRST_ORDER;

		Step(final PoseStack ps, final SubmitNodeCollector collector, final Identifier tex, final int light) {
			this.ps = ps;
			this.collector = collector;
			this.tex = tex;
			this.light = light;
		}

		void draw(final String step, final int ref, final List<SmpGunModel.Part> parts) {
			if (!parts.isEmpty()) {
				collector.order(order++).submitCustomGeometry(ps, SmpRenderTypes.stencil(step, ref, tex),
					(pose, vc) -> SmpGunModel.draw(parts, pose, vc, light, OverlayTexture.NO_OVERLAY));
			}
		}

		/** TaCZ: a disc of radius 80 · aim, 90 in front of the eye, centred on 16 · 90 times the eyepiece's offset. */
		void circle(final int ref, final List<SmpGunModel.Bone> ocular, final float aim) {
			float rad = 80f * aim;
			if (rad <= 0) {
				return;
			}
			ps.pushPose();
			model.boneTransform(ocular, ps);
			Vector3f c = SmpGuns.toView(ps.last().pose().transformPosition(new Vector3f()));
			ps.popPose();
			float cx = c.x * 16 * 90, cy = c.y * 16 * 90;
			ps.pushPose();
			ps.last().pose().set(SmpGuns.viewToSubmit());
			collector.order(order++).submitCustomGeometry(ps, SmpRenderTypes.stencil("circle", ref, SmpGuns.WHITE), (pose, vc) -> {
				for (int i = 0; i < 90; i++) {
					double a0 = Math.PI * 2 * i / 90, a1 = Math.PI * 2 * (i + 1) / 90;
					corner(vc, pose, cx, cy);
					corner(vc, pose, cx + (float) Math.cos(a0) * rad, cy + (float) Math.sin(a0) * rad);
					corner(vc, pose, cx + (float) Math.cos(a1) * rad, cy + (float) Math.sin(a1) * rad);
					corner(vc, pose, cx, cy);
				}
			});
			ps.popPose();
		}

		private void corner(final com.mojang.blaze3d.vertex.VertexConsumer vc, final PoseStack.Pose pose, final float x, final float y) {
			vc.addVertex(pose, x, y, -90).setColor(-1).setUv(0.5f, 0.5f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xF000F0)
				.setNormal(0, 1, 0);
		}
	}
}
