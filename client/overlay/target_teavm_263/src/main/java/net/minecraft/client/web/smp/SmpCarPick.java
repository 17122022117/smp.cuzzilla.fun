// SMP cars (docs/CARS-PLAN.md § Driving client, "Clicking a car that drives past"). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.InputConstants;
import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarPick;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.Net;
import java.util.ArrayDeque;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Options;
import net.minecraft.client.SmpKeys;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A car that drives past is clicked where it is DRAWN. Its click boxes (vanilla Interaction entities) are where the
 * server last put them, moved by the client every third tick with no interpolation: against the picture they jump ahead
 * and stand while the car passes them (measured: up to 4 blocks ahead at 15 m/s on a slow link). So after vanilla's pick
 * (Minecraft.pick, once a frame and once a tick) every car drawn moving at {@link #MOVING} or faster is tested here:
 * the look against its pick box ({@link CarPick#box}, the box the server judges by) at the pose drawn on screen
 * ({@link CarClient#view}), within vanilla's entity reach, nearer blocks and entities winning as in vanilla. The hit
 * becomes a {@link CarHit}; a use or attack click on it goes to the server as C_PICK (the car and the point in the
 * car's own frame) instead of an entity click. A moving car's own click boxes are left out of vanilla's pick: a look that
 * misses the drawn car does not click a box that ran ahead of it. Slower and standing cars keep their click boxes,
 * exactly as vanilla clicks them (the server seats by its own ray then).
 *
 * <p>When. Vanilla runs a click in the next tick, up to 50 ms (and a frame or two) after the button went down; a car at
 * 15 m/s is most of a block further on by then. So the moment a use or attack button goes down (MouseHandler, and our own
 * presses through SmpKeys: touch, the pad) the look is judged against the picture on screen at that moment (the poses
 * of the frame last drawn, the eye and look that frame was drawn from), and the tick that runs the click takes that
 * verdict: the car and the point then, or, if no car was under the crosshair then, never a car that has driven into it
 * since. A click with no such note (a held button's repeats, a keyboard-bound use key) is judged in its tick.
 */
final class SmpCarPick {
	private SmpCarPick() {
	}

	/** A car drawn at least this fast (m/s) is picked by its picture; slower, its boxes lag it by under a tenth of a block. */
	static final double MOVING = 0.5;
	/** The name of a car's click box (smp-polish CarNet.BOX_NAME) before the car's id. */
	private static final String BOX_NAME = "smp-car ";
	/** A note older than this (ms) when its tick comes is not that click's (the button went down while no tick ran it). */
	private static final double NOTE_MS = 400;

	/** The look met a moving car's picture: the car and the point on it, in its own frame (about the centre of mass). */
	static final class CarHit extends EntityHitResult {
		final int car;
		final double x, y, z;

		CarHit(final Entity root, final Vec3 at, final int car, final double[] p) {
			super(root, at);
			this.car = car;
			x = p[0];
			y = p[1];
			z = p[2];
		}
	}

	/** What was on screen when a button went down: the car under the crosshair then (null: none). */
	private record Note(double ms, CarHit hit) {
	}

	private static final ArrayDeque<Note> USES = new ArrayDeque<>(), ATTACKS = new ArrayDeque<>();

	// for the tests (SmpCarDebug): picks sent, notes taken, and the last pick sent
	static int sentUse, sentAttack, notes, notesWithCar, refusedLate;
	static String lastSent = "";

	static void install() {
		Minecraft.webPick = SmpCarPick::pick;
		Minecraft.webCarUse = SmpCarPick::use;
		Minecraft.webCarAttack = SmpCarPick::attack;
		Minecraft.webCarAttackSent = h -> send(h, 0);
		MouseHandler.webKeyClick = SmpCarPick::pressed;
		SmpKeys.onClick = SmpCarPick::pressed;
	}

	private static int complaints;

	private static void complain(final Throwable t) {
		if (complaints++ < 20) {
			System.out.println("[smp] cars pick: " + t);
		}
	}

	// ------------------------------------------------------------------------------------------------ the look

	/** The eye and look the frame last drawn was drawn from (SmpCarNet.frame, with that frame's partial tick). */
	private static Vec3 frameEye, frameDir;
	/** How far vanilla's pick (moving cars' boxes left out) got, last time: nearer blocks and entities win. */
	private static double baseDistance = Double.MAX_VALUE;
	/** That pick itself, for a click whose note says no car was there. */
	private static HitResult lastBase;

	/** SmpCarNet.frame: the eye and look of the frame being drawn. */
	static void frame(final float partial) {
		Entity cam = Minecraft.getInstance().getCameraEntity();
		if (cam != null) {
			frameEye = cam.getEyePosition(partial);
			frameDir = cam.getViewVector(partial);
		}
	}

	private static HitResult pick(final HitResult vanilla, final Float partial) {
		try {
			return pickNow(vanilla, partial.floatValue());
		} catch (Throwable t) {
			complain(t);
			return vanilla;
		}
	}

	private static final double[] AT = new double[3], BEST = new double[3];

	private static HitResult pickNow(final HitResult vanilla, final float partial) {
		Minecraft mc = Minecraft.getInstance();
		CarClient c = SmpCarNet.client();
		Entity cam = mc.getCameraEntity();
		if (c == null || mc.player == null || mc.level == null || cam == null || mc.player.isSpectator()) {
			lastBase = null;
			return vanilla;
		}
		Vec3 eye = cam.getEyePosition(partial), dir = cam.getViewVector(partial);
		HitResult base = movingBox(vanilla, c) ? repick(mc, cam, partial, eye, dir, c) : vanilla;
		lastBase = base;
		baseDistance = base == null || base.getType() == HitResult.Type.MISS ? Double.MAX_VALUE : base.getLocation().distanceTo(eye);
		CarHit car = carOnLook(mc, c, eye, dir, baseDistance);
		return car != null ? car : base;
	}

	/** The nearest car drawn moving that the look meets within vanilla's entity reach and nearer than {@code before}; or null. */
	private static CarHit carOnLook(final Minecraft mc, final CarClient c, final Vec3 eye, final Vec3 dir, final double before) {
		double reach = mc.player.entityInteractionRange();
		CarClient.Known best = null;
		double bestT = Double.MAX_VALUE;
		for (CarClient.Known k : c.cars()) {
			if (k.id == SmpCarNet.myCar) {
				continue;                                  // (the server hides one's own car's boxes too: a click there uses the hand)
			}
			CarView v = c.view(k.id);
			SmpCarNet.Seen s = SmpCarNet.seen(k.id);
			if (v == null || s == null || s.pickLo == null || v.speed() < MOVING) {
				continue;
			}
			double t = CarPick.look(eye.x, eye.y, eye.z, dir.x, dir.y, dir.z, v.px, v.py, v.pz, v.qx, v.qy, v.qz, v.qw, s.pickLo, s.pickHi, AT);
			if (t >= 0 && t <= reach && t < bestT) {
				bestT = t;
				best = k;
				System.arraycopy(AT, 0, BEST, 0, 3);
			}
		}
		if (best == null || bestT >= before) {
			return null;
		}
		Entity root = mc.level.getEntity(best.entity);
		return root == null ? null : new CarHit(root, eye.add(dir.scale(bestT)), best.id, BEST);
	}

	/** The hit is a click box of a car this client draws moving (its own pick decides for that car). */
	private static boolean movingBox(final HitResult h, final CarClient c) {
		return h instanceof EntityHitResult eh && h.getType() == HitResult.Type.ENTITY && movingBox(eh.getEntity(), c);
	}

	private static boolean movingBox(final Entity e, final CarClient c) {
		int car = boxCar(e);
		if (car == 0) {
			return false;
		}
		CarView v = c.view(car);
		return v != null && v.speed() >= MOVING;
	}

	/** The car a click box belongs to (its name says), 0 = not a car's box or an unnamed one. */
	static int boxCar(final Entity e) {
		if (!(e instanceof Interaction)) {
			return 0;
		}
		Component name = e.getCustomName();
		String n = name == null ? null : name.getString();
		if (n == null || !n.startsWith(BOX_NAME)) {
			return 0;
		}
		try {
			return Integer.parseInt(n.substring(BOX_NAME.length()).trim());
		} catch (NumberFormatException bad) {
			return 0;
		}
	}

	/** Vanilla's own pick (LocalPlayer.pick) with the click boxes of every car drawn moving left out. */
	private static HitResult repick(final Minecraft mc, final Entity cam, final float partial, final Vec3 eye, final Vec3 dir, final CarClient c) {
		double blockRange = mc.player.blockInteractionRange(), entityRange = mc.player.entityInteractionRange();
		double max = Math.max(blockRange, entityRange);
		double maxSq = max * max;
		HitResult block = cam.pick(max, partial, false);
		double blockSq = block.getLocation().distanceToSqr(eye);
		if (block.getType() != HitResult.Type.MISS) {
			maxSq = blockSq;
			max = Math.sqrt(blockSq);
		}
		Vec3 to = eye.add(dir.x * max, dir.y * max, dir.z * max);
		AABB box = cam.getBoundingBox().expandTowards(dir.scale(max)).inflate(1.0, 1.0, 1.0);
		EntityHitResult entity = ProjectileUtil.getEntityHitResult(cam, eye, to, box,
			e -> EntitySelector.CAN_BE_PICKED.test(e) && !movingBox(e, c), maxSq);
		return entity != null && entity.getLocation().distanceToSqr(eye) < blockSq ? within(entity, eye, entityRange) : within(block, eye, blockRange);
	}

	private static HitResult within(final HitResult h, final Vec3 from, final double range) {
		Vec3 at = h.getLocation();
		if (at.closerThan(from, range)) {
			return h;
		}
		Direction d = Direction.getApproximateNearest(at.x - from.x, at.y - from.y, at.z - from.z);
		return BlockHitResult.miss(at, d, BlockPos.containing(at));
	}

	// ------------------------------------------------------------------------------------------------ the click

	/** A button went down (a mouse button, or one of our own presses): note the car under the crosshair on screen now. */
	private static void pressed(final InputConstants.Key key) {
		try {
			Minecraft mc = Minecraft.getInstance();
			Options o = mc.options;
			boolean use = o.keyUse.matches(key), attack = o.keyAttack.matches(key);
			CarClient c = SmpCarNet.client();
			if (!use && !attack || c == null || mc.player == null || mc.level == null || frameEye == null || mc.player.isSpectator()) {
				return;
			}
			Note n = new Note(SmpCars.now(), carOnLook(mc, c, frameEye, frameDir, baseDistance));
			notes++;
			if (n.hit != null) {
				notesWithCar++;
			}
			ArrayDeque<Note> q = use ? USES : ATTACKS;
			while (q.size() >= 4) {
				q.pollFirst();
			}
			q.addLast(n);
		} catch (Throwable t) {
			complain(t);
		}
	}

	/** The oldest note still young enough to be this click's, or null. */
	private static Note note(final ArrayDeque<Note> q) {
		double now = SmpCars.now();
		Note n;
		while ((n = q.pollFirst()) != null) {
			if (now - n.ms <= NOTE_MS) {
				return n;
			}
		}
		return null;
	}

	/** The hit this click meant: the car on screen when it went down, or vanilla's pick without a car that came since. */
	private static HitResult meant(final HitResult h, final ArrayDeque<Note> q) {
		Note n = note(q);
		if (n == null) {
			return h;                                    // (no note: judged now, as vanilla)
		}
		if (n.hit != null) {
			return n.hit;
		}
		if (h instanceof CarHit) {
			refusedLate++;                               // (no car under the crosshair when the button went down: not one that drove in since)
			return lastBase != null ? lastBase : BlockHitResult.miss(h.getLocation(), Direction.UP, BlockPos.containing(h.getLocation()));
		}
		return h;
	}

	/** Minecraft.startUseItem: null = sent as C_PICK (vanilla does nothing more), else the hit vanilla goes on with. */
	private static HitResult use(final HitResult h) {
		try {
			HitResult m = meant(h, USES);
			return send(m, Net.PICK_USE) ? null : m;
		} catch (Throwable t) {
			complain(t);
			return h;
		}
	}

	/** Minecraft.startAttack, before it looks at the hit: the hit the click meant (a CarHit goes as C_PICK, webCarAttackSent). */
	private static HitResult attack(final HitResult h) {
		try {
			return meant(h, ATTACKS);
		} catch (Throwable t) {
			complain(t);
			return h;
		}
	}

	/** A use or attack click on a moving car's picture: C_PICK (true = done, vanilla does nothing more with it). */
	private static boolean send(final HitResult h, final int button) {
		if (!(h instanceof CarHit ch) || SmpCarNet.client() == null) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		SmpCarNet.send(CarCodec.pick(ch.car, button, ch.x, ch.y, ch.z));
		lastSent = "{\"car\":" + ch.car + ",\"use\":" + (button == Net.PICK_USE) + ",\"at\":[" + ch.x + "," + ch.y + "," + ch.z + "],\"ms\":"
			+ SmpCars.now() + "}";
		if (button == Net.PICK_USE) {
			sentUse++;
			mc.player.swing(InteractionHand.MAIN_HAND, mc.player.getMainHandItem().getInteractAnimation(), false);
		} else {
			sentAttack++;
			mc.player.resetAttackStrengthTicker();      // (what vanilla's attack does here; the swing follows in vanilla's code)
		}
		return true;
	}
}
