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
		SmpCars.Car drawn;                          // the renderer's car we last filled (a new one after a world change)
		final Map<Integer, Integer> riders = new HashMap<>();   // seat → player entity id
		double[] spinTurns;                         // per physics wheel: degrees rolled since it appeared (never wrapped)
		double[] lastAngle;
		int[] wheelOf;                              // renderer wheel → physics wheel
		double lastForward = Double.NaN, lastAt;
		double accel;                               // smoothed, blocks/tick²
		boolean lights;
		SmpCarSound.Playing sound;

		Seen(final int id) {
			this.id = id;
		}
	}

	private static ClientPacketListener said;       // the connection we said hello on
	private static CarClient client;
	private static final SmpCarWorld WORLD = new SmpCarWorld();
	private static final Map<Integer, Seen> SEEN = new HashMap<>();
	private static final Map<Integer, Integer> ROOTS = new HashMap<>();   // the vanilla stand-in entity → car
	/** The server answered our hello: it has cars (no answer: cars are simply absent, nothing shows). */
	static boolean serverSpeaks;
	/** Where this client's player sits: the car (0 = on foot) and the seat. */
	static int myCar, mySeat = -1;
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

	private static void send(final byte[] data) {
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
				if (old != null) {
					s.riders.putAll(old.riders);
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
				if (s.drawn != null) {
					s.drawn.sit(seat, who == 0 ? -1 : who);
				}
				int me = mc.player.getId();
				if (who == me) {
					myCar = car;
					mySeat = seat;
					SmpCarCam.entered();
				} else if (who == 0 && was != null && was == me && myCar == car && mySeat == seat) {
					left();
				}
			}
			default -> {
			}
		}
	}

	private static void left() {
		myCar = 0;
		mySeat = -1;
		SmpCarInput.reset();
	}

	// ------------------------------------------------------------------------------------------------ to the renderer

	private static final double[] V3 = new double[3];
	private static final Quaternionf ROT = new Quaternionf();

	/** One car's picture for this frame: where it stands and every variable the model animates by. */
	private static void draw(final CarClient.Known k, final double now) {
		CarView view = client.view(k.id);
		Seen s = SEEN.get(k.id);
		if (view == null || s == null) {
			return;
		}
		SmpCars.Car car = SmpCars.put(k.id, k.model, null);
		if (car != s.drawn) {                          // a new picture (first time, or the world changed): who sits where
			s.drawn = car;
			s.wheelOf = null;
			for (Map.Entry<Integer, Integer> e : s.riders.entrySet()) {
				car.sit(e.getKey(), e.getValue());
			}
		}
		// the model's origin = the drawn centre of mass - rotation x comOffset
		M.rotate(view.qx, view.qy, view.qz, view.qw, s.spec.comX, s.spec.comY, s.spec.comZ, V3);
		ROT.set((float) view.qx, (float) view.qy, (float) view.qz, (float) view.qw);
		car.pose(view.px - V3[0], view.py - V3[1], view.pz - V3[2], ROT);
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
		M.unrotate(view.qx, view.qy, view.qz, view.qw, view.wx, view.wy, view.wz, V3);
		double yawRight = -V3[1];                       // rad/s, to the right positive (a turn about +y goes left)
		v.speed = Math.abs(forward);
		v.velocity = view.speed();
		v.verticalSpeed = view.vy;
		double dt = now - s.lastAt;
		if (!Double.isNaN(s.lastForward) && dt > 1e-4 && dt < 0.25) {
			double a = (forward - s.lastForward) / dt / 400;              // blocks/s² → blocks/tick²
			double blend = 1 - Math.exp(-dt / 0.08);
			s.accel += (a - s.accel) * blend;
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
		if (own != null) {
			v.fuel = s.spec.fuelCapacity > 0 ? Math.max(0, Math.min(1, own.fuel / s.spec.fuelCapacity)) : 1;
		}
		SmpCarDef def = car.def();
		if (def == null) {
			return;
		}
		if (s.wheelOf == null) {
			s.wheelOf = wheelMap(def, s.spec);
		}
		for (int i = 0; i < wheels; i++) {                // rolled on, never wrapped (the model reads how fast it turns)
			double d = Math.IEEEremainder(k.wheelAngle[i] - s.lastAngle[i], 2 * Math.PI);
			s.lastAngle[i] = k.wheelAngle[i];
			s.spinTurns[i] += Math.toDegrees(d);
		}
		for (int w = 0; w < def.wheels.length && w < v.wheelSpin.length; w++) {
			int i = s.wheelOf[w];
			if (i < 0 || i >= wheels) {
				continue;
			}
			CarSpec.Wheel pw = s.spec.wheels[i];
			v.wheelSpin[w] = s.spinTurns[i];
			// the hub: the mount (from the centre of mass) less what is left of the strut; against the pack's own height
			v.wheelTravel[w] = pw.y + s.spec.comY - (pw.restLength - view.compression[i]) - def.wheels[w].pos[1];
			v.wheelGrounded[w] = own != null ? own.grounded[i] : view.compression[i] > 1e-4;
			v.wheelFlat[w] = own != null && (own.flatMask >> i & 1) != 0;
		}
		try {
			boolean inside = k.id == myCar && Minecraft.getInstance().options.getCameraType().isFirstPerson();
			s.sound = SmpCarSound.frame(s.sound, car, k.model, inside);
		} catch (Throwable t) {
			complain("sound", t);
		}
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
}
