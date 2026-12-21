// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Where a gun sits in first person (docs/GUNS-PLAN.md § Actions): TaCZ's FirstPersonRenderGunEvent, CameraSetupEvent and
 * GunItemRendererWrapper. Sighting in follows their "renew" curves (ads.json), every movement goes through their
 * springs, turning, jumping and shooting sway the gun, and while aiming the animations may only move it as far as the
 * animation's own "constraint" bone allows, so the sight stays on the target.
 */
final class SmpGunView {
	/** TaCZ SecondOrderDynamics: its own thread steps it every 6 ms; we catch up with the same steps. */
	static final class Spring {
		private static final long STEP = 6;
		private final float k1, k2, k3;
		private float y, yd, x;
		private long at;

		Spring(final float f, final float z, final float r, final float start) {
			k1 = (float) (z / (Math.PI * f));
			k2 = (float) (1 / (2 * Math.PI * f * 2 * Math.PI * f));
			k3 = (float) (r * z / (2 * Math.PI * f));
			y = x = start;
		}

		void set(final float to) {
			y = x = to;
			yd = 0;
		}

		float update(final float target, final long now) {
			if (at == 0 || now - at > 1500) {
				at = now;
				set(target);
			}
			for (; now - at >= STEP; at += STEP) {
				float next = y + 0.05f * yd;
				yd += 0.05f * (x + k3 * (target - x) / 0.05f - y - k1 * yd) / k2;
				x = target;
				y = next;
			}
			return y + 0.05f * yd;
		}
	}

	/** TaCZ PerlinNoise. */
	private static final class Noise {
		private final float range;
		private final long period;
		private float from, to;
		private long at;

		Noise(final float range, final long period) {
			this.range = range;
			this.period = period;
			from = next();
			to = next();
		}

		private float next() {
			return (float) (Math.random() * 2 - 1) * range;
		}

		float value(final long now) {
			long n = (now - at) / period;
			at += n * period;
			if (n > 0) {
				from = n == 1 ? to : next();
				to = next();
			}
			float x = (now - at) / (float) period;
			x = x * x * (3 - 2 * x);
			return from * (1 - x) + to * x;
		}
	}

	private static final Spring AIM = new Spring(1.2f, 1.2f, 0.5f, 0), JUMP = new Spring(0.28f, 1, 0.65f, 0);
	private static final Spring MODEL_FOV = new Spring(0.5f, 1.2f, 0.5f, 60), WORLD_ZOOM = new Spring(0.5f, 1.2f, 0.5f, 1);
	private static Spring switching = new Spring(0.35f, 1.2f, 0.3f, 0);
	private static final Noise KICK_X = new Noise(0.2f, 400), KICK_YAW = new Noise(0.0136f, 100);
	private static long shotAt, jumpAt;
	private static float jump;
	private static boolean grounded = true;

	private SmpGunView() {
	}

	static void shot(final long now) {
		shotAt = now;
	}

	// ------------------------------------------------------------------ curves (ads.json: the "renew" preset)

	private static float part(final float p, final float start, final float end) {
		return Math.max(0, Math.min(1, (p - start) / (end - start)));
	}

	private static float inOutCubic(final float t) {
		return t < 0.5f ? 4 * t * t * t : 1 - (float) Math.pow(-2 * t + 2, 3) / 2;
	}

	private static float expo(final float t) {
		return t <= 0 ? 0 : (float) Math.pow(2, 10 * t - 10);
	}

	private static float outCubic(final float t) {
		return 1 - (1 - t) * (1 - t) * (1 - t);
	}

	/** How far the world has zoomed in, 1 = not at all. */
	static float worldZoom(final boolean renew, final float rawAim, final float zoom, final long now) {
		float k = renew ? inOutCubic(part(rawAim, 0, 1)) : expo(rawAim);
		return Math.max(1, WORLD_ZOOM.update(1 + (zoom - 1) * k, now));
	}

	/** The gun model's own field of view: at the hip, and what the sight wants when aimed. */
	static float modelFov(final boolean renew, final float rawAim, final float hip, final float aimed, final long now) {
		float k = renew ? inOutCubic(part(rawAim, 0.2f, 1)) : expo(rawAim);
		return MODEL_FOV.update(hip + (aimed - hip) * k, now);
	}

	// ------------------------------------------------------------------ sway (written onto the model's root bone)

	static void sway(final SmpGunModel.Bone root, final float aim, final float turnX, final float turnY, final boolean onGround,
			final float velocityY, final long now) {
		float x = (float) Math.tanh(turnX / 25) * 25, y = (float) Math.tanh(turnY / 25) * 25;
		// on and off the ground (applyJumpingSway)
		if (onGround != grounded) {
			grounded = onGround;
			jump = Math.max(0, Math.min(1, velocityY / (onGround ? -0.1f : 0.42f)));
		} else {
			jump = Math.max(0, jump - (now - jumpAt) / (onGround ? 150f : 300f));
		}
		jumpAt = now;
		float down = JUMP.update(-2 * jump, now);
		if (root == null) {
			return;
		}
		root.ox += y * 0.1f / 16 / 3;
		root.oy += -x * 0.1f / 16 / 3;
		root.turn.rotateX((float) Math.toRadians(x * 0.05f)).rotateY((float) Math.toRadians(y * 0.05f));
		float kick = now - shotAt < 300 && now >= shotAt ? outCubic(1 - (now - shotAt) / 300f) : 0;
		root.ox += KICK_X.value(now) / 16 * kick * (1 - aim);
		root.oy += 0.00625f * kick * (1 - aim);
		root.turn.rotateY(KICK_YAW.value(now) * kick);
		root.oy += -down / 16;
	}

	// ------------------------------------------------------------------ position

	private static int viewNow = -1;
	private static float viewFrom;
	private static Matrix4f viewMatrixFrom;
	private static Object viewOf;

	static float aim(final float raw, final long now) {
		return AIM.update(raw, now);
	}

	/** What to multiply the (TaCZ-space) pose with so that the camera sits at the gun's idle view, its iron sights or its
	 *  optic, or on the way there. `owner`: a new gun or optic starts without a swing between its sights. */
	static Matrix4f position(final SmpGuns.Gun g, final SmpGunParts.Attach optic, final int view, final float aim, final Object owner,
			final long now) {
		Matrix4f aimed = aimed(g, optic, view);
		if (viewNow == -1 || viewOf != owner) {
			viewOf = owner;
			viewNow = view;
			viewFrom = view;
			viewMatrixFrom = aimed;
			switching = new Spring(0.35f, 1.2f, 0.3f, view);
		}
		// from one of the optic's sights to the other
		float at = switching.update(view, now), span = viewNow - viewFrom;
		if (view != viewNow) {
			viewMatrixFrom = between(viewMatrixFrom, aimed(g, optic, viewNow), Math.abs(span) < 0.05f ? 1 : (at - viewFrom) / span);
			viewFrom = at;
			viewNow = view;
			span = viewNow - viewFrom;
		}
		Matrix4f to = Math.abs(span) < 0.05f ? aimed : between(viewMatrixFrom, aimed, Math.max(0, Math.min(1, (at - viewFrom) / span)));
		Matrix4f idle = SmpGunModel.viewInverse(g.idlePath);
		float turn = g.renew ? (float) Math.sin(part(aim, 0, 1) * Math.PI / 2) : aim;
		Matrix4f m = between(idle, to, turn);
		float y = aim;
		if (g.renew) {
			y = part(aim, 0, 0.85f);
			y = y * y * (3 - 2 * y);
			m.m30(m.m30() + (to.m30() - idle.m30()) * (outCubic(part(aim, 0, 1)) - turn));
			m.m31(m.m31() + (to.m31() - idle.m31()) * (y - turn));
			m.m32(m.m32() + (to.m32() - idle.m32()) * (inOutCubic(part(aim, 0.2f, 1)) - turn));
		}
		if (optic != null) {
			m.m31(m.m31() + optic.heightAdjust * (1 - y));
		}
		return m;
	}

	private static Matrix4f aimed(final SmpGuns.Gun g, final SmpGunParts.Attach optic, final int view) {
		List<SmpGunModel.Bone> path = g.ironPath, scope = optic == null ? null : g.model.path("scope_pos");
		if (scope != null) {
			path = new ArrayList<>(scope);
			List<SmpGunModel.Bone> in = optic.viewPath(view);
			if (in != null) {
				path.addAll(in);
			}
		}
		return SmpGunModel.viewInverse(path);
	}

	/** MathUtil.applyMatrixLerp: the place in a straight line, the turn the short way round. */
	static Matrix4f between(final Matrix4f a, final Matrix4f b, final float t) {
		if (t <= 0) {
			return new Matrix4f(a);
		}
		Vector3f p = a.getTranslation(new Vector3f()).lerp(b.getTranslation(new Vector3f()), t);
		Quaternionf q = a.getUnnormalizedRotation(new Quaternionf()).normalize()
			.slerp(b.getUnnormalizedRotation(new Quaternionf()).normalize(), t);
		return new Matrix4f().translation(p).rotate(q);
	}

	// ------------------------------------------------------------------ the animation, held back while aiming

	/**
	 * applyAnimationConstraintTransform: what the animation does to the "constraint" bone is taken back by `weight`, per
	 * axis, except for the share the animation itself lets through (holdMove, holdTurn). `pose`: after position(),
	 * `view`: the model view matrix.
	 */
	static void constrain(final SmpGunModel m, final Matrix4f pose, final Matrix4f view, final Vector3f holdMove,
			final Vector3f holdTurn, final float weight) {
		List<SmpGunModel.Bone> path = m.path("constraint");
		if (path == null || weight == 0) {
			return;
		}
		Matrix4f moved = new Matrix4f(), rest = new Matrix4f();
		for (SmpGunModel.Bone b : path) {
			boolean last = b == path.get(path.size() - 1);
			float y = b.y / 16 - (b.parent == null ? 1.5f : 0);
			if (!last) {
				moved.translate(b.ox, b.oy, b.oz);
			}
			moved.translate(b.x / 16, y, b.z / 16);
			if (!last) {
				moved.rotate(b.turn);
			}
			moved.rotateZ(b.zRot).rotateY(b.yRot).rotateX(b.xRot);
			rest.translate(b.x / 16, y, b.z / 16).rotateZ(b.zRot).rotateY(b.yRot).rotateX(b.xRot);
		}
		Vector3f at = moved.getTranslation(new Vector3f()), off = rest.getTranslation(new Vector3f()).sub(at);
		Vector3f turn = moved.getEulerAnglesZYX(new Vector3f()).sub(rest.getEulerAnglesZYX(new Vector3f()));
		// FirstPersonConstraintMath.translationCorrection: the axes are the screen's
		Vector3f back = off.mulDirection(new Matrix4f(view).mul(pose))
			.mul(1 - holdMove.x, 1 - holdMove.y, 1 - holdMove.z).mul(weight).mulDirection(new Matrix4f(view).invert());
		turn.mul(holdTurn.x - 1, holdTurn.y - 1, holdTurn.z - 1).mul(weight);
		pose.translate(at.x, at.y + 1.5f, at.z).rotateX(turn.x).rotateY(turn.y).rotateZ(turn.z).translate(-at.x, -at.y - 1.5f, -at.z);
		pose.m30(pose.m30() + back.x);
		pose.m31(pose.m31() + back.y);
		pose.m32(pose.m32() + back.z);
	}
}
