// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import org.joml.Quaternionf;
import org.teavm.jso.JSBody;

/**
 * The car lab (client/test/car_sheets.py): puts any car in any state in the world without a server car. The tests set
 * window.__smpCarLab = a JSON text and read window.__smpCars. Only on a page served from this machine: on the real site
 * neither exists.
 *
 * {"time": ticks (stops the clock; null = running), "cars": [{"id", "car", "paint", "at": [x, y, z], "ypr": [yaw, pitch,
 * roll] (degrees; yaw as the player's), "health", "vars": {any SmpCarVars field}, "switches": {"door_l": 1},
 * "riders": {"0": "name"}, "trunk": {"rider": "name", "open": false}, "drive": {"speed": blocks/s, "turn": degrees/s (right), "turnFor": seconds (then straight), "brake": blocks/s² (straight only), "follow": seat}}]}
 * A driven car leaves "at"/"ypr" at the scene's start and moves on along a line or a circle; with "follow" this client's
 * player rides along at that seat's eyes (spectator, so the server takes the moves). Each frame the lab notes the time
 * and the mean block light of the road 5-15 blocks ahead (window.__smpCars.trace).
 */
final class SmpCarLabHook {
	private static final boolean HERE = local();
	private static JsonArray cars;
	private static boolean fresh;
	private static final java.util.Map<Integer, JsonArray> WATCH = new java.util.HashMap<>();
	private static int seq;
	private static double start;                    // ms: when the scene began (driven cars start then)
	private static final StringBuilder trace = new StringBuilder();
	private static int traced;                         // the scene's number, echoed: the tests wait for theirs                   // a new scene: every car starts from scratch

	private SmpCarLabHook() {
	}

	static void frame() {
		if (!HERE) {
			return;
		}
		String text = take();
		if (text != null) {
			JsonObject j = JsonParser.parseString(text).getAsJsonObject();
			SmpCars.frozenAt = j.has("time") && !j.get("time").isJsonNull() ? j.get("time").getAsDouble() : Double.NaN;
			cars = j.getAsJsonArray("cars");
			fresh = true;
			start = SmpCars.now();
			trace.setLength(0);
			// the sheets project with a fixed field of view: no widening while the (spectator) lab player flies
			Minecraft.getInstance().options.fovEffectScale().set(0.0);
			if (j.has("fov")) {
				Minecraft.getInstance().options.fov().set(j.get("fov").getAsInt());
			}
			traced = 0;
			seq = j.has("seq") ? j.get("seq").getAsInt() : 0;
			java.util.Set<Integer> keep = new java.util.HashSet<>();
			for (JsonElement e : cars) {
				keep.add(e.getAsJsonObject().get("id").getAsInt());
			}
			for (SmpCars.Car c : new java.util.ArrayList<>(SmpCars.all())) {
				if (!keep.contains(c.id)) {
					SmpCars.remove(c.id);
				}
			}
		}
		if (cars != null) {
			for (JsonElement e : cars) {
				set(e.getAsJsonObject());
			}
			fresh = false;
			show(state());
		}
	}

	private static void set(final JsonObject j) {
		SmpCars.Car c = SmpCars.put(j.get("id").getAsInt(), j.get("car").getAsString(), j.has("paint") ? j.get("paint").getAsString() : null);
		JsonArray at = j.getAsJsonArray("at"), ypr = j.getAsJsonArray("ypr");
		double x = at.get(0).getAsDouble(), y = at.get(1).getAsDouble(), z = at.get(2).getAsDouble(), yaw = ypr.get(0).getAsDouble();
		JsonObject drive = j.has("drive") ? j.getAsJsonObject("drive") : null;
		if (drive != null) {
			double t = (SmpCars.now() - start) / 1000;
			double sp = drive.get("speed").getAsDouble(), w = drive.has("turn") ? drive.get("turn").getAsDouble() : 0;
			double arc = drive.has("turnFor") ? Math.min(t, drive.get("turnFor").getAsDouble()) : t;   // then straight on
			double a0 = Math.toRadians(yaw), a1 = Math.toRadians(yaw + w * arc);
			// heading yaw: forward = (-sin, cos) like the player's; turning right = yaw rising
			if (Math.abs(w) < 1e-6) {
				x -= Math.sin(a0) * gone(drive, t);
				z += Math.cos(a0) * gone(drive, t);
			} else {
				double rr = sp / Math.toRadians(w);          // signed radius
				x += rr * (Math.cos(a1) - Math.cos(a0)) - Math.sin(a1) * sp * (t - arc);
				z += rr * (Math.sin(a1) - Math.sin(a0)) + Math.cos(a1) * sp * (t - arc);
			}
			yaw += w * arc;
		}
		Quaternionf q = new Quaternionf().rotateY((float) Math.toRadians(-yaw))
			.rotateX((float) Math.toRadians(ypr.get(1).getAsDouble())).rotateZ((float) Math.toRadians(ypr.get(2).getAsDouble()));
		c.pose(x, y, z, q);
		c.health(j.has("health") ? j.get("health").getAsDouble() : 1);
		if (fresh || c.labFresh) {
			c.restart();                               // nothing left over from the scene before
		}
		SmpCarVars v = c.vars();
		c.labFresh = v == null;
		if (v == null) {
			return;
		}
		c.noWheel = j.has("noWheel") && j.get("noWheel").getAsBoolean();
		c.noShadow = j.has("noShadow") && j.get("noShadow").getAsBoolean();
		c.noMasks = j.has("noMasks") && j.get("noMasks").getAsBoolean();
		c.twin = j.has("twin") ? j.getAsJsonObject("twin").get("obj").getAsString() : null;
		c.twinLayer = j.has("twin") && j.getAsJsonObject("twin").has("layer") ? j.getAsJsonObject("twin").get("layer").getAsInt() : 0;
		c.hide = null;
		if (j.has("hide")) {
			c.hide = new java.util.HashSet<>();
			for (JsonElement e : j.getAsJsonArray("hide")) {
				c.hide.add(e.getAsString());
			}
		}
		if (j.has("watch")) {                          // modifier results to report: "var" (the car's) or "slot:var"
			WATCH.put(c.id, j.getAsJsonArray("watch"));
		} else {
			WATCH.remove(c.id);
		}
		if (j.has("switches")) {
			for (Map.Entry<String, JsonElement> e : j.getAsJsonObject("switches").entrySet()) {
				v.switches.put(e.getKey(), e.getValue().getAsDouble());
			}
		}
		if (j.has("vars")) {
			for (Map.Entry<String, JsonElement> e : j.getAsJsonObject("vars").entrySet()) {
				var(v, e.getKey(), e.getValue());
			}
		}
		if (drive != null) {
			v.speed = v.velocity = vv(drive, (SmpCars.now() - start) / 1000);
			// the packs' lean inputs, true values as the driving client feeds them (CARS-PLAN Later owner decisions, item
			// 14): lateral in m/s² (a right turn, yaw rising, positive), acceleration = the change of forward speed per tick
			// in blocks/tick (m/s² / 400), yawRate in degrees per tick. A pack modifier marked "delta" reads their change.
			double w = drive.has("turn") ? drive.get("turn").getAsDouble() : 0;
			if (drive.has("turnFor") && (SmpCars.now() - start) / 1000 >= drive.get("turnFor").getAsDouble()) {
				w = 0;
			}
			double b = drive.has("brake") ? drive.get("brake").getAsDouble() : 0;
			v.lateral = v.speed * Math.toRadians(w);
			v.acceleration = b > 0 && v.speed > 0 ? -b / 400 : 0;
			v.yawRate = w / 20;
		}
		if (!Double.isNaN(SmpCars.frozenAt) && !c.settled) {
			// a still picture: run the car's own modifiers for three seconds first, as if it had stood there
			for (int t = 60; t > 0; t--) {
				v.advance(SmpCars.frozenAt - t);
			}
			c.settled = true;
		}
		if (drive != null && drive.has("follow")) {
			follow(c, drive.get("follow").getAsInt(), c.rot.getEulerAnglesYXZ(new org.joml.Vector3f()).y);
		}
		if (j.has("trunk") && c.def.trunk != null) {
			JsonObject t = j.getAsJsonObject("trunk");
			int who = 0;
			if (t.has("rider")) {
				for (Player p : Minecraft.getInstance().level.players()) {
					if (p.getGameProfile().name().equals(t.get("rider").getAsString())) {
						who = p.getId();
					}
				}
			}
			if (c.trunkRider != who) {
				c.sitTrunk(who);
			}
			boolean open = t.has("open") && t.get("open").getAsBoolean();
			if (c.trunkOpen != open) {
				c.trunkOpen(open);
			}
		}
		if (j.has("riders")) {
			for (Map.Entry<String, JsonElement> e : j.getAsJsonObject("riders").entrySet()) {
				int seat = Integer.parseInt(e.getKey()), who = -1;
				for (Player p : Minecraft.getInstance().level.players()) {
					if (p.getGameProfile().name().equals(e.getValue().getAsString())) {
						who = p.getId();
					}
				}
				if (seat < c.def.seats.length && c.riders[seat] != Math.max(0, who)) {
					c.sit(seat, who);
				}
			}
		}
	}

	/** The driven car's speed at {@code t} seconds: "speed", less "brake" blocks/s² until it stands. */
	private static double vv(final JsonObject drive, final double t) {
		double sp = drive.get("speed").getAsDouble(), b = drive.has("brake") ? drive.get("brake").getAsDouble() : 0;
		return Math.max(0, sp - b * t);
	}

	/** How far the driven car has gone at {@code t} seconds. */
	private static double gone(final JsonObject drive, final double t) {
		double sp = drive.get("speed").getAsDouble(), b = drive.has("brake") ? drive.get("brake").getAsDouble() : 0;
		double tt = b > 0 ? Math.min(t, sp / b) : t;
		return sp * tt - b * tt * tt / 2;
	}

	/** This client's player at a seat's eyes, looking ahead, and the road's light 5-15 blocks ahead noted. */
	private static void follow(final SmpCars.Car c, final int seat, final double heading) {
		var p = Minecraft.getInstance().player;
		if (p == null || c.def() == null) {
			return;
		}
		double[] at = new double[3];
		c.seat(seat, at, null);
		float yaw = (float) -Math.toDegrees(heading);
		p.setPos(at[0], at[1] + c.eyes(seat) - p.getEyeHeight(), at[2]);
		p.setYRot(yaw);
		p.setYHeadRot(yaw);
		p.setXRot(8);
		p.setOldPosAndRot();
		var world = Minecraft.getInstance().level;
		double fx = Math.sin(heading), fz = Math.cos(heading), sum = 0;
		int n = 0;
		net.minecraft.core.BlockPos.MutableBlockPos b = new net.minecraft.core.BlockPos.MutableBlockPos();
		for (int d = 5; d <= 15; d++) {
			for (int side = -1; side <= 1; side++) {
				b.set(Math.floor(c.x + fx * d + fz * side), Math.floor(c.y + 0.2), Math.floor(c.z + fz * d - fx * side));
				sum += world.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, b);
				n++;
			}
		}
		if (traced++ < 2000) {
			trace.append(trace.length() == 0 ? "" : ",").append('[').append(Math.round(SmpCars.now() - start)).append(',')
				.append(Math.round(sum / n * 100) / 100.0).append(']');
		}
	}

	private static void var(final SmpCarVars v, final String k, final JsonElement e) {
		switch (k) {
			case "speed": v.speed = e.getAsDouble(); break;
			case "velocity": v.velocity = e.getAsDouble(); break;
			case "acceleration": v.acceleration = e.getAsDouble(); break;   // the packs' lean inputs: true values (item 14)
			case "lateral": v.lateral = e.getAsDouble(); break;
			case "yawRate": v.yawRate = e.getAsDouble(); break;
			case "slip": v.slip = e.getAsDouble(); break;
			case "rudder": v.rudder = e.getAsDouble(); break;
			case "throttle": v.throttle = e.getAsDouble(); break;
			case "brake": v.brake = e.getAsDouble(); break;
			case "parkingBrake": v.parkingBrake = e.getAsBoolean(); break;
			case "horn": v.horn = e.getAsBoolean(); break;
			case "headlight": v.headlight = e.getAsBoolean(); break;
			case "leftSignal": v.leftSignal = e.getAsBoolean(); break;
			case "rightSignal": v.rightSignal = e.getAsBoolean(); break;
			case "running": v.running = e.getAsBoolean(); break;
			case "starter": v.starter = e.getAsBoolean(); break;
			case "ignition": v.ignition = e.getAsBoolean(); break;
			case "rpm": v.rpm = e.getAsDouble(); break;
			case "gear": v.gear = e.getAsInt(); break;
			case "engineTemp": v.engineTemp = e.getAsDouble(); break;
			case "odometer": v.odometer(e.getAsDouble()); break;
			case "engineHours": v.engineHours = e.getAsDouble(); break;
			case "fuel": v.fuel = e.getAsDouble(); break;
			case "wrecked": v.wrecked = e.getAsBoolean(); break;
			case "wheelSpin": all(v.wheelSpin, e); break;
			case "wheelSteer": all(v.wheelSteer, e); break;
			case "wheelTravel": all(v.wheelTravel, e); break;
			case "wheelFlat":
				for (int i = 0; i < v.wheelFlat.length; i++) {
					v.wheelFlat[i] = i < e.getAsJsonArray().size() && e.getAsJsonArray().get(i).getAsBoolean();
				}
				break;
			default: System.out.println("[smp] car lab: no variable " + k);
		}
	}

	private static void all(final double[] to, final JsonElement e) {
		JsonArray a = e.getAsJsonArray();
		for (int i = 0; i < to.length; i++) {
			to[i] = a.get(Math.min(i, a.size() - 1)).getAsDouble();
		}
	}

	private static String state() {
		StringBuilder b = new StringBuilder("{\"seq\":").append(seq).append(",\"trace\":[").append(trace).append("],").append(SmpCarPack.state()).append(",\"drawn\":").append(SmpCars.drawn)
			.append(",\"quads\":").append(SmpCars.lastQuads).append(",\"ms\":").append(SmpCars.drawMs)
			.append(",\"lights\":").append(SmpCarGlow.blocks)
			.append(",\"shadows\":").append(SmpCars.shadows).append(",\"shadowsSkipped\":").append(SmpCars.shadowsSkipped).append(",\"maskMs\":").append(SmpCarDef.maskNanos / 1e6).append(",\"maskQuads\":").append(SmpCarDef.maskQuads).append(",\"on\":{");
		boolean first = true;
		for (SmpCars.Car c : SmpCars.all()) {
			SmpCarDef d = c.def;
			b.append(first ? "" : ",").append('"').append(c.id).append("\":");
			first = false;
			if (d == null) {
				b.append("null");
				continue;
			}
			b.append("{\"failed\":").append(c.failed).append(",\"min\":").append(java.util.Arrays.toString(d.min)).append(",\"max\":")
				.append(java.util.Arrays.toString(d.max)).append(",\"paint\":").append(SmpCarPack.texture(d.paints[Math.max(0, java.util.Arrays.asList(d.paintNames).indexOf(c.paint))][0]) != null)
				.append(",\"pieces\":").append(c.scene.pieces.size()).append(",\"lit\":").append(c.scene.pieces.stream().filter(p -> p.lit).count()).append(",\"spots\":").append(c.glow.spots())
				.append(",\"eyes\":[");
			double[] at = new double[3];
			Quaternionf q = new Quaternionf();
			for (int i = 0; i < d.seats.length; i++) {
				c.seat(i, at, q);
				org.joml.Vector3f up = q.transform(new org.joml.Vector3f(0, SmpCarRiders.EYES * d.seats[i].scale[1], 0));
				b.append(i == 0 ? "" : ",").append('[').append(at[0] + up.x).append(',').append(at[1] + up.y).append(',').append(at[2] + up.z).append(']');
			}
			b.append("],\"grips\":");                       // where the driver's hands hold (world), or null
			SmpCarScene.Wheel wh = c.posed ? c.scene.wheel() : null;
			if (wh == null) {
				b.append("null");
			} else {
				b.append('[');
				for (int side = 0; side < 2; side++) {
					org.joml.Vector3f gp = new org.joml.Vector3f();
					wh.hold(side == 0, gp);
					wh.item().m.transformPosition(gp);
					c.rot.transform(gp);
					b.append(side == 0 ? "" : ",").append('[').append(c.x + gp.x).append(',').append(c.y + gp.y).append(',').append(c.z + gp.z).append(']');
				}
				b.append(']');
			}
			b.append(",\"maskMs\":").append(d.ownMaskNanos / 1e6).append(",\"maskQuads\":").append(d.ownMaskQuads);
			b.append(",\"handlebar\":").append(wh != null && wh.bars());
			b.append(",\"watch\":{");
			JsonArray wa = WATCH.get(c.id);
			for (int i = 0; wa != null && c.vars() != null && i < wa.size(); i++) {
				String k = wa.get(i).getAsString();
				int colon = k.indexOf(':');
				double val = colon < 0 ? c.vars().own(k) : c.vars().own(k.substring(colon + 1), Integer.parseInt(k.substring(0, colon)));
				b.append(i == 0 ? "" : ",").append('"').append(k).append("\":").append(val);
			}
			b.append('}');
			b.append(",\"packRoll\":").append(c.vars() == null ? 0 : c.vars().own("body_roll"))
				.append(",\"packPitch\":").append(c.vars() == null ? 0 : c.vars().own("body_pitch"));
			b.append(",\"trunkEye\":");
			if (d.trunk != null && c.seat(SmpCars.TRUNK, at, q)) {
				org.joml.Vector3f up = q.transform(new org.joml.Vector3f(0, c.eyes(SmpCars.TRUNK), 0));
				b.append('[').append(at[0] + up.x).append(',').append(at[1] + up.y).append(',').append(at[2] + up.z).append(']');
			} else {
				b.append("null");
			}
			b.append(",\"gauges\":[");                       // each: centre, then the way it faces
			for (int i = 0; i < d.gauges.length; i++) {
				org.joml.Vector3f p = c.rot.transform(d.gauges[i].place.transformPosition(new org.joml.Vector3f()));
				org.joml.Vector3f n = c.rot.transform(d.gauges[i].place.transformDirection(new org.joml.Vector3f(0, 0, 1)).normalize());
				b.append(i == 0 ? "" : ",").append('[').append(c.x + p.x).append(',').append(c.y + p.y).append(',').append(c.z + p.z)
					.append(',').append(n.x).append(',').append(n.y).append(',').append(n.z).append(']');
			}
			b.append("]}");
		}
		return b.append("}}").toString();
	}

	@JSBody(script = "return /^(localhost|127\\.0\\.0\\.1)$/.test(location.hostname);")
	private static native boolean local();

	@JSBody(script = "var t = window.__smpCarLab; window.__smpCarLab = null; return typeof t === 'string' ? t : null;")
	private static native String take();

	@JSBody(params = "s", script = "window.__smpCars = s;")
	private static native void show(String s);
}
