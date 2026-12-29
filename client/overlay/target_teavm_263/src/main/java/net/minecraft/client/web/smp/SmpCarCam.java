// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The camera of someone in a car. Vanilla's camera sits on the player entity, which rides the server's seat entity:
 * twenty positions a second, a tick behind. Ours is placed from the car as it is DRAWN this frame (the same pose the
 * model gets), so the view is rigid to the car: nothing shakes between the seat and the dashboard.
 *
 * <ul>
 * <li>First person: the eyes of the seat (the renderer's seat point and height), turned with the seat in every axis; the
 * mouse looks around freely from there. A driver's look comes back to the road after a moment's driving without the
 * mouse, like the chase camera's; a passenger looks where they like.</li>
 * <li>Third person (F5): a chase camera behind the car. It follows the heading on a spring, looks a little into a turn,
 * swings behind the tail when reversing, and the mouse orbits it (it comes back by itself after a moment's driving).
 * A block in the way pulls it in; it never comes closer than the car's own body (it rises over the roof instead, and
 * if there is no room at all the view is the seat's).</li>
 * <li>Third person, front (F5 again): the same from the nose, looking back at the car.</li>
 * </ul>
 *
 * The player's own yaw is turned with the car, so "where I look" stays the same against the windscreen while the car
 * turns under it.
 */
final class SmpCarCam {
	private static boolean active;
	private static float lastSetYaw, lastBaseYaw;
	private static double chaseYaw, lift, lastAt, lastMouse, reversing, shownDist;
	// The chase view follows where the car is GOING, on a spring: the car shows its side in a bend and its whole flank
	// in a slide (docs/CARS-PLAN.md § Driving client, Cameras). tau = how far behind it runs (seconds of yaw rate).
	static double tau = 0.22;
	private static boolean tailView;                 // the chase view looks back over the nose: the car is reversing
	private static double wentBack, wentOn;          // blocks travelled backwards / forwards since the other way
	private static boolean swinging;                 // the chase view is on its way round to the car's other end
	static boolean oldChase;                         // the rigid view with a lead into the turn, kept for comparing pictures
	private static double chaseVel, slipLow, boost, lastOff = Double.NaN;
	static double slip, fovAdd, yawStepMax;          // (yawStepMax: the largest frame-to-frame move of the view about the car)
	/** The fastest the view went round the car, degrees a second (tests): a jump shows whatever the frame rate, and a slow
	 *  frame of a smooth swing doesn't look like one. Taken over at least 8 ms, so two frames close together can't fake it. */
	static double yawRateMax;
	private static double rateMove, rateTime;
	/** Tests: the old fault back in (the 28 degree limit throws the view to the car's other end in one frame). */
	static boolean faultJump;

	/** Tests: measure from here on. */
	static void measureAgain() {
		yawStepMax = yawRateMax = rateMove = rateTime = 0;
	}
	private static java.util.function.DoubleUnaryOperator fovInner;
	private static final java.util.function.DoubleUnaryOperator FOV = f -> {
		double v = fovInner != null ? fovInner.applyAsDouble(f) : f;
		return v + fovAdd * Minecraft.getInstance().options.fovEffectScale().get();
	};
	private static boolean enteredNow;
	private static float lastSetPitch;               // (a look up or down is a look too)
	/** For the tests: how far aside from straight ahead the player looks, degrees. */
	static double lookOff;
	private static final double[] AT = new double[3];
	private static final Quaternionf TURN = new Quaternionf();
	private static final Quaternionf Q = new Quaternionf();
	private static final Vector3f TMP = new Vector3f();
	/** For the tests: the camera in the car's own axes this frame, and how far that moved since the last frame. */
	static final double[] REL = new double[3];
	private static CameraType lastType;
	static double relMoved, relMovedMax, distance;
	/** 0 to 1: how much of the tremble at speed is on. */
	static double shake;
	private static final double SHAKE = 0.045;       // degrees
	/** For the tests: how far round the car the chase camera stands from straight behind it, degrees. */
	static double yawOff, height;                    // (height: the camera above the car's origin, blocks)
	static String mode = "";

	private SmpCarCam() {
	}

	static void reset() {
		active = false;
		mode = "";
	}

	/** This client's player just took a seat: look ahead. */
	static void entered() {
		enteredNow = true;
	}

	static boolean active() {
		return active;
	}

	static void place(final Camera cam, final float partial) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer p = mc.player;
		CarClient client = SmpCarNet.client();
		SmpCarNet.Seen seen = SmpCarNet.myCar != 0 ? SmpCarNet.seen(SmpCarNet.myCar) : null;
		CarView view = seen != null && client != null ? client.view(seen.id) : null;
		SmpCars.Car car = seen != null ? seen.drawn : null;
		int seat = car != null && SmpCarNet.mySeat >= 0 ? SmpCarNet.seatOf(car, SmpCarNet.mySeat) : -2;
		if (Camera.webFovModifier != FOV) {              // ours wraps whoever was there (the guns' zoom)
			fovInner = Camera.webFovModifier;
			Camera.webFovModifier = FOV;
		}
		if (p == null || view == null || car == null || seat < SmpCars.TRUNK || mc.getCameraEntity() != p || !seatNow(seen, car, seat)) {
			active = false;
			mode = "";
			fovAdd = 0;
			boost = 0;
			return;
		}
		double now = SmpCarNet.now();
		double sinceLast = active ? Math.max(0, now - lastAt) : 0;
		double dt = Math.min(0.1, sinceLast);
		lastAt = now;
		// which way the seat faces, as a Minecraft yaw (0 = +z, 90 = -x)
		TMP.set(0, 0, 1);
		TURN.transform(TMP);
		float baseYaw = (float) Math.toDegrees(Math.atan2(-TMP.x, TMP.z));
		CameraType type = mc.options.getCameraType();
		if (!active || enteredNow) {
			active = true;
			enteredNow = false;
			lastBaseYaw = baseYaw;
			p.setYRot(baseYaw);
			p.setXRot(type.isFirstPerson() ? 0 : type.isMirrored() ? -14 : 8);      // (both outside views look down on the car: from behind 8 degrees, from the front 14)
			lastSetYaw = p.getYRot();
			chaseYaw = baseYaw;
			chaseVel = 0;
			slipLow = 0;
			boost = 0;
			lastOff = Double.NaN;
			lift = 0;
			shownDist = 0;
			lastMouse = now - 10;
			reversing = 0;
			relMovedMax = 0;
			REL[0] = Double.NaN;
			seatOffMax = 0;
			usedSeat = -9;
		}
		boolean viewChanged = type != lastType;        // F5: every view starts square to the car, whatever the head did before
		lastType = type;
		if (viewChanged) {
			p.setYRot(baseYaw);
			p.setXRot(type.isFirstPerson() ? 0 : type.isMirrored() ? -14 : 8);      // (both outside views look down on the car: from behind 8 degrees, from the front 14)
			lastSetYaw = p.getYRot();
			lastBaseYaw = baseYaw;
			lastMouse = now - 10;
		}
		// the mouse turned the player since we last set the yaw; the car turned the seat
		float turned = p.getYRot() - lastSetYaw;
		if (Math.abs(turned) > 0.01f || Math.abs(p.getXRot() - lastSetPitch) > 0.01f || mc.gui.screen() != null) {
			lastMouse = now;                         // looking around, or in a menu: the view is left where it is
		}
		lastSetPitch = p.getXRot();
		float yaw = p.getYRot() + Mth.wrapDegrees(baseYaw - lastBaseYaw);
		lastBaseYaw = baseYaw;
		float rel = Mth.wrapDegrees(yaw - baseYaw);
		double speed = view.speed();
		boolean comesBack = type.isFirstPerson() ? client.driving() == seen.id : seat != SmpCars.TRUNK;
		if (comesBack && now - lastMouse > 1.5 && speed > 1.5) {     // the chase view comes back behind the car, a driver's eyes to the road
			rel *= (float) Math.exp(-dt * 2.5);
			yaw = baseYaw + rel;
		}
		lookOff = rel;
		p.setYRot(yaw);
		p.yRotO = yaw;
		p.yHeadRot = yaw;
		p.yHeadRotO = yaw;
		lastSetYaw = p.getYRot();
		float pitch = p.getXRot();
		p.xRotO = pitch;
		double x, y, z;
		if (type.isFirstPerson() || seat == SmpCars.TRUNK) {           // (lying in the trunk: one's own eyes only)
			mode = "seat";
			seatEye(car, seat);
			x = AT[0];
			y = AT[1];
			z = AT[2];
			Q.set(TURN).rotateYXZ((float) Math.PI - rel * Mth.DEG_TO_RAD, -pitch * Mth.DEG_TO_RAD, 0);
			distance = 0;
			// speed: a little wider here too, less than outside (the dashboard stays where it is)
			double topIn = seen.spec != null && seen.spec.topSpeed > 0 ? seen.spec.topSpeed : 27;
			boost += (Math.max(0, Math.min(1, (speed / topIn - 0.6) / 0.4)) - boost) * (1 - Math.exp(-dt / 0.5));
			fovAdd = seat == SmpCars.TRUNK ? 0 : 3 * boost;
			lastOff = Double.NaN;
		} else {
			mode = type.isMirrored() ? "front" : "chase";
			// the car's own heading (not the seat's), with a spring
			double carYaw = -Math.toDegrees(M.yaw(view.qx, view.qy, view.qz, view.qw));
			M.unrotate(view.qx, view.qy, view.qz, view.qw, view.vx, view.vy, view.vz, AT);
			double forward = AT[2], left = AT[0];
			M.unrotate(view.qx, view.qy, view.qz, view.qw, view.wx, view.wy, view.wz, AT);
			double yawRate = -Math.toDegrees(AT[1]);                       // degrees a second to the right
			reversing = forward < -1.5 && view.gear < 0 ? Math.min(1, reversing + dt / 0.4) : Math.max(0, reversing - dt / 0.4);
			double head;
			if (oldChase) {
				head = carYaw + (reversing >= 1 ? 180 : 0);
			} else {
				// which end of the car the view is behind: it goes round once the car has travelled a block the other
				// way (a three-point turn's short shunts and a roll back on a slope leave it where it is)
				if (forward < -0.3 && view.gear < 0) {
					wentBack += -forward * dt;
					wentOn = 0;
				} else if (forward > 0.3) {
					wentOn += forward * dt;
					wentBack = 0;
				}
				if (viewChanged) {
					tailView = false;
					wentBack = wentOn = 0;
				} else if (!tailView && wentBack >= 1) {
					tailView = true;
				} else if (tailView && wentOn >= 1) {
					tailView = false;
				}
				head = carYaw + (tailView ? 180 : 0);
			}
			if (oldChase) {
				double want = head + (speed > 2 ? Math.max(-14, Math.min(14, yawRate * 0.18)) : 0);
				if (viewChanged) {
					chaseYaw = want;                       // (it was last moved when this view was last on)
				}
				chaseYaw += Mth.wrapDegrees(want - chaseYaw) * (1 - Math.exp(-dt * (reversing >= 1 || reversing <= 0 ? 5.0 : 2.0)));
				slip = 0;
			} else {
				// the slide: the angle from the nose to the way the car travels (to the right positive), nothing below
				// 3 blocks a second and all of it from 6 (no step), never from reversing, smoothed over an eighth of a second
				double fade = Math.max(0, Math.min(1, (speed - 3) / 3));
				fade = fade * fade * (3 - 2 * fade);
				double raw = forward > 0.5 ? Math.max(-45, Math.min(45, Math.toDegrees(Math.atan2(-left, forward)))) * fade : 0;
				slipLow += (raw - slipLow) * (1 - Math.exp(-dt / 0.12));
				slip = slipLow;
				double want = head + 0.6 * slipLow;
				if (viewChanged) {
					chaseYaw = want;
					chaseVel = 0;
				}
				// a critically damped spring: in a steady bend it runs tau seconds of turning behind
				// (going round to the other end of the car, into reverse or out of it, is a swing of its own: half a
				// second of spring and no limit, until the view is back within the limit)
				double off = Mth.wrapDegrees(chaseYaw - want);
				if (viewChanged) {
					swinging = false;
				} else if (Math.abs(off) > 90) {
					swinging = !faultJump;
				}
				double w = 2 / (swinging ? 0.5 : tau), e = Math.exp(-w * dt);
				double t = (chaseVel + w * off) * dt;
				chaseVel = (chaseVel - w * t) * e;
				chaseYaw = want + (off + t) * e;
				double lag = Mth.wrapDegrees(chaseYaw - head);
				if (swinging) {
					swinging = Math.abs(lag) > 20;
				} else {                                           // never further round than 28 degrees
					if (Math.abs(lag) > 28) {
						chaseYaw = head + Math.copySign(28, lag);
						chaseVel = yawRate;
					}
				}
			}
			chaseYaw = Mth.wrapDegrees(chaseYaw);
			double offNow = Mth.wrapDegrees(chaseYaw - carYaw);
			if (!Double.isNaN(lastOff)) {
				double step = Mth.wrapDegrees(offNow - lastOff);
				yawStepMax = Math.max(yawStepMax, Math.abs(step));
				rateMove += step;
				rateTime += sinceLast;
				if (rateTime >= 0.008) {
					yawRateMax = Math.max(yawRateMax, Math.abs(rateMove) / rateTime);
					rateMove = rateTime = 0;
				}
			} else {
				rateMove = rateTime = 0;
			}
			lastOff = offNow;
			// speed: a little further back and a little wider from 60 % of the car's top speed up (not in the old view)
			double top = seen.spec != null && seen.spec.topSpeed > 0 ? seen.spec.topSpeed : 27;
			double fast = oldChase ? 0 : Math.max(0, Math.min(1, (speed / top - 0.6) / 0.4));
			boost += (fast - boost) * (1 - Math.exp(-dt / 0.5));
			fovAdd = 5 * boost;
			SmpCarDef def = car.def();
			float[] lo = def.min, hi = def.max;
			double length = hi[2] - lo[2], height = hi[1] - lo[1];
			// the point the camera circles: the middle of the body, near the roof
			TMP.set((lo[0] + hi[0]) / 2, lo[1] + (float) height * 0.85f, (lo[2] + hi[2]) / 2);
			car.rot.transform(TMP);
			double px = car.x + TMP.x, py = car.y + TMP.y, pz = car.z + TMP.z;
			double want_d = 3.2 + length * 0.9 + 0.7 * boost;
			float camYaw = (float) (chaseYaw + rel + (type.isMirrored() ? 180 : 0));
			yawOff = Mth.wrapDegrees(chaseYaw + rel - carYaw);
			float camPitch = type.isMirrored() ? -pitch : pitch;
			// a block behind us pulls the camera in; the car's own body keeps it out: then it rises over the roof
			// (at once: the wall is there at once), and comes down again as room returns
			double chosen = -1, reachD = 0;
			for (int k = -1; k < 9 && chosen < 0; k++) {
				double tryLift = k < 0 ? Math.max(0, lift - dt * 40) : k == 0 ? lift : k * 10;
				if (k > 0 && tryLift <= lift) {
					continue;
				}
				double pch = Math.min(88, camPitch + tryLift);
				double d = reach(mc, p, px, py, pz, camYaw, pch, want_d);
				if (d >= Math.min(want_d, bodyExit(car, px, py, pz, camYaw, pch, lo, hi) + 0.7)) {
					chosen = tryLift;
					reachD = d;
				}
			}
			if (chosen < 0) {                                                 // boxed in: the seat's own eyes
				mode = "seat (no room)";
				seatEye(car, seat);
				x = AT[0];
				y = AT[1];
				z = AT[2];
				Q.set(TURN).rotateYXZ((float) Math.PI - rel * Mth.DEG_TO_RAD, -pitch * Mth.DEG_TO_RAD, 0);
				distance = 0;
				shownDist = 0;
			} else {
				lift = chosen;
				double pch = Math.min(88, camPitch + lift);
				// pulled in at once, let out again smoothly
				shownDist = reachD < shownDist || shownDist <= 0 ? reachD : Math.min(reachD, shownDist + dt * 12);
				direction(camYaw, pch, AT);
				x = px - AT[0] * shownDist;
				y = py - AT[1] * shownDist;
				z = pz - AT[2] * shownDist;
				Q.rotationYXZ((float) Math.PI - camYaw * Mth.DEG_TO_RAD, (float) (-pch * Mth.DEG_TO_RAD), 0);
				distance = shownDist;
				yaw = camYaw;
				pitch = (float) pch;
			}
		}
		height = y - car.y;
		// above 85 % of its top speed the view trembles very lightly: it turns by hundredths of a degree and stays in
		// its place (off: the U screen's "Car shake")
		double topNow = seen.spec != null && seen.spec.topSpeed > 0 ? seen.spec.topSpeed : 27;
		shake = SmpHud.carShake && seat != SmpCars.TRUNK ? Math.max(0, Math.min(1, (speed / topNow - 0.85) / 0.15)) : 0;
		if (shake > 0) {
			Q.rotateX((float) (shake * SHAKE * (Math.sin(now * 71) + 0.6 * Math.sin(now * 113 + 1))) * Mth.DEG_TO_RAD)
				.rotateZ((float) (shake * SHAKE * (Math.sin(now * 59 + 2) + 0.6 * Math.sin(now * 97))) * Mth.DEG_TO_RAD);
		}
		cam.webPlace(x, y, z, Q, yaw, pitch);
		// the camera in the car's own axes: rigid in first person (the tests hold it to that)
		double ox = REL[0], oy = REL[1], oz = REL[2];
		M.unrotate(view.qx, view.qy, view.qz, view.qw, x - view.px, y - view.py, z - view.pz, REL);
		relMoved = Double.isNaN(ox) ? 0 : Math.sqrt((REL[0] - ox) * (REL[0] - ox) + (REL[1] - oy) * (REL[1] - oy) + (REL[2] - oz) * (REL[2] - oz));
		if (mode.equals("seat")) {
			relMovedMax = Math.max(relMovedMax, relMoved);
		}
	}

	private static final Vector3f SEAT_USED = new Vector3f(), SEAT_DRAWN = new Vector3f();
	private static final Quaternionf UNTURN = new Quaternionf();
	private static int usedCar, usedSeat = -9;
	/** For the tests: how far the seat as it was DRAWN last frame was from the seat the eye was put on (car axes). */
	static double seatOff, seatOffMax;

	/**
	 * AT and TURN = the seat's point and facing in THIS frame's picture. This runs before the frame is drawn, and the
	 * model's body moves on its car (it leans back when pulling away, dips under braking): the renderer works this
	 * frame's variables and parts out now (ready(): once per frame, the draw then uses the same), or the eyes would
	 * sit a frame behind the dashboard.
	 */
	private static boolean seatNow(final SmpCarNet.Seen seen, final SmpCars.Car car, final int seat) {
		if (car.posed && usedCar == car.id && usedSeat == seat && car.seat(seat, AT, TURN)) {     // what was drawn, against what we used
			local(car, SEAT_DRAWN);
			seatOff = SEAT_DRAWN.distance(SEAT_USED);
			seatOffMax = Math.max(seatOffMax, seatOff);
		}
		if (!car.ready() || !car.seat(seat, AT, TURN)) {
			usedSeat = -9;
			return false;
		}
		local(car, SEAT_USED);
		usedCar = car.id;
		usedSeat = seat;
		return true;
	}

	/** AT in the car's own axes. */
	private static void local(final SmpCars.Car car, final Vector3f out) {
		out.set((float) (AT[0] - car.x), (float) (AT[1] - car.y), (float) (AT[2] - car.z));
		UNTURN.set(car.rot).conjugate().transform(out);
	}

	/** AT = the eyes of whoever sits in this seat (AT holds the seat's point, TURN its facing). */
	private static void seatEye(final SmpCars.Car car, final int seat) {
		car.seat(seat, AT, TURN);
		TMP.set(0, car.eyes(seat), 0);
		TURN.transform(TMP);
		AT[0] += TMP.x;
		AT[1] += TMP.y;
		AT[2] += TMP.z;
	}

	/** The way a camera with this yaw and pitch looks (Minecraft's angles). */
	private static void direction(final double yaw, final double pitch, final double[] out) {
		double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
		out[0] = -Math.sin(y) * Math.cos(p);
		out[1] = -Math.sin(p);
		out[2] = Math.cos(y) * Math.cos(p);
	}

	private static final double[] DIR = new double[3];

	/** How far back from the pivot a camera can sit before a block is in the way (vanilla's own test: 8 rays). */
	private static double reach(final Minecraft mc, final LocalPlayer p, final double px, final double py, final double pz, final double yaw,
		final double pitch, final double want) {
		direction(yaw, pitch, DIR);
		double d = want;
		for (int i = 0; i < 8; i++) {
			double ox = ((i & 1) * 2 - 1) * 0.1, oy = ((i >> 1 & 1) * 2 - 1) * 0.1, oz = ((i >> 2 & 1) * 2 - 1) * 0.1;
			Vec3 from = new Vec3(px + ox, py + oy, pz + oz);
			Vec3 to = new Vec3(from.x - DIR[0] * want, from.y - DIR[1] * want, from.z - DIR[2] * want);
			HitResult hit = mc.level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, p));
			if (hit.getType() != HitResult.Type.MISS) {
				double hd = Math.sqrt(hit.getLocation().distanceToSqr(px, py, pz));
				if (hd < d) {
					d = hd;
				}
			}
		}
		return d;
	}

	private static final Vector3f LOCAL = new Vector3f();
	private static final Quaternionf INV = new Quaternionf();

	/** How far from the pivot, going backwards along the view, the car's own body ends (its box as the model stands). */
	private static double bodyExit(final SmpCars.Car car, final double px, final double py, final double pz, final double yaw, final double pitch,
		final float[] lo, final float[] hi) {
		direction(yaw, pitch, DIR);
		INV.set(car.rot).conjugate();
		LOCAL.set((float) -DIR[0], (float) -DIR[1], (float) -DIR[2]);
		INV.transform(LOCAL);
		float dx = LOCAL.x, dy = LOCAL.y, dz = LOCAL.z;
		LOCAL.set((float) (px - car.x), (float) (py - car.y), (float) (pz - car.z));
		INV.transform(LOCAL);
		double exit = Double.MAX_VALUE;
		float[] o = {LOCAL.x, LOCAL.y, LOCAL.z}, d = {dx, dy, dz};
		for (int a = 0; a < 3; a++) {
			if (Math.abs(d[a]) < 1e-6f) {
				continue;
			}
			double t = ((d[a] > 0 ? hi[a] : lo[a]) - o[a]) / d[a];
			if (t < exit) {
				exit = t;
			}
		}
		return exit == Double.MAX_VALUE ? 0 : Math.max(0, exit);
	}
}
