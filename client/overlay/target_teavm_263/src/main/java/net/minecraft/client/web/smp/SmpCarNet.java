// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarCodec;
import fun.cuzzilla.smp.cars.net.CarInput;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.net.Net;
import fun.cuzzilla.smp.cars.net.PhysCar;
import fun.cuzzilla.smp.cars.net.Wire;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import org.joml.Quaternionf;

/**
 * The smp:car channel and the driving client's frame (docs/CARS-PLAN.md § Netcode "For the client-rendering worker").
 * All the car netcode is {@link CarClient} (cars/net, the very classes the server runs): this class carries its
 * payloads, gives it the controls once a frame, and hands what it shows to the renderer ({@link SmpCars}) and the camera
 * ({@link SmpCarCam}).
 *
 * The frame runs from the camera's own update, right before the world is drawn, so the car a driver sees was stepped
 * with the keys as they are in this very frame (a step after the frame's end would cost a whole frame of lag).
 */
public final class SmpCarNet {
	static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("smp", "car");
	private static final Identifier REGISTER = Identifier.fromNamespaceAndPath("minecraft", "register");
	private static final ConcurrentLinkedQueue<byte[]> IN = new ConcurrentLinkedQueue<>();

	/** What this client knows of a car beyond the netcode's own record. */
	static final class Seen {
		final int id;
		CarSpec spec;                               // the physics spec the server sent (exact)
		double[] pickLo, pickHi;                    // the box a click on it is judged against (CarPick.box), car frame
		SmpCars.Car drawn;                          // the renderer's car we last filled (a new one after a world change)
		final Map<Integer, Integer> riders = new HashMap<>();   // seat → player entity id
		double[] spinTurns;                         // per physics wheel: degrees rolled since it appeared (never wrapped)
		double[] lastAngle;
		int[] wheelOf;                              // renderer wheel → physics wheel
		double wheelbase;
		double lastForward = Double.NaN, lastAt;
		double accel;                               // smoothed, blocks/tick²
		boolean lights;
		SmpCarSound.Playing sound;
		SmpCarSkid.Trail[] trails;                  // tyre marks and smoke (drift cars only)
		/** The survival layer's word on the car (S_STATUS): health, wreck, trunk lid, radio, flat tyres, paint, fuel. Null until told. */
		CarCodec.Status status;
		boolean ridersNew = true;                   // who sits where changed since the picture was told
		double impactAt;                            // when this car's last crash was heard (one sound per crash)

		Seen(final int id) {
			this.id = id;
		}
	}

	private static ClientPacketListener said;       // the connection we said hello on
	private static CarClient client;
	private static final SmpCarWorld WORLD = new SmpCarWorld();
	private static net.minecraft.client.multiplayer.ClientLevel level;
	private static final Map<Integer, Seen> SEEN = new HashMap<>();
	private static final Map<Integer, Integer> ROOTS = new HashMap<>();   // the vanilla stand-in entity → car
	/** The server answered our hello: it has cars (no answer: cars are simply absent, nothing shows). */
	static boolean serverSpeaks;
	/** Where this client's player sits: the car (0 = on foot) and the seat as the server counts (the trunk place comes
	 *  after the seats). */
	static int myCar, mySeat = -1;
	/** The trunk lid bit of S_STATUS's flags (Net.STATUS_LID on the survival layer). */
	static final int STATUS_LID = 2;
	/** For the tests: effects heard (S_FX) by kind, crashes of the car we drive, the last status. */
	static int fxCrash, fxHorn, fxRam, ownCrashes, statuses;
	private static double lastFrame;
	// counters, for the debug line and the tests
	static int frames, sent, received, malformed, maxSteps;
	static double stepMs, maxStepMs;

	private SmpCarNet() {
	}

	static void install() {
		var before = DiscardedPayload.webIncoming;     // SmpGunNet's
		DiscardedPayload.webIncoming = (id, data) -> {
			if (CHANNEL.equals(id)) {
				IN.add(data);
			} else if (before != null) {
				before.accept(id, data);
			}
		};
		Camera.webCar = SmpCarNet::frame;
		Minecraft.webCarArmedClick = () -> {
			if (!SmpCarInput.manual()) {                 // (by hand the click was a shift)
				armedClick();
			}
		};
		Minecraft.webCarDriver = () -> client != null && client.driving() != 0 && myCar != 0 && !eatsOrDrinks();
		Minecraft.webCarWheelUse = SmpCarNet::wheelUse;
		net.minecraft.client.gui.Hud.webItemName = SmpCarNet::wheelItemName;
		SmpCarPick.install();
	}

	static CarClient client() {
		return client;
	}

	static Seen seen(final int car) {
		return SEEN.get(car);
	}

	/** Seconds on the page's monotonic clock. */
	static double now() {
		return SmpCars.now() / 1000;
	}

	private static final double[] HIT = new double[3];
	private static double armedAt = -1e9;
	static int armedClicks;                          // (for the tests: notices sent)

	/** The driver clicked with a gun in hand and nothing happened: tell the server, which says why (once per drive). */
	private static void armedClick() {
		double now = System.currentTimeMillis() / 1000.0;
		if (now - armedAt >= 1) {                       // (the server passes one a second at most)
			armedAt = now;
			armedClicks++;
			send(CarCodec.note(Net.NOTE_ARMED_CLICK));
		}
	}

	static void send(final byte[] data) {
		ClientPacketListener c = Minecraft.getInstance().getConnection();
		if (c != null) {
			c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(CHANNEL, data)));
			sent++;
		}
	}

	/** LevelExtractor: the item display the server shows clients without our overlay isn't drawn here (we draw the car). */
	public static boolean hidden(final Entity e) {
		return !ROOTS.isEmpty() && ROOTS.containsKey(e.getId());
	}

	// ------------------------------------------------------------------------------------------------ the frame

	/** Camera.update, once per rendered frame, after vanilla placed the camera and before anything is drawn. */
	private static void frame(final Camera camera, final Float partial) {
		try {
			SmpCarPick.frame(partial);                 // (the eye and look this frame is drawn from: a click is judged on it)
			step();
		} catch (Throwable t) {
			complain("frame", t);
		}
		try {
			SmpCarCam.place(camera, partial);
		} catch (Throwable t) {
			complain("camera", t);
		}
	}

	private static int complaints;

	private static void complain(final String where, final Throwable t) {
		if (complaints++ < 20) {
			System.out.println("[smp] cars " + where + ": " + t);
		}
	}

	private static void step() {
		Minecraft mc = Minecraft.getInstance();
		ClientPacketListener c = mc.getConnection();
		if (c == null || mc.player == null || mc.level == null) {
			return;
		}
		double now = now();
		if (c != said) {                               // a new connection: everything from scratch
			said = c;
			reset();
			c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(REGISTER, CHANNEL.toString().getBytes(StandardCharsets.UTF_8))));
			client = new CarClient(WORLD);
			send(client.hello());
		}
		if (mc.level != level) {                       // (the ways cars drove belong to the world they drove them in)
			level = mc.level;
			client.elsewhere();
		}
		WORLD.level(mc.level);
		byte[] m;
		while ((m = IN.poll()) != null) {
			received++;
			try {
				own(m, mc);
				client.receive(m, now);
			} catch (Wire.Malformed bad) {
				malformed++;
				complain("payload type " + (m.length > 0 ? m[0] : -1), bad);
			}
		}
		int input = client.driving() != 0 ? SmpCarInput.sample(now, client) : 0;
		double t0 = SmpCars.now();
		for (byte[] out : client.frame(now, input)) {
			send(out);
		}
		stepMs = SmpCars.now() - t0;
		maxStepMs = Math.max(maxStepMs, stepMs);
		frames++;
		for (CarClient.Known k : client.cars()) {
			try {
				draw(k, now);
			} catch (Throwable t) {
				complain("car " + k.model, t);
			}
		}
		lastFrame = now;
		try {
			SmpCarWake.rush(client, now);
		} catch (Throwable t) {
			complain("wind", t);
		}
		SmpCarDebug.frame(now);
	}

	private static void reset() {
		IN.clear();
		for (Seen s : SEEN.values()) {
			SmpCarSound.stop(s.sound);
			SmpCars.remove(s.id);
		}
		SmpCarSound.silence();
		SEEN.clear();
		ROOTS.clear();
		SmpCarOwn.clear();
		SmpDriftOthers.reset();
		serverSpeaks = false;
		myCar = 0;
		mySeat = -1;
		SmpCarInput.reset();
		SmpCarCam.reset();
	}

	/** The messages that are ours to read (CarClient ignores them), and what we note of the ones it handles. */
	private static void own(final byte[] m, final Minecraft mc) {
		if (m.length == 0) {
			throw new Wire.Malformed("empty");
		}
		Wire.In in = new Wire.In(m);
		switch (in.u8()) {
			case Net.S_HELLO -> serverSpeaks = true;
			case Net.S_ADD -> {
				CarCodec.Add a = new CarCodec.Add();
				CarCodec.readAdd(in, a);
				Seen old = SEEN.remove(a.car);
				if (old != null) {
					SmpCarSound.stop(old.sound);
				}
				Seen s = new Seen(a.car);
				s.spec = CarSpec.decode(a.physSpec);
				s.pickLo = new double[3];
				s.pickHi = new double[3];
				fun.cuzzilla.smp.cars.net.CarPick.box(fun.cuzzilla.smp.cars.net.PhysCar.bodySpec(s.spec), s.pickLo, s.pickHi);
				if (old != null) {
					s.riders.putAll(old.riders);
					s.status = old.status;
				}
				SEEN.put(a.car, s);
				ROOTS.values().removeIf(v -> v == a.car);
				ROOTS.put(a.entity, a.car);
			}
			case Net.S_REMOVE -> {
				int car = in.varint();
				Seen gone = SEEN.remove(car);
				if (gone != null) {
					SmpCarSound.stop(gone.sound);
				}
				ROOTS.values().removeIf(v -> v == car);
				SmpDriftOthers.gone(car);
				SmpCars.remove(car);
				if (car == myCar) {
					left();
				}
			}
			case Net.S_SEAT -> {
				int car = in.varint(), seat = in.u8(), who = in.i32();
				Seen s = SEEN.get(car);
				if (s == null) {
					return;
				}
				Integer was = who == 0 ? s.riders.remove(seat) : s.riders.put(seat, who);
				s.ridersNew = true;
				int me = mc.player.getId();
				if (who == me) {
					myCar = car;
					mySeat = seat;
					SmpCarCam.entered();
				} else if (who == 0 && was != null && was == me && myCar == car && mySeat == seat) {
					left();
				}
			}
			case Net.S_STATUS -> {
				CarCodec.Status st = new CarCodec.Status();
				CarCodec.readStatus(in, st);
				statuses++;
				Seen s = SEEN.get(st.car);
				if (s != null) {
					s.status = st;
				}
			}
			case Net.S_OWN -> SmpCarOwn.set(CarCodec.readOwn(in));
			case Net.S_BOX -> SmpCarInput.choose(in.u8() != 0);
			case Net.S_FX -> {
				int car = in.varint(), kind = in.u8();
				double strength = in.i16() / 256.0;
				switch (kind) {
					case Net.FX_CRASH -> fxCrash++;
					case Net.FX_HORN -> fxHorn++;            // (the horn itself sounds from the car's horn bit, held as long as it is)
					case Net.FX_RAM -> fxRam++;
					default -> {
					}
				}
				Seen s = SEEN.get(car);
				// the car we drive crashed in our own simulation, a moment before the server said so: heard then
				if (s != null && kind != Net.FX_HORN && (client == null || client.driving() != car)) {
					crashed(s, strength, now());
				}
			}
			default -> {
			}
		}
	}

	/** A crash to hear: once per crash (a scrape reports many). */
	private static void crashed(final Seen s, final double strength, final double now) {
		if (now - s.impactAt < 0.25 || s.drawn == null) {
			return;
		}
		s.impactAt = now;
		CarClient.Known k = known(s.id);
		if (k != null) {
			SmpCarSound.crash(s.drawn, k.model, strength, s.id == myCar && Minecraft.getInstance().options.getCameraType().isFirstPerson());
		}
	}

	private static CarClient.Known known(final int car) {
		for (CarClient.Known k : client.cars()) {
			if (k.id == car) {
				return k;
			}
		}
		return null;
	}

	private static final org.joml.Vector3f LOOK = new org.joml.Vector3f();
	private static final Quaternionf BACK = new Quaternionf();

	/** SmpLookAt: the model id of the car whose body this point is at (its click boxes are what the crosshair hits), or null. */
	static String modelAt(final double x, final double y, final double z) {
		for (Seen s : SEEN.values()) {
			SmpCars.Car car = s.drawn;
			SmpCarDef def = car == null ? null : car.def();
			if (def == null) {
				continue;
			}
			LOOK.set((float) (x - car.x), (float) (y - car.y), (float) (z - car.z));
			BACK.set(car.rot).conjugate().transform(LOOK);
			float m = 0.75f;                               // (the click boxes are a little wider than the body)
			if (LOOK.x >= def.min[0] - m && LOOK.x <= def.max[0] + m && LOOK.y >= def.min[1] - m && LOOK.y <= def.max[1] + m
				&& LOOK.z >= def.min[2] - m && LOOK.z <= def.max[2] + m) {
				return def.id;
			}
		}
		return null;
	}

	/** The seat for the renderer and the camera: car.json's seat number, or SmpCars.TRUNK for the place after them. */
	static int seatOf(final SmpCars.Car car, final int serverSeat) {
		SmpCarDef def = car.def();
		return def != null && serverSeat >= def.seats.length ? SmpCars.TRUNK : serverSeat;
	}

	private static void left() {
		myCar = 0;
		mySeat = -1;
		SmpCarInput.reset();
	}

	// ------------------------------------------------------------------------------------------------ to the renderer

	private static final double[] V3 = new double[3];
	private static final Quaternionf ROT = new Quaternionf();

	/** How solid a car is drawn: one that goes through ours (drift together) is see-through where it would stand in our view, and gone where it
	 *  stands inside ours: everybody starts at the same place, and one would look into the other driver's face. */
	private static float ghost(final CarClient.Known k, final CarView view) {
		int mine = client.driving();
		CarView own = mine == 0 || mine == k.id || !k.add.spec.apart ? null : client.view(mine);
		if (own == null) {
			return 1;
		}
		double dx = view.px - own.px, dy = view.py - own.py, dz = view.pz - own.pz, away = Math.sqrt(dx * dx + dy * dy + dz * dz);
		return (float) Math.max(0, Math.min(1, (away - 2.5) / 6));
	}

	/** One car's picture for this frame: where it stands and every variable the model animates by. */
	private static void draw(final CarClient.Known k, final double now) {
		CarView view = client.view(k.id);
		Seen s = SEEN.get(k.id);
		if (view == null || s == null) {
			return;
		}
		// the paint: the model's variant by number (S_STATUS has the newest: a repaint), named once its files are here
		SmpCars.Car before = SmpCars.get(k.id);
		SmpCarDef known = before != null && before.carId.equals(k.model) ? before.def() : null;
		int paint = s.status != null ? s.status.paint : k.add.paint;
		String paintName = known != null && known.paintNames != null && paint >= 0 && paint < known.paintNames.length ? known.paintNames[paint] : null;
		SmpCars.Car car = SmpCars.put(k.id, k.model, paintName);
		if (car != s.drawn) {                          // a new picture (first time, or the world changed)
			s.drawn = car;
			s.wheelOf = null;
			s.ridersNew = true;
		}
		if (s.ridersNew && car.def() != null) {        // who sits where (the trunk place is the seat after the seats)
			s.ridersNew = false;
			int seats = car.def().seats.length;
			for (int i = 0; i < seats; i++) {
				Integer who = s.riders.get(i);
				car.sit(i, who == null ? -1 : who);
			}
			if (car.def().trunk != null) {
				Integer who = s.riders.get(seats);
				car.sitTrunk(who == null ? -1 : who);
			}
		}
		// the model's origin = the drawn centre of mass - rotation x comOffset
		M.rotate(view.qx, view.qy, view.qz, view.qw, s.spec.comX, s.spec.comY, s.spec.comZ, V3);
		ROT.set((float) view.qx, (float) view.qy, (float) view.qz, (float) view.qw);
		car.pose(view.px - V3[0], view.py - V3[1], view.pz - V3[2], ROT);
		car.ghost = ghost(k, view);
		SmpCarVars v = car.vars();
		if (v == null) {
			return;
		}
		int wheels = view.wheels;
		if (s.spinTurns == null || s.spinTurns.length != wheels) {
			s.spinTurns = new double[wheels];
			s.lastAngle = new double[wheels];
			for (int i = 0; i < wheels; i++) {
				s.lastAngle[i] = k.wheelAngle[i];
			}
		}
		// velocity in the car's own axes (x left, y up, z forward)
		M.unrotate(view.qx, view.qy, view.qz, view.qw, view.vx, view.vy, view.vz, V3);
		double left = V3[0], forward = V3[2];
		v.speed = Math.abs(forward);
		v.velocity = view.speed();
		v.verticalSpeed = view.vy;
		// What the packs' own small motions run on (the body's lean on its springs, riders swaying, aerials, an ornament
		// on a mirror), true values from the physics each frame (docs/CARS-PLAN.md decision 14, § Pack "modifiers"):
		// lateral_acceleration m/s² (centripetal: speed × yaw rate, positive in a right turn), acceleration = the change of
		// forward speed in blocks per tick per tick (m/s² ÷ 400), turn_indicator = yaw rate in degrees per tick. The one
		// pack rule that would sum an input for ever takes its change per tick instead (the car file's "delta").
		M.unrotate(view.qx, view.qy, view.qz, view.qw, view.wx, view.wy, view.wz, V3);
		double yawRight = -V3[1];                       // rad/s, to the right positive (a turn about +y goes left)
		double dt = now - s.lastAt;
		if (!Double.isNaN(s.lastForward) && dt > 1e-4 && dt < 0.25) {
			double a = (forward - s.lastForward) / dt / 400;              // blocks/s² → blocks/tick²
			s.accel += (a - s.accel) * (1 - Math.exp(-dt / 0.05));        // (over a pack tick: a frame's difference alone is noise)
		} else {
			s.accel = 0;
		}
		s.lastForward = forward;
		s.lastAt = now;
		v.acceleration = s.accel;
		v.lateral = forward * yawRight;
		v.yawRate = Math.toDegrees(yawRight) / 20;
		v.slip = v.velocity > 1 ? Math.toDegrees(Math.atan2(-left, Math.abs(forward))) : 0;
		v.rudder = Math.max(-45, Math.min(45, 45 * view.steer / s.spec.maxSteerTan));
		v.throttle = CarInput.throttle(view.input);
		v.brake = CarInput.brake(view.input);
		v.parkingBrake = CarInput.has(view.input, CarInput.HANDBRAKE);
		v.horn = CarInput.has(view.input, CarInput.HORN);
		v.headlight = CarInput.has(view.input, CarInput.LIGHTS);
		v.running = (view.flags & PhysCar.RUNNING) != 0;
		v.ignition = v.running;
		v.rpm = v.rpmFrom(view.rpm, s.spec.idleRpm, s.spec.redlineRpm);
		v.gear = view.gear;
		CarState own = client.driving() == k.id ? client.ownState() : null;
		CarCodec.Status st = s.status;
		if (own != null) {
			v.fuel = s.spec.fuelCapacity > 0 ? Math.max(0, Math.min(1, own.fuel / s.spec.fuelCapacity)) : 1;
			// our own crash: every hit against blocks once, from the netcode's latch (the core's own record lasts one
			// pack tick, less than a frame can be; and a correction that re-runs the crash must not sound again)
			SmpCarInput.capped(own.rollCapped, now);
			double hit = client.takeOwnImpact(HIT);
			if (hit > 1.5) {
				if (now - s.impactAt >= 0.25) {
					ownCrashes++;
					SmpCarInput.rumble(hit);
				}
				crashed(s, hit, now);
			}
		} else if (st != null) {
			v.fuel = st.fuel / 255.0;
		}
		if (st != null) {
			v.wrecked = (st.flags & Net.STATUS_WRECKED) != 0;
			car.health(st.health / st.maxHealth);
			car.trunkOpen((st.flags & STATUS_LID) != 0);
		}
		SmpCarDef def = car.def();
		if (def == null) {
			return;
		}
		if (s.wheelOf == null) {
			s.wheelOf = wheelMap(def, s.spec);
			double zf = 0, zr = 0;                        // the wheelbase as the physics takes it (CarSim)
			int nf = 0, nr = 0;
			for (CarSpec.Wheel pw : s.spec.wheels) {
				if (pw.steer > 0) {
					zf += pw.z;
					nf++;
				} else {
					zr += pw.z;
					nr++;
				}
			}
			double wb = nf > 0 && nr > 0 ? zf / nf - zr / nr : 0;
			s.wheelbase = wb > 0.5 ? wb : 2.6;
		}
		for (int i = 0; i < wheels; i++) {                // rolled on, never wrapped (the model reads how fast it turns)
			double d = fun.cuzzilla.smp.cars.net.M.halfTurn(k.wheelAngle[i] - s.lastAngle[i]);
			s.lastAngle[i] = k.wheelAngle[i];
			s.spinTurns[i] += Math.toDegrees(d);
		}
		try {
			s.trails = SmpCarSkid.car(s.trails, Minecraft.getInstance().level, s.spec, view, now, Math.max(0, Math.min(0.1, dt)), k.id == myCar || client.driving() == k.id);
		} catch (Throwable t) {
			complain("tyre marks", t);
		}
		for (int w = 0; w < def.wheels.length && w < v.wheelSpin.length; w++) {
			int i = s.wheelOf[w];
			if (i < 0 || i >= wheels) {
				continue;
			}
			CarSpec.Wheel pw = s.spec.wheels[i];
			v.wheelSpin[w] = s.spinTurns[i];
			// each steered wheel at the physics' own angle (the inner one turns more), not the pack's ratio of the rudder
			double t = view.steer * pw.steer;
			v.wheelSteer[w] = pw.steer == 0 ? Double.NaN
				: Math.toDegrees(Math.atan(t == 0 ? 0 : s.wheelbase * t / (s.wheelbase + t * pw.x)));
			// the hub: the mount (from the centre of mass) less what is left of the strut; against the pack's own height
			v.wheelTravel[w] = pw.y + s.spec.comY - (pw.restLength - view.compression[i]) - def.wheels[w].pos[1];
			v.wheelGrounded[w] = own != null ? own.grounded[i] : view.compression[i] > 1e-4;
			v.wheelFlat[w] = own != null ? (own.flatMask >> i & 1) != 0 : st != null && (st.flatMask >> i & 1) != 0;
		}
		try {
			boolean inside = k.id == myCar && Minecraft.getInstance().options.getCameraType().isFirstPerson();
			s.sound = SmpCarSound.frame(s.sound, car, k.model, inside);
		} catch (Throwable t) {
			complain("sound", t);
		}
	}

	/**
	 * The item in hand may be used at the wheel: the server marked it (racing's menu and restart items, Racing.wheelKey).
	 * The driver's use click then is a plain item use (Minecraft.handleKeybinds, apply_smp.py).
	 */
	static boolean holdsWheelItem() {
		net.minecraft.client.player.LocalPlayer p = Minecraft.getInstance().player;
		if (p == null) {
			return false;
		}
		net.minecraft.world.item.component.CustomData cd = p.getMainHandItem().get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
		return cd != null && cd.copyTag().getCompoundOrEmpty("PublicBukkitValues").contains("smppolish:wheel-use");
	}

	private static double wheelClickAt = -10;

	/** The driver's use click with an item for the wheel. Rolling by hand it was a shift down: the server says so (once). */
	private static boolean wheelUse() {
		if (!holdsWheelItem()) {
			return false;
		}
		if (!SmpCarInput.manual() || SmpCarInput.standing(client)) {
			return true;
		}
		double now = now();
		if (now - wheelClickAt >= 1) {                  // (the server passes one a second at most)
			wheelClickAt = now;
			send(CarCodec.note(Net.NOTE_WHEEL_CLICK));
		}
		return false;
	}

	/** The name over the hotbar: at the wheel of a manual car the item takes the click only when stopped. The item itself stays the same. */
	private static net.minecraft.network.chat.Component wheelItemName(final net.minecraft.network.chat.Component name) {
		if (!SmpCarInput.driving() || !SmpCarInput.manual() || !holdsWheelItem()) {
			return name;
		}
		return name.copy().append(net.minecraft.network.chat.Component.literal(" when stopped").withColor(0x9AA3A8));
	}

	/** Food or a drink in either hand: the one thing a driver's hands leave the wheel for (the clicks go to vanilla). */
	static boolean eatsOrDrinks() {
		net.minecraft.client.player.LocalPlayer p = Minecraft.getInstance().player;
		return p != null && (p.getMainHandItem().has(net.minecraft.core.component.DataComponents.CONSUMABLE)
			|| p.getOffhandItem().has(net.minecraft.core.component.DataComponents.CONSUMABLE));
	}

	/** Which physics wheel each wheel of the model is: the nearest one (the model's dual tyres share one). */
	private static int[] wheelMap(final SmpCarDef def, final CarSpec spec) {
		int[] map = new int[def.wheels.length];
		for (int w = 0; w < map.length; w++) {
			float[] p = def.wheels[w].pos;
			double best = Double.MAX_VALUE;
			map[w] = -1;
			for (int i = 0; i < spec.wheels.length; i++) {
				double dx = spec.wheels[i].x + spec.comX - p[0], dz = spec.wheels[i].z + spec.comZ - p[2];
				double d = dx * dx + dz * dz;
				if (d < best) {
					best = d;
					map[w] = i;
				}
			}
		}
		return map;
	}

	// ------------------------------------------------------------------------------------------------ getting in and out

	/** Ask for a seat in a car (255 = any free one, the driver's first). The server answers with S_SEAT. */
	static void enter(final int car, final int seat) {
		send(CarCodec.enter(car, seat));
	}

	static void exit() {
		send(CarCodec.exit());
	}

	private static double menuAt;
	static int menus;

	/** Ask the server for the car menu (fuel, radio dial, seats, trunk). It answers at most every 250 ms. */
	static void menu() {
		double now = now();
		if (myCar != 0 && now - menuAt >= 0.25) {
			menuAt = now;
			menus++;
			send(CarCodec.menu());
		}
	}

	/**
	 * The reload key was pressed (R; SmpGuns): in a car it is the car menu's, unless a passenger holds a gun (then it
	 * reloads; the driver's guns are off). True = it was ours.
	 */
	static boolean menuKey(final boolean gunInHand) {
		if (myCar == 0 || gunInHand && !(client != null && client.driving() != 0)) {
			return false;
		}
		menu();
		return true;
	}
}
