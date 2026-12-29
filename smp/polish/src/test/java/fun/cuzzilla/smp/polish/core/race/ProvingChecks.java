package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.physics.GridWorld;
import fun.cuzzilla.smp.cars.physics.CarInput;
import fun.cuzzilla.smp.cars.physics.CarSim;
import fun.cuzzilla.smp.cars.physics.CarSpec;
import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.Vec3;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Gate;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.GateKind;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The proving ground, measured in every car: drag strip times (100 and 201 blocks, the quarter mile, the trap speed),
 * braking from 25 b/s in the braking box, the skidpad (lateral and the circle's time), and the slab climb (every car
 * over it, never climb-blocked). The numbers go to proving.ref.json (TrackLapTest.writeRef) with the pack geometry.
 */
final class ProvingChecks {
    private ProvingChecks() {
    }

    record Numbers(double t100, double t201, double quarter, double trap, double brakeFrom, double brakeDist, double lateralG, double circle, double climbTop) {
    }

    static void check(BuiltTrack t) throws IOException {
        Map<String, Numbers> all = new LinkedHashMap<>();
        for (String car : RaceRig.carsFor(t.spec)) {
            Numbers n = measure(t, car);
            System.out.println("proving " + car + ": " + n);
            assertTrue(n.quarter() > 5 && n.quarter() < 40, car + " quarter mile " + n.quarter());
            assertTrue(n.trap() > 10, car + " trap " + n.trap());
            double decel = n.brakeFrom() * n.brakeFrom() / (2 * n.brakeDist());
            // no more than its tyres give on the road (the race cars' grip factor included), no less than 8
            CarSpec cs = RaceRig.spec(car);
            double air = cs.drag * n.brakeFrom() * n.brakeFrom() / cs.mass / 2;   // (what the air takes, its mean over the stop)
            assertTrue(decel > 8 && decel - air < cs.mu * cs.gravity * 1.02, car + " braking from " + n.brakeFrom() + " in " + n.brakeDist());
            assertTrue(n.brakeDist() < 30, car + ": braking from top under 30 blocks (CARS-PLAN)");
            assertTrue(n.climbTop() >= 3.9, car + " over the slab climb: top " + n.climbTop());
            all.put(car, n);
        }
        TrackLapTest.writeDump(t, Map.of());
        if (!RaceRig.real()) {
            System.out.println("proving: generic cars, reference not written");
            return;
        }
        StringBuilder sb = new StringBuilder("{\n  \"id\": \"proving\",\n  \"hash\": \"" + t.hash() + "\",\n");
        sb.append("  \"note\": \"t100/t201/quarter: s from a standing start at the line to the 100 and 201 block lines and the finish (402); ")
                .append("trap: b/s over the last 20; brakeFrom/brakeDist: blocks from that speed (25 or just under the car's top) to rest on the apron; lateralG / circle: skidpad radius 25 ")
                .append("(the most it holds, the circle's time at that speed); climbTop: the highest point reached on the slab climb\",\n  \"cars\": {\n");
        int i = 0;
        for (Map.Entry<String, Numbers> e : all.entrySet()) {
            Numbers n = e.getValue();
            sb.append(String.format(Locale.ROOT, "    \"%s\": {\"t100\": %.2f, \"t201\": %.2f, \"quarter\": %.2f, \"trap\": %.2f, \"brakeFrom\": %.2f, \"brakeDist\": %.2f, \"lateralG\": %.2f, \"circle\": %.2f, \"climbTop\": %.2f}%s%n",
                    e.getKey(), n.t100(), n.t201(), n.quarter(), n.trap(), n.brakeFrom(), n.brakeDist(), n.lateralG(), n.circle(), n.climbTop(), ++i < all.size() ? "," : ""));
        }
        sb.append("  }\n}\n");
        TrackLapTest.writeRef("proving.ref.json", sb.toString());
    }

    static Numbers measure(BuiltTrack t, String car) {
        CarSpec spec = RaceRig.spec(car);
        RaceRig.TrackWorld world = new RaceRig.TrackWorld(t);
        // --- drag strip: flat out down the centerline from the pole
        CarSim sim = new CarSim(spec, Surfaces.standard());
        var p = t.grid.get(0);
        CarState s = CarState.spawn(spec, new Vec3(p.x(), p.y(), p.z()), p.yaw(), spec.fuelCapacity);
        s.occupied = true;
        Gate g100 = line(t, "100"), g201 = line(t, "201"), trap = line(t, "trap"), fin = t.gates(GateKind.FINISH).get(0);
        double t100 = Double.NaN, t201 = Double.NaN, tTrap = Double.NaN, quarter = Double.NaN, time = 0;
        Vec3 prev = RaceRig.origin(spec, s);
        Gate start = t.gates.get(0);
        double cz = (start.z0() + start.z1()) / 2;
        for (int tick = 0; tick < 1200 && Double.isNaN(quarter); tick++) {
            Vec3 o = RaceRig.origin(spec, s), f = s.rotation().rotate(Vec3.FORWARD);
            CarInput in = RaceRig.pursue(spec, s, o, f, o.x + 30 * start.fx(), cz + (o.z - cz) * 0.5 + 30 * start.fz(), 1000);
            sim.tick(s, CarInput.of(1, 0, in.steer11(), false), world);
            time += RaceDriver.TICK;
            Vec3 n = RaceRig.origin(spec, s);
            double a;
            if ((a = g100.cross(prev.x, prev.y, prev.z, n.x, n.y, n.z)) >= 0) t100 = time - RaceDriver.TICK * (1 - a);
            if ((a = g201.cross(prev.x, prev.y, prev.z, n.x, n.y, n.z)) >= 0) t201 = time - RaceDriver.TICK * (1 - a);
            if ((a = trap.cross(prev.x, prev.y, prev.z, n.x, n.y, n.z)) >= 0) tTrap = time - RaceDriver.TICK * (1 - a);
            if ((a = fin.cross(prev.x, prev.y, prev.z, n.x, n.y, n.z)) >= 0) quarter = time - RaceDriver.TICK * (1 - a);
            prev = n;
        }
        double trapSpeed = (fin.s() - trap.s()) / (quarter - tTrap);
        // --- braking box: along z = 170.5 from x = 150, up to 25 b/s, full brake at the braking line (x = 350)
        sim = new CarSim(spec, Surfaces.standard());
        s = CarState.spawn(spec, new Vec3(150.5, 0, 170.5), -90, spec.fuelCapacity);
        s.occupied = true;
        double brakeAt = Double.NaN, stop = Double.NaN, from = Double.NaN;
        for (int tick = 0; tick < 1200; tick++) {
            Vec3 o = RaceRig.origin(spec, s), f = s.rotation().rotate(Vec3.FORWARD);
            boolean braking = !Double.isNaN(brakeAt);
            CarInput in = RaceRig.pursue(spec, s, o, f, o.x + 20, 170.5, braking ? 0 : Math.min(25, spec.topSpeed - 0.5));
            if (!braking && o.x >= 350) {
                brakeAt = o.x;
                from = s.speed();
            }
            sim.tick(s, braking || !Double.isNaN(brakeAt) ? CarInput.of(0, 1, in.steer11(), false) : in, world);
            if (!Double.isNaN(brakeAt) && s.speed() < 0.2) {
                stop = RaceRig.origin(spec, s).x - brakeAt;
                break;
            }
        }
        // --- skidpad: the most it holds on the radius-25 circle (the flat-road measurement on this circle's radius)
        double v25 = RaceRig.circleSpeed(spec, new GridWorld(Surfaces.ROAD), 25);
        double lateral = v25 * v25 / 25;
        double vCircle = Math.sqrt(lateral * 25);
        double circle = 2 * Math.PI * 25 / vCircle;
        // --- slab climb: along z = 75 from x = 440 over the climb at 8 b/s
        sim = new CarSim(spec, Surfaces.standard());
        s = CarState.spawn(spec, new Vec3(440.5, 0, 75), -90, spec.fuelCapacity);
        s.occupied = true;
        double top = 0;
        int blocked = 0;
        for (int tick = 0; tick < 400; tick++) {
            Vec3 o = RaceRig.origin(spec, s), f = s.rotation().rotate(Vec3.FORWARD);
            sim.tick(s, RaceRig.pursue(spec, s, o, f, o.x + 12, 75, 8), world);
            if (s.climbBlocked) blocked++;
            if (o.x > 470 && o.x < 500) top = Math.max(top, o.y - spec.originHeight);   // the ground under the rear axle
            if (o.x > 510) break;
        }
        assertEquals(0, blocked, car + ": climb-blocked on the slab climb");
        return new Numbers(t100, t201, quarter, trapSpeed, from, stop, lateral / spec.gravity, circle, top);
    }

    static Gate line(BuiltTrack t, String name) {
        List<Gate> l = t.gates(GateKind.LINE);
        for (Gate g : l) if (name.equals(g.name())) return g;
        throw new AssertionError("no line " + name);
    }
}
