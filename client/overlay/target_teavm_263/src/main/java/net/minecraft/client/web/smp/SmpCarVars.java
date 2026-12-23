// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream. Plain Java (no Minecraft classes):
// unit-tested by client/test/carlab.

package net.minecraft.client.web.smp;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * One car's animation variables (IV's names and units, wiki "Animation Variables"). Whoever moves the car fills the
 * public fields each frame (the driving client from its simulation, watchers from the snapshots, the lab by hand);
 * {@link #advance} then runs the car's variable modifiers and everything that integrates over time. Everything an op can
 * read is answered by {@link #get}.
 */
final class SmpCarVars implements SmpCarAnim.Vals {
	// ---- motion
	public double speed;                // blocks/s along the car's nose (sign ignored)
	public double velocity;             // blocks/s, any direction
	public double verticalSpeed;        // blocks/s, up positive
	public double acceleration;         // change of forward speed, blocks/tick per tick, speeding up positive
	public double lateral;              // centrifugal, blocks/s²: positive in a right turn
	public double yawRate;              // degrees per tick, to the right positive
	public double slip;                 // degrees between the nose and the motion
	public double terrainDistance;      // blocks to the ground below
	public double pitch, roll;          // degrees: nose down, leaning to the right (set by SmpCars from the pose)
	public double time;                 // the world's time of day in ticks (set by SmpCars): the dashboard clock
	// ---- controls
	public double rudder;               // degrees, right positive: the steering wheel (±45 = full lock)
	public double throttle, brake;      // 0..1
	public boolean parkingBrake, horn, headlight, leftSignal, rightSignal;
	/** Doors and other parts people switch: "door_l" → 1 open, 0 closed. */
	public final Map<String, Double> switches = new HashMap<>();
	// ---- engine
	public boolean running, starter, ignition;   // ignition (IV's magneto): the key is on
	public double rpm;                  // in the pack engine's own range, see rpmFrom
	public int gear;                    // -1 reverse, 0 neutral, 1.. forward
	public boolean badShift, backfired; // events: true for the tick they happen in
	public double engineTemp = Double.NaN;       // °C; NaN = the warm-up below
	// ---- condition
	public double fuel = 1;             // 0..1
	public boolean wrecked;             // out of health
	// ---- weather and ground
	public double rain, snowfall;       // rain 0 clear, 1 rain, 2 thunder; snowfall 0/1
	public double ambientTemp = 25;     // °C
	public String inMaterial = "";      // what the car stands in or on ("water", "grass"...)
	public String terrainMaterial = ""; // the ground below, however far
	// ---- per wheel, in car.json's wheels order
	public final double[] wheelSpin;    // degrees rolled since the car appeared, forwards positive on both sides
	public final double[] wheelSteer;   // degrees to the right; NaN = from rudder
	public final double[] wheelTravel;  // blocks the hub sits above its rest position in the body
	public final boolean[] wheelGrounded, wheelFlat;
	public final String[] wheelMaterial;
	public final boolean[] seatTaken;   // in car.json's seats order

	/** Hours the engine has run in the car's life. Counts on by itself; the server's stored figure sets it. */
	public double engineHours;
	/** Tests: variables that read these values, whatever the car does. */
	Map<String, Double> forced;

	private static final double IDLE_TEMP = 90;
	private final SmpCarDef def;
	private final Store[] stores;       // modifier results per slot context, 0 = the car
	private final SmpCarAnim.Clock[][] clocks;
	private final double[] turned, turnedAt;     // ground_angular_velocity: each wheel's degrees per tick, and its last spin
	private double now, engineTurn, shaftTurn, temp = Double.NaN;
	private long tick = Long.MIN_VALUE;
	private boolean ticking;
	private int lastGear;
	private double shiftStart = Double.NEGATIVE_INFINITY;
	private boolean upshift;
	private final double idleRpm, maxRpm, safeRpm, limitRpm, clutchTime;
	private final double[] ratios;      // IV order: reverse, neutral, 1...
	private final boolean automatic;

	SmpCarVars(final SmpCarDef def) {
		this.def = def;
		int w = def.wheels.length;
		wheelSpin = new double[w];
		wheelSteer = new double[w];
		Arrays.fill(wheelSteer, Double.NaN);
		wheelTravel = new double[w];
		turned = new double[w];
		turnedAt = new double[w];
		wheelGrounded = new boolean[w];
		Arrays.fill(wheelGrounded, true);
		wheelFlat = new boolean[w];
		wheelMaterial = new String[w];
		seatTaken = new boolean[def.seats.length];
		stores = new Store[def.slotCount];
		clocks = new SmpCarAnim.Clock[def.slotCount][];
		com.google.gson.JsonObject e = def.engine != null ? def.engine : new com.google.gson.JsonObject();
		idleRpm = SmpCarAnim.num(e, "idleRPM");
		maxRpm = Math.max(1, SmpCarAnim.num(e, "maxRPM"));
		safeRpm = e.has("maxSafeRPM") ? SmpCarAnim.num(e, "maxSafeRPM") : maxRpm;
		limitRpm = SmpCarAnim.num(e, "revlimitRPM") > 0 ? SmpCarAnim.num(e, "revlimitRPM") : safeRpm;
		clutchTime = SmpCarAnim.num(e, "clutchTime");
		automatic = SmpCarAnim.flag(e, "isAutomatic");
		ratios = new double[e.has("gearRatios") ? e.getAsJsonArray("gearRatios").size() : 0];
		for (int i = 0; i < ratios.length; i++) {
			ratios[i] = e.getAsJsonArray("gearRatios").get(i).getAsDouble();
		}
		own(def.mods, 0);                          // the car's own variables start at 0 (IV: an unset variable reads 0)
		for (SmpCarDef.Slot s : def.slots) {
			if (s.part != null) {
				own(s.part.mods, s.slot);
			}
		}
		for (String s : def.initial) {
			if (!s.startsWith("door_")) {          // doors stay shut until someone gets in or out (§ Pack "initial")
				store(0).put(s, 1);
			}
		}
	}

	private void own(final SmpCarAnim.Mod[] mods, final int slot) {
		for (SmpCarAnim.Mod m : mods) {
			if (!m.var.startsWith("door_") && Double.isNaN(slot == 0 ? Double.NaN : ofPart(m.var, slot(slot)))) {
				store(slot).put(m.var, store(slot).current(m.var));
			}
		}
	}

	/** The blocks the car has done in its life, in thousands (its own modifiers count it from {@link #speed}). */
	double odometer() {
		return store(0).current("odometer");
	}

	/** One of the car's own modifier variables, as it stands now (the lab reads body_roll / body_pitch). */
	double own(final String var) {
		return store(0).current(var);
	}

	/** The same in a part slot's context (its own modifiers' results), as it stands now. */
	double own(final String var, final int slot) {
		return store(slot).current(var);
	}

	/** The server's stored figure, when the car comes into sight. */
	void odometer(final double thousands) {
		Var v = new Var();
		v.prev = v.cur = thousands;
		store(0).put("odometer", v);
	}

	/** Our physics' engine speed in the pack engine's range (idle → idle, limiter → limiter), so that its fans, gauges
	 *  and sounds, which were made for that range, are right. */
	double rpmFrom(final double own, final double ownIdle, final double ownLimit) {
		if (own <= ownIdle) {
			return ownIdle <= 0 ? 0 : Math.max(0, own) / ownIdle * idleRpm;
		}
		return idleRpm + (own - ownIdle) / Math.max(1, ownLimit - ownIdle) * (limitRpm - idleRpm);
	}

	// ------------------------------------------------------------------------------------------------------ time
	private static final class Var {
		double prev, cur;
	}

	/** A context's modifier results. Read between two ticks they are interpolated. */
	private final class Store extends HashMap<String, Var> implements SmpCarAnim.Store {
		private final int slot;

		Store(final int slot) {
			this.slot = slot;
		}

		@Override
		public double current(final String var) {
			Var v = get(var);
			return v != null ? v.cur : switchOr(var);
		}

		private double switchOr(final String var) {
			Double d = switches.get(var);
			return d != null ? d : 0;
		}

		@Override
		public void put(final String var, final double value) {
			Var v = get(var);
			if (v == null) {
				v = new Var();
				v.prev = value;
				put(var, v);
			}
			v.cur = value;
		}
	}

	private Store store(final int slot) {
		if (stores[slot] == null) {
			stores[slot] = new Store(slot);
		}
		return stores[slot];
	}

	/** Moves the car's time on to {@code ticks} (whole world ticks + the partial tick). */
	void advance(final double ticks) {
		long t = (long) Math.floor(ticks);
		if (tick == Long.MIN_VALUE || ticks < now) {
			now = ticks;
			tick = t - 1;
			lastGear = gear;
		}
		double dt = ticks - now;
		engineTurn += rpm * 360 / 1200 * dt;
		for (int i = 0; i < turned.length && dt > 0; i++) {
			// (a jump of the number itself, as on the car's first frame, is no speed)
			double d = (wheelSpin[i] - turnedAt[i]) / dt;
			turned[i] = Math.abs(d) > 720 ? 0 : d;
			turnedAt[i] = wheelSpin[i];
		}
		if (running) {
			engineHours += dt / 72000;
		}
		double ratio = gear + 1 >= 0 && gear + 1 < ratios.length ? ratios[gear + 1] : 0;
		shaftTurn += rpm * 360 / 1200 * dt * ratio * def.axleRatio;       // (the wiki's rotation × gearing × axleRatio)
		if (gear != lastGear) {
			upshift = gear > lastGear;
			shiftStart = ticks;
			lastGear = gear;
		}
		if (t - tick > 40) {                       // a long pause (the car was out of view): don't replay it all
			tick = t - 40;
		}
		ticking = true;
		while (tick < t) {
			now = ++tick;
			// warms up in about a minute, faster under load; cools to the air when off
			double goal = running ? IDLE_TEMP + 15 * Math.min(1, rpm / limitRpm) * throttle : ambientTemp;
			temp = Double.isNaN(temp) ? ambientTemp : temp + (goal - temp) * (running ? 0.0025 : 0.0008);
			for (Store s : stores) {
				if (s != null) {
					for (Var v : s.values()) {
						v.prev = v.cur;
					}
				}
			}
			SmpCarAnim.tick(def.mods, this, 0, store(0));
			for (SmpCarDef.Slot s : def.slots) {
				if (s.part != null && s.part.mods.length > 0) {
					SmpCarAnim.tick(s.part.mods, this, s.slot, store(s.slot));
				}
			}
		}
		ticking = false;
		now = ticks;
	}

	@Override
	public double now() {
		return now;
	}

	@Override
	public SmpCarAnim.Clock clock(final int slot, final int id) {
		SmpCarAnim.Clock[] c = clocks[slot];
		if (c == null) {
			c = clocks[slot] = new SmpCarAnim.Clock[def.opCount];
		}
		if (c[id] == null) {
			c[id] = new SmpCarAnim.Clock();
		}
		return c[id];
	}

	// ---------------------------------------------------------------------------------------------------- values
	/** Which slot a context belongs to (0 = the car itself). */
	private SmpCarDef.Slot[] bySlot;

	private SmpCarDef.Slot slot(final int n) {
		if (bySlot == null) {
			bySlot = new SmpCarDef.Slot[def.slotCount];
			for (SmpCarDef.Slot s : def.slots) {
				bySlot[s.slot] = s;
			}
		}
		return bySlot[n];
	}

	@Override
	public double get(final SmpCarAnim.Op op, final int slot) {
		if (op.cycle != null) {                        // off X, on Y, off Z ticks: on between the two edges, both left out
			int[] c = op.cycle;
			long at = Math.floorMod((long) Math.floor(now), Math.max(1, c[0] + c[1] + c[2]));
			return at > c[0] && at < c[0] + c[1] ? 1 : 0;
		}
		if (op.piston != null && forced == null) {                       // sector X (from 1) of Y, shifted by Z degrees
			double deg = (op.piston[3] == 1 ? engineTurn / 2 : engineTurn) + op.piston[2];
			double at = deg - 360 * Math.floor(deg / 360);
			int of = Math.max(1, op.piston[1]);
			return (int) (at / (360.0 / of)) + 1 == op.piston[0] ? 1 : 0;
		}
		return get(op.var, slot);
	}

	double get(final String name, final int slot) {
		String var = name;
		int at = slot;
		if (var.startsWith("parent_")) {
			var = var.substring(7);
			at = 0;
		}
		for (;; at = 0) {                              // the part first, then the car (IV's hierarchy)
			Var v = stores[at] == null ? null : stores[at].get(var);
			if (v != null) {
				return ticking ? v.cur : v.prev + (v.cur - v.prev) * (now - tick);
			}
			if (at == 0) {
				return ofCar(var);
			}
			double p = ofPart(var, slot(at));
			if (!Double.isNaN(p)) {
				return p;
			}
		}
	}

	private static double b(final boolean b) {
		return b ? 1 : 0;
	}

	/** A part's own variables; NaN = not one. */
	private double ofPart(final String var, final SmpCarDef.Slot s) {
		if (forced != null && forced.containsKey(var)) {
			return forced.get(var);
		}
		int w = s.wheel;
		switch (var) {
			case "part_ismirrored": return b(s.mirrored);
			case "part_isonfront": return b(s.front);
			case "part_isspare": return b(s.spare);
			case "seat_occupied": return b(s.seatIndex >= 0 && seatTaken[s.seatIndex]);
			case "rudder":                             // a wheel: its fed angle through its own ratio, else the rudder itself
				return w < 0 ? Double.NaN : s.steer != 0 && !Double.isNaN(wheelSteer[w]) ? wheelSteer[w] / s.steer : rawRudder();
			case "ground_rotation": return w < 0 ? 0 : s.mirrored ? -wheelSpin[w] : wheelSpin[w];
			case "ground_rotation_normalized": return w < 0 ? 0 : (s.mirrored ? -1 : 1) * (wheelSpin[w] - 360 * Math.floor(wheelSpin[w] / 360));
			case "ground_angular_velocity": return w < 0 ? 0 : s.mirrored ? -turned[w] : turned[w];
			case "ground_onground": return b(w >= 0 && wheelGrounded[w]);
			default:
				return var.startsWith("ground_blockmaterial_")
					? b(w >= 0 && wheelGrounded[w] && var.substring(21).equals(wheelMaterial[w])) : Double.NaN;
		}
	}

	/**
	 * The steered front wheels' mean angle as drawn (degrees, right +): the driving side's wheelSteer where given (the
	 * physics' real angle), else the rudder through the wheel's own ratio. Handlebars are drawn at it.
	 */
	double frontAngle() {
		double sum = 0;
		int n = 0;
		for (SmpCarDef.Slot s : def.slots) {
			if (s.wheel >= 0 && s.front && s.steer != 0) {
				sum += Double.isNaN(wheelSteer[s.wheel]) ? rawRudder() * s.steer : wheelSteer[s.wheel];
				n++;
			}
		}
		return n == 0 ? rawRudder() : sum / n;
	}

	/** The rudder as given (the lab's forced value, else the driving side's). */
	private double rawRudder() {
		return forced != null && forced.containsKey("rudder") ? forced.get("rudder") : rudder;
	}

	private double ofCar(final String var) {
		if ("rudder".equals(var)) {                  // (before the forced values: handlebars follow the wheels, forced or not)
			return def.bars > 0 ? frontAngle() / def.bars : rawRudder();
		}
		if (forced != null && forced.containsKey(var)) {
			return forced.get(var);
		}
		switch (var) {
			case "speed": return Math.abs(speed);
			case "velocity": return Math.abs(velocity);
			case "vertical_speed": return verticalSpeed;
			case "acceleration": return acceleration;
			case "lateral_acceleration": return lateral;
			case "turn_indicator": return yawRate;
			case "slip_degrees": return slip;
			case "slip": return 75 * Math.sin(Math.toRadians(slip));
			case "pitch": return pitch;
			case "roll": return roll;
			case "time": return time;
			case "terrain_distance": return terrainDistance;
			case "throttle": return throttle;
			case "brake": return brake;
			case "p_brake": return b(parkingBrake);
			case "horn": return b(horn);
			case "headlight": return b(headlight);
			case "left_turn_signal": return b(leftSignal);
			case "right_turn_signal": return b(rightSignal);
			case "door": return b(!parkingBrake);
			case "engines_running": case "engine_running": return b(running);
			case "engine_powered": return b(rpm > 0);
			case "engine_starter": return b(starter);
			case "engine_magneto": return b(ignition || running);
			case "engine_rpm": return rpm;
			case "engine_rpm_percent": return rpm / maxRpm;
			case "engine_rpm_percent_safe": return rpm / safeRpm;
			case "engine_rpm_percent_revlimit": return rpm / limitRpm;
			case "engine_rpm_safe": return safeRpm;
			case "engine_hours": return engineHours;
			case "engine_gear": return gear;
			case "engine_reversed": return b(gear < 0);
			case "engine_gearshift": return gear == 0 ? 0 : automatic ? 15 * Integer.signum(gear) : 5 * gear;
			case "engine_gearshift_hvertical": return gear == 0 ? 0 : 15 * ((gear < 0 ? 1 : gear) % 2 == 1 ? 1 : -1);
			case "engine_gearshift_hhorizontal": return gateAcross();
			case "engine_rotation": return engineTurn;
			case "engine_sin": return Math.sin(Math.toRadians(engineTurn % 360));
			case "engine_cos": return Math.cos(Math.toRadians(engineTurn % 360));
			case "engine_driveshaft_rotation": return shaftTurn;
			case "engine_driveshaft_sin": return Math.sin(Math.toRadians(shaftTurn % 360));
			case "engine_driveshaft_cos": return Math.cos(Math.toRadians(shaftTurn % 360));
			case "engine_clutch_upshift": return b(upshift && now - shiftStart < clutchTime);
			case "engine_clutch_downshift": return b(!upshift && now - shiftStart < clutchTime);
			case "engine_revlimit_backfire": return b(running && rpm >= limitRpm);
			case "engine_backfired": return b(backfired);
			case "engine_badshift": return b(badShift);
			case "engine_temp": return !Double.isNaN(engineTemp) ? engineTemp : Double.isNaN(temp) ? ambientTemp : temp;
			case "engine_temp_ambient": return ambientTemp;
			case "electric_power": return running ? 14 : 12;     // no battery upkeep (owner): never flat
			case "fuel": case "fuel_percent": return fuel;
			case "damage_totaled": return b(wrecked);
			case "rain_strength": return rain;
			case "snowfall_strength": return snowfall;
			case "tick": return now;
			case "random": {
				long h = ((long) Math.floor(now) * 0x9E3779B97F4A7C15L) ^ System.identityHashCode(this);
				h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
				return (h >>> 40) / (double) (1 << 24);
			}
			default:
				if (var.startsWith("terrain_blockmaterial_")) {
					return b(var.substring(22).equals(terrainMaterial));
				}
				if (var.startsWith("blockmaterial_")) {
					return b(var.substring(14).equals(inMaterial));
				}
				Double d = switches.get(var);
				if (d == null && !var.startsWith("door_")) {
					UNKNOWN.add(var);
				}
				return d != null ? d : 0;
		}
	}

	/** Variables somebody read that nothing provides (the tests want this empty). */
	static final java.util.Set<String> UNKNOWN = new java.util.TreeSet<>();

	/** The gear lever's sideways angle: the H's columns (1-2, 3-4, ...) spread over ±10° up to 4 gears, ±5° above. */
	private double gateAcross() {
		int gears = Math.max(1, ratios.length - 2), columns = (gears + 1) / 2;
		if (gear == 0 || columns < 2) {
			return 0;
		}
		double side = gears <= 4 ? 10 : 5;
		return gear < 0 ? -side : -side + 2 * side * ((gear - 1) / 2) / (columns - 1);
	}
}
