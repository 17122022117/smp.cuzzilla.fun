// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Avatar;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * People in cars: the player model sits on its seat (hips on the seat's point, eyes 0.87 above it), leans with the car in
 * every direction, and the driver's hands are on the wheel (or the handlebar) and turn with it.
 */
public final class SmpCarRiders {
	/** Vanilla's sitting pose has the hips this far above the entity's feet (12 px of leg, at a player's 15/16). */
	static final float HIPS = 0.70f;
	/** A sitting player's eyes above the seat's point (1.62 - 0.75), before the seat's scale. */
	static final float EYES = 0.87f;
	/** A standing player's eyes above the feet (the trunk's rider "stands" in a frame laid on its side). */
	static final float STANDING_EYES = 1.62f;
	private static final float FP_DROP = 6, FP_BACK = 2, FP_IN = 1;   // first person only (pixels of the model)

	private record Ride(SmpCars.Car car, int seat) {
	}

	private static final Map<Integer, Ride> RIDES = new HashMap<>();
	private static final double[] AT = new double[3];
	private static final Quaternionf TURN = new Quaternionf();

	private SmpCarRiders() {
	}

	static void install() {
		AvatarRenderer.webRide = new AvatarRenderer.WebRide() {
			@Override
			public void extract(final Avatar who, final AvatarRenderState s, final float partial) {
				SmpCarRiders.extract(who, s, partial);
			}

			@Override
			public boolean turn(final AvatarRenderState s, final PoseStack ps) {
				return SmpCarRiders.turn(s, ps);
			}
		};
		PlayerModel.webPose = SmpCarRiders::hands;
	}

	/** The local player drives and looks through their own eyes: only their arms are drawn, on the wheel. */
	static boolean selfDriving() {
		Minecraft mc = Minecraft.getInstance();
		if (!SmpHud.carArms || mc.player == null || !mc.options.getCameraType().isFirstPerson() || mc.getCameraEntity() != mc.player) {
			return false;
		}
		Ride r = RIDES.get(mc.player.getId());
		return r != null && r.car.def != null && r.seat >= 0 && r.car.def.seats[r.seat].driver;
	}

	/** LevelExtractor: someone lying in a closed trunk isn't drawn for anyone else (a stowaway); name tag and all. */
	public static boolean hidden(final net.minecraft.world.entity.Entity e) {
		if (RIDES.isEmpty()) {
			return false;
		}
		Ride r = RIDES.get(e.getId());
		return r != null && r.seat == SmpCars.TRUNK && !r.car.trunkOpen && e != Minecraft.getInstance().player;
	}

	/** Drives (hands on the wheel) or lies in a trunk: the car has the last word on that body. */
	static boolean busy(final int entity) {
		Ride r = RIDES.isEmpty() ? null : RIDES.get(entity);
		return r != null && (r.seat == SmpCars.TRUNK || r.car.def != null && r.seat >= 0 && r.car.def.seats[r.seat].driver);
	}

	/** This client's player lies in a trunk: the car, or null. */
	static SmpCars.Car inTrunk() {
		Minecraft mc = Minecraft.getInstance();
		Ride r = mc.player == null || RIDES.isEmpty() ? null : RIDES.get(mc.player.getId());
		return r != null && r.seat == SmpCars.TRUNK ? r.car : null;
	}

	private static float dark = 0;
	private static long darkAt;

	/**
	 * In a closed trunk it is dark: the body is drawn from outside only, so from inside the world would show through it.
	 * A black cover over the view, with a little light at the lid's seams; the lid opening lets the light in (0.4 s).
	 */
	static boolean trunkDark(final net.minecraft.client.gui.GuiGraphicsExtractor g) {
		SmpCars.Car c = inTrunk();
		long now = System.currentTimeMillis();
		float want = c == null || c.trunkOpen || !Minecraft.getInstance().options.getCameraType().isFirstPerson() ? 0 : 1;
		float step = Math.min(1, (now - darkAt) / 400f);
		darkAt = now;
		dark = want > dark ? Math.min(want, dark + step) : Math.max(want, dark - step);
		if (dark <= 0) {
			return false;
		}
		int w = g.guiWidth(), h = g.guiHeight();
		g.fill(0, 0, w, h, (int) (dark * 0.97f * 255) << 24);
		// daylight at the seams of the lid: a faint line where it meets the body
		int seam = (int) (dark * 0.10f * 255) << 24 | 0xC8C0B0;
		g.fill(w / 6, h / 3, w * 5 / 6, h / 3 + 1, seam);
		return dark != want;
	}

	/** LevelExtractor: draw the camera's own entity (the driver's arms). */
	public static boolean drawSelf(final net.minecraft.world.entity.Entity e) {
		return !RIDES.isEmpty() && e == Minecraft.getInstance().player && selfDriving();
	}

	/** GameRenderer: no vanilla first-person hand or held item while driving (passengers keep theirs: they may shoot). */
	public static boolean noHands() {
		return !RIDES.isEmpty() && selfDriving();
	}

	/** A car this see-through (SmpCars.Car.ghost) has nobody in it. */
	private static final float FACELESS = 0.35f;
	private static final java.util.Set<Integer> ARMS_ONLY = new java.util.HashSet<>();

	static void changed(final SmpCars.Car c) {
		leave(c);
		for (int i = 0; c.riders != null && i < c.riders.length; i++) {
			if (c.riders[i] > 0) {
				RIDES.put(c.riders[i], new Ride(c, i));
			}
		}
		if (c.trunkRider > 0) {
			RIDES.put(c.trunkRider, new Ride(c, SmpCars.TRUNK));
		}
	}

	static void leave(final SmpCars.Car c) {
		RIDES.values().removeIf(r -> r.car == c);
	}

	/** Drawn on the seat, wherever the entity itself is. */
	private static void extract(final Avatar who, final AvatarRenderState s, final float partial) {
		Ride r = RIDES.get(who.getId());
		if (r == null || !r.car.seat(r.seat, AT, TURN)) {
			// out of the car (or it is gone): the whole body again. The arms-only mark was only ever cleared below, on a
			// seat, so a driver who got out (or whose car went) kept it and was drawn as two arms in every outside view
			// on their own screen (owner 12-24, test plot: "no i can see u")
			ARMS_ONLY.remove(s.id);
			return;
		}
		Vector3f up = TURN.transform(new Vector3f(0, 1, 0)), ahead = TURN.transform(new Vector3f(0, 0, 1));
		boolean trunk = r.seat == SmpCars.TRUNK;
		// sitting: the hips on the seat's point; in the trunk the feet are there (a standing seat laid on its side)
		float k = trunk ? 0 : HIPS * r.car.def.seats[r.seat].scale[1];
		s.x = AT[0] - up.x * k;
		s.y = AT[1] - up.y * k;
		s.z = AT[2] - up.z * k;
		float yaw = (float) Math.toDegrees(Math.atan2(-ahead.x, ahead.z));
		s.bodyRot = yaw;
		// the head looks where the player looks, as far as a neck goes
		s.yRot = Mth.clamp(Mth.wrapDegrees(Mth.rotLerp(partial, who.yHeadRotO, who.yHeadRot) - yaw), -85, 85);
		if (trunk) {                                     // lying flat: the head lies with the body
			s.yRot = 0;
			s.xRot = 0;
		}
		s.isPassenger = !trunk;
		s.isCrouching = false;
		s.isFallFlying = false;
		s.isVisuallySwimming = false;
		s.swimAmount = 0;
		s.isAutoSpinAttack = false;
		s.walkAnimationSpeed = 0;
		s.walkAnimationPos = 0;
		s.capeLean = s.capeLean2 = s.capeFlap = 0;
		s.passengerOffset = null;
		s.lightCoords = r.car.light();
		if (r.car.ghost < FACELESS) {
			s.y -= 10_000;                                 // (a body can't be drawn see-through: out of everybody's sight, with its name)
			s.nameTag = null;
		}
		if (who == Minecraft.getInstance().player && selfDriving()) {
			// first person: the arms alone, bare (armour sleeves would come with the chest piece in front of the eye)
			ARMS_ONLY.add(s.id);
			s.headEquipment = s.chestEquipment = s.legsEquipment = s.feetEquipment = net.minecraft.world.item.ItemStack.EMPTY;
			s.rightHandItemStack = s.leftHandItemStack = net.minecraft.world.item.ItemStack.EMPTY;
			s.rightHandItemState.clear();
			s.leftHandItemState.clear();
			s.wornHeadType = null;
			s.wornHeadProfile = null;
			s.showCape = false;
			s.nameTag = null;
			s.scoreText = null;
			s.parrotOnLeftShoulder = s.parrotOnRightShoulder = null;
			s.arrowCount = s.stingerCount = 0;
			s.displayFireAnimation = false;
		} else {
			ARMS_ONLY.remove(s.id);
		}
	}

	private static Ride of(final AvatarRenderState s) {
		return RIDES.isEmpty() ? null : RIDES.get(s.id);
	}

	/** Instead of vanilla's upright turn: with the car. True = done. */
	private static boolean turn(final AvatarRenderState s, final PoseStack ps) {
		Ride r = of(s);
		if (r == null || !r.car.seat(r.seat, AT, TURN)) {
			return false;
		}
		s.shadowPieces.clear();                            // the car has one
		ps.rotate(TURN);
		float[] k = (r.seat == SmpCars.TRUNK ? r.car.def.trunk : r.car.def.seats[r.seat]).scale;   // the seat's scale is the rider's (wiki Part-Slots)
		ps.scale(k[0], k[1], k[2]);
		ps.rotateDegrees(Axis.YP, 180);
		return true;
	}

	/** After the pose: the driver's arms reach for the wheel. */
	private static void hands(final PlayerModel model, final AvatarRenderState s) {
		// the model is shared by every player: set what shows each time
		// (derived this frame: marked by this frame's extract AND still the driver's own first-person view now)
		boolean arms = !ARMS_ONLY.isEmpty() && ARMS_ONLY.contains(s.id) && of(s) != null && selfDriving()
			&& Minecraft.getInstance().player != null && s.id == Minecraft.getInstance().player.getId();
		model.head.visible = model.body.visible = model.leftLeg.visible = model.rightLeg.visible = !arms;
		SmpCarDebug.posed(s.id, arms);
		if (arms) {
			// seen from our own eyes the model's shoulders sit right beside the eye and fill the view: a driver looks over
			// their arms, so in first person the shoulders go lower, back and a little in (pixels, y down, +z back)
			model.leftArm.y += FP_DROP;
			model.rightArm.y += FP_DROP;
			model.leftArm.z += FP_BACK;
			model.rightArm.z += FP_BACK;
			model.leftArm.x -= FP_IN;
			model.rightArm.x += FP_IN;
		}
		Ride r = of(s);
		if (r == null || r.car.def == null || r.seat < 0 || !r.car.def.seats[r.seat].driver || !r.car.posed) {
			return;
		}
		SmpCarScene.Wheel w = r.car.scene.wheel();
		if (w == null) {
			return;
		}
		Matrix4f seat = new Matrix4f();
		r.car.scene.seat(r.seat, r.car.vars(), seat);
		Matrix4f toSeat = seat.invert(new Matrix4f()).mul(w.item().m);
		Vector3f point = new Vector3f();
		for (int side = 0; side < 2; side++) {
			w.hold(side == 0, point);
			toSeat.transformPosition(point);
			float[] k = r.car.def.seats[r.seat].scale;  // into the scaled rider's own measures
			point.div(k[0], k[1], k[2]);
			reach(side == 0 ? model.leftArm : model.rightArm, point, arms);
		}
	}

	/** Pixels from an arm's pivot (the shoulder) to where its hand closes round a grip or rim. */
	private static final float HAND = 9;

	/** Points an arm at a place given from the seat's point (+x left, +y up, +z forward, blocks). */
	private static void reach(final ModelPart arm, final Vector3f p, final boolean armsOnly) {
		// player model space: pixels, y down, facing -z, scaled by 15/16, its feet 1.501 below the origin
		float k = 16 / 0.9375f;
		float x = p.x * k - arm.x, y = 1.501f * 16 - (p.y + HIPS) * k - arm.y, z = -p.z * k - arm.z;
		float len = (float) Math.sqrt(x * x + y * y + z * z);
		if (len < 1e-3f) {
			return;
		}
		if (armsOnly) {
			// in first person only the arms are drawn: the shoulder moves along the line to the grip until the hand is
			// on it, so the hands hold the wheel or the handlebar's grips at any reach, steering angle and field of view
			float move = (len - HAND) / len;
			arm.x += x * move;
			arm.y += y * move;
			arm.z += z * move;
			x -= x * move;
			y -= y * move;
			z -= z * move;
			len = HAND;
		}
		arm.xRot = -(float) Math.acos(Mth.clamp(y / len, -1, 1));
		arm.yRot = (float) Math.atan2(-x, -z);
		arm.zRot = 0;
	}
}
