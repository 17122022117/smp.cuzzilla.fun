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
 * "riders": {"0": "name"}}]}
 */
final class SmpCarLabHook {
	private static final boolean HERE = local();
	private static JsonArray cars;
	private static boolean fresh;
	private static int seq;                         // the scene's number, echoed: the tests wait for theirs                   // a new scene: every car starts from scratch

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
			seq = j.has("seq") ? j.get("seq").getAsInt() : 0;
			// webcraft's fast defaults turn entity shadows off (WebMain.applyFastDefaults); the sheets show them on
			net.minecraft.client.Minecraft.getInstance().options.entityShadows().set(!j.has("shadows") || j.get("shadows").getAsBoolean());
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
		Quaternionf q = new Quaternionf().rotateY((float) Math.toRadians(-ypr.get(0).getAsDouble()))
			.rotateX((float) Math.toRadians(ypr.get(1).getAsDouble())).rotateZ((float) Math.toRadians(ypr.get(2).getAsDouble()));
		c.pose(at.get(0).getAsDouble(), at.get(1).getAsDouble(), at.get(2).getAsDouble(), q);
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
		if (!Double.isNaN(SmpCars.frozenAt) && !c.settled) {
			// a still picture: run the car's own modifiers for three seconds first, as if it had stood there
			for (int t = 60; t > 0; t--) {
				v.advance(SmpCars.frozenAt - t);
			}
			c.settled = true;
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

	private static void var(final SmpCarVars v, final String k, final JsonElement e) {
		switch (k) {
			case "speed": v.speed = e.getAsDouble(); break;
			case "velocity": v.velocity = e.getAsDouble(); break;
			case "acceleration": v.acceleration = e.getAsDouble(); break;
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
		StringBuilder b = new StringBuilder("{\"seq\":").append(seq).append(',').append(SmpCarPack.state()).append(",\"drawn\":").append(SmpCars.drawn)
			.append(",\"quads\":").append(SmpCars.lastQuads).append(",\"ms\":").append(SmpCars.drawMs)
			.append(",\"lights\":").append(SmpCarGlow.blocks)
			.append(",\"shadows\":").append(SmpCars.shadows).append(",\"shadowsSkipped\":").append(SmpCars.shadowsSkipped).append(",\"on\":{");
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
				.append(",\"pieces\":").append(c.scene.pieces.size()).append(",\"lit\":").append(c.scene.pieces.stream().filter(p -> p.lit).count())
				.append(",\"eyes\":[");
			double[] at = new double[3];
			Quaternionf q = new Quaternionf();
			for (int i = 0; i < d.seats.length; i++) {
				c.seat(i, at, q);
				org.joml.Vector3f up = q.transform(new org.joml.Vector3f(0, SmpCarRiders.EYES * d.seats[i].scale[1], 0));
				b.append(i == 0 ? "" : ",").append('[').append(at[0] + up.x).append(',').append(at[1] + up.y).append(',').append(at[2] + up.z).append(']');
			}
			b.append("],\"gauges\":[");                       // each: centre, then the way it faces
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
