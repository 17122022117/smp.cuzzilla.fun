package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Every car dropped nose down into trenches, one block wide and a little narrower than it is long, from many heights.
 * CarsTest drops them from three; whether those three hit a bad spot is luck (2026-12-27: 1 drop in 40 left the crocodile, the
 * cagouille or the truck up to 0.6 block inside a wall for a moment. A tyre that stuck out further than the body was in a
 * wall the solver hadn't gathered; when the body came near too it was deep at once, and shoved the car into the other wall).
 */
class RavineTest {
    private static final String[] CARS = {"thunderclap", "vandal", "diplomat", "diplomat_estate", "highwayman", "hippo",
            "cagouille", "prospector", "crocodile", "quad", "longhauler"};
    private static final int HEIGHTS = 60;

    /** The spec under test. */
    CarSpec spec(String id) { return Cars.spec(id); }

    private record Drop(String what, double sleptAt, double deepest, double thrown) {}

    private static Drop drop(CarSpec spec, int wide, double height, int roll) {
        double z0 = 1e9, z1 = -1e9;
        for (int b = 0; b < spec.body.length; b += 6) {
            z0 = Math.min(z0, spec.body[b + 2]);
            z1 = Math.max(z1, spec.body[b + 5]);
        }
        Rig r = new Rig(spec, CarsTest.trench(-20, 20, 10, 9 + wide, 12), new Vec3(0.5, 0, 0.5), 0);
        r.s.setRotation(Quat.axisAngle(Vec3.LEFT, Math.toRadians(80)).mul(Quat.axisAngle(Vec3.FORWARD, Math.toRadians(roll))));
        r.s.setPosition(new Vec3(0.5, height + (z1 - z0) / 2 + 0.5, 10 + wide / 2.0));
        r.s.occupied = r.s.running = false;
        double deepest = 0, slept = -1, thrown = 0;
        for (int t = 0; t < 240 && slept < 0; t++) {
            double y = r.s.py;
            r.sim.tick(r.s, CarInput.NONE, r.world);
            if (t >= 40) deepest = Math.max(deepest, r.penetration());
            if (t >= 120) thrown = Math.max(thrown, r.s.py - y);
            if (r.s.asleep) slept = (t + 1) / 20.0;
        }
        return new Drop(String.format("%s from %.2f into %d wide, roll %d", spec.id, height, wide, roll), slept, deepest, thrown);
    }

    @Test
    void nobodyIsDeepInAWallOrThrownOutOfARavine() {
        List<String> bad = new ArrayList<>();
        int awake = 0, all = 0;
        for (String id : CARS) {
            CarSpec spec = spec(id);
            double z0 = 1e9, z1 = -1e9;
            for (int b = 0; b < spec.body.length; b += 6) {
                z0 = Math.min(z0, spec.body[b + 2]);
                z1 = Math.max(z1, spec.body[b + 5]);
            }
            int wedge = Math.max(1, (int) Math.floor(z1 - z0 - 0.3));
            for (int wide : wedge == 1 ? new int[]{1} : new int[]{1, wedge}) {
                for (int roll : new int[]{0, 90}) {
                    List<Drop> drops = IntStream.range(0, HEIGHTS).parallel()
                            .mapToObj(k -> drop(spec, wide, 3 + 27.0 * k / HEIGHTS, roll)).toList();
                    for (Drop d : drops) {
                        all++;
                        if (d.sleptAt < 0) awake++;
                        if (d.deepest > 0.05) bad.add(String.format("%s: %.3f inside a block", d.what, d.deepest));
                        if (d.thrown > 0.08) bad.add(String.format("%s: up %.3f in a tick, 6 s after the drop", d.what, d.thrown));
                    }
                }
            }
        }
        System.out.printf("  %d drops, %d wrong, %d still awake after 12 s%n", all, bad.size(), awake);
        // left (2026-12-27, 2 here, 29 before): cars rocking on their wheels, not on the walls. A foot on the trench's very
        // edge drops off it and creeps back on, and the spring pushes the car each time
        assertTrue(awake <= 3, awake + " of " + all + " never sleep");
        assertTrue(bad.isEmpty(), bad.size() + " of " + all + ":\n" + String.join("\n", bad));
    }

    /** The truck on its side into a gap two wide, from 21 to 36 blocks: jammed at 45° it rested 0.011 deep, two of its wheels on the ground on either side, and counted as standing. (With someone in it, it may keep walking along the gap at a few cm/s: it counts once they are out.) */
    @Test
    void aTruckJammedAcrossAGapRestsOnItsRimAndMayBeRighted() {
        CarSpec spec = Cars.spec("longhauler");
        int jammed = 0;
        for (double h = 21; h <= 36; h += 0.25) {
            Rig r = new Rig(spec, CarsTest.trench(0, 1, -20, 20, 8), new Vec3(1.0, 0, 0.5), 0);
            r.s.setRotation(Quat.axisAngle(Vec3.FORWARD, Math.toRadians(90)));
            r.s.setPosition(new Vec3(1.0, h, 0.5));
            r.s.occupied = false;
            r.s.running = false;
            for (int t = 0; t < 240 && !r.s.asleep; t++) r.run(1, CarInput.NONE);
            String what = "from " + h + ", up " + r.up();
            assertTrue(r.s.asleep && r.penetration() <= 0.01, what + ": asleep " + r.s.asleep + ", " + r.penetration() + " deep");
            if (r.up() >= 0.8) continue;
            jammed++;
            assertTrue(r.s.offItsWheels(), what + ": jammed, off its wheels");
        }
        assertTrue(jammed > 10, "it jams: " + jammed);
    }
}
