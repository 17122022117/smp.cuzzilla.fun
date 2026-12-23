package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Gate;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.GateKind;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Kind;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Pose;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Sample;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The track file, the generator and the queries the timing code uses (docs/RACING-PLAN.md § Track file). */
class TrackBuildTest {
    static final String LOOP = """
            id: testloop
            name: "Test Loop"
            kind: circuit
            classes: [road, one-make]
            laps: 3
            surface: smooth_stone
            kerbs: 1
            runoff: {width: 8, block: gravel}
            barrier: {block: white_concrete, height: 2}
            start: {at: 60}
            sectors: [0.33, 0.66]
            checkpoints: 10
            grid: {slots: 6, spacing: 9, stagger: 4, pole: left}
            pit: {from: 0.85, to: 0.05, side: left, width: 6}
            centerline:
              - {x: 0, z: 0, w: 12}
              - {x: 100, z: 0}
              - {x: 160, z: 10}
              - {x: 170, z: 60}
              - {x: 140, z: 100, ro: [8, 5]}
              - {x: 40, z: 100, y: 3}
              - {x: -20, z: 80, ro: 8}
              - {x: -30, z: 30}
            """;

    static final String SPRINT = """
            id: testsprint
            name: "Test Sprint"
            kind: sprint
            classes: [offroad]
            surface: coarse_dirt
            elevation: blocks
            kerbs: 0
            runoff: {width: 5, block: grass_block}
            barrier: {block: hay_block, height: 1}
            sectors: [0.5]
            checkpoints: 6
            grid: {slots: 4, spacing: 9, stagger: 3}
            surfaces: [{from: 120, to: 160, block: gravel}]
            centerline:
              - {x: 0, z: 0, w: 9}
              - {x: 0, z: 40}
              - {x: 0, z: 140, y: 2}
              - {x: 0, z: 180}
              - {x: 50, z: 250}
              - {x: 50, z: 280}
              - {x: 50, z: 360, y: 0}
              - {x: 50, z: 400}
            """;

    static BuiltTrack build(String yaml, String file) { return TrackBuild.build(TrackSpec.parse(yaml, file)); }

    static final BuiltTrack loop = build(LOOP, "testloop.yml");
    static final BuiltTrack sprint = build(SPRINT, "testsprint.yml");

    // ------------------------------------------------------------------ determinism

    @Test
    void theSameFileGivesTheSameTrack() {
        BuiltTrack again = build(LOOP, "testloop.yml");
        assertEquals(loop.hash(), again.hash());
        assertEquals(loop.blockCount(), again.blockCount());
        assertEquals(loop.toJson(), again.toJson());
        assertNotEquals(loop.hash(), build(LOOP.replace("x: 160, z: 10", "x: 161, z: 10"), "testloop.yml").hash(), "one point moved: a new track");
        assertNotEquals(loop.hash(), build(LOOP.replace("checkpoints: 10", "checkpoints: 11"), "testloop.yml").hash(), "gates are in the hash");
        assertEquals(64, loop.hash().length());
    }

    // ------------------------------------------------------------------ the shape

    @Test
    void theLoopIsClosedAndItsSamplesAreEven() {
        assertTrue(loop.length > 500 && loop.length < 650, "length " + loop.length);
        List<Sample> s = loop.samples;
        assertEquals(0, s.get(0).s());
        for (int i = 1; i < s.size(); i++) {
            Sample a = s.get(i - 1), b = s.get(i);
            assertEquals(TrackBuild.STEP, Math.hypot(b.x() - a.x(), b.z() - a.z()), 0.05, "spacing at " + i);
            assertEquals(1, Math.hypot(b.hx(), b.hz()), 1e-9);
        }
        Sample last = s.get(s.size() - 1), first = s.get(0);
        assertEquals(TrackBuild.STEP, Math.hypot(first.x() - last.x(), first.z() - last.z()), 0.05, "closes on itself");
        // the loop turns right (clockwise seen from above): curvature (left +) negative on average
        double k = 0;
        for (Sample x : s) k += x.curvature() * TrackBuild.STEP;
        assertEquals(-2 * Math.PI, k, 0.3, "one turn to the right");
    }

    @Test
    void everyAllowedCellIsClosedInByBarriers() {
        for (BuiltTrack t : List.of(loop, sprint)) {
            int allowed = 0;
            for (int z = t.minZ; z < t.minZ + t.sizeZ; z++) {
                for (int x = t.minX; x < t.minX + t.sizeX; x++) {
                    if (!t.allowed(x, z)) continue;
                    allowed++;
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            Kind k = t.kind(x + dx, z + dz);
                            assertTrue(k.allowed() || k == Kind.BARRIER || k == Kind.PITWALL, t.spec.id + ": allowed cell " + x + "," + z + " touches " + k);
                        }
                    }
                }
            }
            assertTrue(allowed > 5000, t.spec.id + ": " + allowed + " allowed cells");
        }
    }

    @Test
    void roadKerbAndRunoffLieInOrderAcrossTheTrack() {
        // walking out from the centerline sideways: road, then kerb, then run-off (or pit), then the barrier
        for (int i = 0; i < loop.samples.size(); i += 37) {
            Sample s = loop.samples.get(i);
            for (int side = -1; side <= 1; side += 2) {
                int stage = 0;
                for (double o = 0; o < 40; o += 0.25) {
                    double x = s.x() + s.hz() * o * side, z = s.z() - s.hx() * o * side;
                    Kind k = loop.kind(x, z);
                    int st = switch (k) {
                        case ROAD -> 0;
                        case KERB -> 1;
                        case RUNOFF, PIT, PITWALL -> 2;
                        default -> 3;
                    };
                    if (k == Kind.ROAD && o > s.width() / 2 + 1) break;   // a cell of another stretch (corner insides)
                    assertTrue(st >= stage, "sample " + i + " side " + side + " at " + o + ": " + k + " after stage " + stage);
                    stage = st;
                    if (st == 3) break;
                }
                assertEquals(3, stage, "sample " + i + " reaches a barrier");
            }
        }
    }

    @Test
    void roadsAreRoadBlocksAndRunoffIsNot() {
        int[] road = new int[2], run = new int[2];
        for (int z = loop.minZ; z < loop.minZ + loop.sizeZ; z++) {
            for (int x = loop.minX; x < loop.minX + loop.sizeX; x++) {
                Kind k = loop.kind(x, z);
                if (!k.allowed()) continue;
                double y = loop.surfaceY(x, z);
                String top = loop.blockAt(x, (int) Math.ceil(y) - 1, z);
                assertNotNull(top, "a block under " + x + "," + z);
                int surf = CarBlocks.surface(top);
                if (k.onTrack() || k == Kind.PIT) {
                    assertEquals(Surfaces.ROAD, surf, top + " at " + x + "," + z);
                    road[y == Math.floor(y) ? 0 : 1]++;
                } else if (y == Math.floor(y)) {
                    assertEquals(Surfaces.GRAVEL, surf, "run-off " + top + " at " + x + "," + z);
                    run[0]++;
                } else {
                    run[1]++;                                      // slabs are road to a car (the half-height run-off: see the plan)
                }
            }
        }
        assertTrue(road[0] > 1000 && road[1] > 100, "level and slab road cells " + road[0] + "/" + road[1]);
        assertTrue(run[0] > 1000, "gravel cells " + run[0] + " (slab run-off " + run[1] + ")");
    }

    @Test
    void neighbouringCellsNeverStepMoreThanASlab() {
        for (int z = loop.minZ; z < loop.minZ + loop.sizeZ - 1; z++) {
            for (int x = loop.minX; x < loop.minX + loop.sizeX - 1; x++) {
                if (!loop.allowed(x, z)) continue;
                for (int[] d : new int[][]{{1, 0}, {0, 1}}) {
                    if (!loop.allowed(x + d[0], z + d[1])) continue;
                    assertTrue(Math.abs(loop.surfaceY(x, z) - loop.surfaceY(x + d[0], z + d[1])) <= 0.5, "step at " + x + "," + z);
                }
            }
        }
        // blocks: only full cubes, bottom slabs and carpets (shapes the cars' world adapter knows exactly)
        loop.forEachBlock((x, y, z, id) -> assertTrue(TrackSpec.fullCube(id) || id.endsWith("_slab") || id.endsWith("_concrete")
                || id.equals("polished_blackstone") || id.endsWith("_carpet"), id));
        double top = -1;
        for (Sample s : loop.samples) top = Math.max(top, s.y());
        assertEquals(3, top, 1e-3, "the crest");
    }

    @Test
    void theOffRoadSprintUsesWholeBlockStepsAndItsSurfaces() {
        assertFalse(sprint.spec.closed());
        boolean gravel = false, dirt = false;
        for (int z = sprint.minZ; z < sprint.minZ + sprint.sizeZ; z++) {
            for (int x = sprint.minX; x < sprint.minX + sprint.sizeX; x++) {
                if (sprint.kind(x, z) != Kind.ROAD) continue;
                double y = sprint.surfaceY(x, z);
                assertEquals(Math.floor(y), y, "whole blocks only");
                String top = sprint.blockAt(x, (int) y - 1, z);
                gravel |= top.equals("gravel");
                dirt |= top.equals("coarse_dirt");
            }
        }
        assertTrue(gravel && dirt, "both surfaces laid");
        assertEquals(sprint.spec.finishAt, Double.NaN);
        Gate fin = sprint.gates.get(sprint.gates.size() - 1);
        assertEquals(GateKind.FINISH, fin.kind());
        assertEquals(sprint.length, fin.s(), 1e-9);
        assertEquals(GateKind.START, sprint.gates.get(0).kind());
        assertTrue(sprint.distanceAlong(sprint.grid.get(0).x(), sprint.grid.get(0).z()) < 0, "the grid is behind the start");
        assertTrue(sprint.startLights.size() == 5);
    }

    // ------------------------------------------------------------------ gates

    @Test
    void gatesSpanTheWholeAllowedWidthAndEndBeyondTheBarriers() {
        for (BuiltTrack t : List.of(loop, sprint)) {
            int order = 0;
            for (Gate g : t.gates) {
                if (g.order() < 0) continue;
                assertEquals(order++, g.order(), "lap order");
                double mx = (g.x0() + g.x1()) / 2, mz = (g.z0() + g.z1()) / 2;
                assertEquals(Kind.ROAD, t.kind(mx, mz), t.spec.id + " gate " + g.order() + " centre on the road");
                assertFalse(t.allowed(g.x0(), g.z0()), t.spec.id + " gate " + g.order() + " right end beyond the barrier");
                assertFalse(t.allowed(g.x1(), g.z1()), t.spec.id + " gate " + g.order() + " left end beyond the barrier");
                // every allowed cell on the gate's line lies between its ends (walk 3 blocks past each end: none allowed there)
                double ux = (g.x1() - g.x0()) / g.width(), uz = (g.z1() - g.z0()) / g.width();
                for (double o = 0; o < 3; o += 0.25) {
                    assertFalse(t.allowed(g.x0() - ux * o, g.z0() - uz * o), "beyond the right end");
                    assertFalse(t.allowed(g.x1() + ux * o, g.z1() + uz * o), "beyond the left end");
                }
                Sample s = t.nearestSample(mx, mz);
                assertTrue(g.width() >= s.width() + 2 * t.spec.kerbs, "wider than road + kerbs");
                assertEquals(1, g.fx() * s.hx() + g.fz() * s.hz(), 1e-3, "forward is the direction of travel");
            }
            assertEquals(t.spec.sectors.size(), t.gates(GateKind.SECTOR).size());
            assertTrue(t.gates(GateKind.CHECKPOINT).size() >= t.spec.checkpoints - 2, "checkpoints " + t.gates(GateKind.CHECKPOINT).size());
        }
    }

    @Test
    void checkpointsAreDenserWhereTheTrackBends() {
        List<Gate> cps = loop.gates(GateKind.CHECKPOINT);
        double bendGap = 0, straightGap = 0;
        int nb = 0, ns = 0;
        for (int i = 1; i < cps.size(); i++) {
            double gap = cps.get(i).s() - cps.get(i - 1).s();
            double mid = (cps.get(i).s() + cps.get(i - 1).s()) / 2;
            double k = Math.abs(loop.nearestSample(sampleAt(loop, mid).x(), sampleAt(loop, mid).z()).curvature());
            if (k > 0.01) { bendGap += gap; nb++; } else { straightGap += gap; ns++; }
        }
        assertTrue(nb > 0 && ns > 0);
        assertTrue(bendGap / nb < straightGap / ns, "bends " + bendGap / nb + " vs straights " + straightGap / ns);
    }

    static Sample sampleAt(BuiltTrack t, double s) {
        return t.samples.get((int) Math.round(s / TrackBuild.STEP) % t.samples.size());
    }

    @Test
    void aGateCountsAForwardCrossingOnlyInsideItsSpanAndHeights() {
        Gate g = loop.gates.get(1);
        double cx = (g.x0() + g.x1()) / 2, cz = (g.z0() + g.z1()) / 2, y = loop.surfaceY(cx, cz);
        double ax = cx - g.fx() * 2, az = cz - g.fz() * 2, bx = cx + g.fx() * 6, bz = cz + g.fz() * 6;
        assertEquals(0.25, g.cross(ax, y, az, bx, y, bz), 1e-9, "2 of 8 blocks before the line");
        assertEquals(-1, g.cross(bx, y, bz, ax, y, az), "backward");
        assertEquals(0.75, g.crossBack(bx, y, bz, ax, y, az), 1e-9, "backward is wrong way");
        assertEquals(-1, g.crossBack(ax, y, az, bx, y, bz));
        assertEquals(-1, g.cross(ax, y + 20, az, bx, y + 20, bz), "far above the track");
        assertEquals(-1, g.cross(ax, y, az, cx - g.fx(), y, cz - g.fz()), "stops short");
        double ux = g.x1() - g.x0(), uz = g.z1() - g.z0();
        assertEquals(-1, g.cross(ax + ux * 1.2, y, az + uz * 1.2, bx + ux * 1.2, y, bz + uz * 1.2), "beside the gate");
    }

    // ------------------------------------------------------------------ queries

    @Test
    void theQueriesReadWhatWasBuilt() {
        Sample s = loop.samples.get(400);
        assertTrue(loop.onTrack(s.x(), s.z()));
        assertTrue(loop.allowed(s.x(), s.z()));
        double off = s.width() / 2 + loop.spec.kerbs + 3;                 // in the run-off on the right
        double rx = s.x() - s.hz() * off, rz = s.z() + s.hx() * off;
        assertFalse(loop.onTrack(rx, rz));
        assertTrue(loop.allowed(rx, rz));
        assertEquals(Kind.NONE, loop.kind(loop.minX - 5, loop.minZ - 5));
        assertFalse(loop.allowed(1e6, 1e6));
        assertTrue(Double.isNaN(loop.surfaceY(1e6, 1e6)));
        assertEquals(s.s(), loop.distanceAlong(s.x(), s.z()), 0.3);
        assertEquals(s.s(), loop.distanceAlong(rx, rz), 0.5, "beside the line: the same distance");
        // monotone around the lap, wrapping at the line
        double prev = -1;
        int wraps = 0;
        for (int i = 0; i < loop.samples.size(); i += 5) {
            Sample q = loop.samples.get(i);
            double d = loop.distanceAlong(q.x(), q.z());
            assertTrue(d >= 0 && d < loop.length);
            if (d < prev) wraps++;
            prev = d;
        }
        assertEquals(0, wraps);
        Sample far = loop.nearestSample(loop.minX - 100, loop.minZ - 100);   // off the map: the nearest of all
        assertNotNull(far);
        double d = loop.distanceAlong(loop.minX - 100.0, loop.minZ - 100.0);
        assertTrue(d >= 0 && d < loop.length);
        int[] b = loop.bounds();
        assertTrue(b[0] < b[3] && b[1] < b[4] && b[2] < b[5]);
        assertNull(loop.blockAt(0, 100, 0));
    }

    // ------------------------------------------------------------------ poses

    @Test
    void gridSlotsStandOnTheRoadApartAndBehindTheLine() {
        for (BuiltTrack t : List.of(loop, sprint)) {
            assertEquals(t.spec.grid.slots(), t.grid.size());
            for (int i = 0; i < t.grid.size(); i++) {
                Pose p = t.grid.get(i);
                assertEquals(Kind.ROAD, t.kind(p.x(), p.z()), t.spec.id + " slot " + i);
                assertEquals(t.surfaceY(p.x(), p.z()), p.y());
                double d = t.distanceAlong(p.x(), p.z());
                double back = t.spec.closed() ? t.length - d : -d;
                assertTrue(back >= 7.5, t.spec.id + " slot " + i + " " + back + " behind the line");
                for (int j = 0; j < i; j++) {
                    Pose q = t.grid.get(j);
                    Sample s = t.nearestSample(p.x(), p.z());
                    double along = Math.abs((p.x() - q.x()) * s.hx() + (p.z() - q.z()) * s.hz());
                    double side = Math.abs((p.x() - q.x()) * s.hz() - (p.z() - q.z()) * s.hx());
                    assertTrue(side >= 3 || along >= t.spec.grid.spacing() - 0.5, t.spec.id + " slots " + j + "/" + i + " overlap");
                }
                assertEquals(0, angle(p.yaw(), t.nearestSample(p.x(), p.z()).yaw()), 3, "faces forward");
            }
            Pose pole = t.grid.get(0), second = t.grid.get(1);
            assertTrue(t.distanceAlong(pole.x(), pole.z()) != t.distanceAlong(second.x(), second.z()), "staggered");
        }
    }

    @Test
    void resetPosesSitJustPastTheirGatesFacingTheWayOfTravel() {
        int slid = 0;
        for (BuiltTrack t : List.of(loop, sprint)) {
            List<Gate> lap = new ArrayList<>();
            for (Gate g : t.gates) if (g.order() >= 0 && g.kind() != GateKind.FINISH) lap.add(g);
            assertEquals(lap.size(), t.resets.size());
            for (int i = 0; i < lap.size(); i++) {
                Pose p = t.resets.get(i);
                Gate g = lap.get(i);
                assertTrue(t.onTrack(p.x(), p.z()), "reset " + i + " on the road");
                double fwd = (p.x() - (g.x0() + g.x1()) / 2) * g.fx() + (p.z() - (g.z0() + g.z1()) / 2) * g.fz();
                assertTrue(fwd > TrackBuild.RESET_AFTER - 0.6 && fwd < TrackBuild.RESET_AFTER + TrackBuild.RESET_SLIDE + 0.6,
                        "reset " + i + " past its gate: " + fwd);
                assertTrue(level(t, p.x(), p.z(), p.yaw(), p.y()), "reset " + i + " on level road");
                if (fwd > TrackBuild.RESET_AFTER + 0.6) {
                    slid++;
                    double back = Math.toRadians(p.yaw());
                    assertFalse(level(t, p.x() + Math.sin(back), p.z() - Math.cos(back), p.yaw(), p.y()),
                            "reset " + i + " slid no further than the first level spot");
                }
                double yawGate = Math.toDegrees(Math.atan2(-g.fx(), g.fz()));
                if (fwd < TrackBuild.RESET_AFTER + 0.6) assertEquals(0, angle(p.yaw(), yawGate), 12, "reset " + i + " faces the way of travel");
                assertEquals(0, angle(p.yaw(), t.nearestSample(p.x(), p.z()).yaw()), 3);
            }
        }
        assertTrue(slid > 0, "the test tracks have a reset that had to slide off a slope or a step");
    }

    /** Every allowed cell around a car at this pose is at its height (mirrors TrackBuild.level, from the queries). */
    static boolean level(BuiltTrack t, double x, double z, double yaw, double y) {
        double r = Math.toRadians(yaw), fx = -Math.sin(r), fz = Math.cos(r), side = TrackBuild.CAR_HALF_WIDTH + TrackBuild.LEVEL_AROUND;
        for (double f = -TrackBuild.LEVEL_AROUND; f <= TrackBuild.CAR_FRONT + TrackBuild.LEVEL_AROUND + 1e-9; f += 0.5) {
            for (double l = -side; l <= side + 1e-9; l += 0.5) {
                double px = x + fx * f + fz * l, pz = z + fz * f - fx * l;
                if (t.allowed(px, pz) && Math.abs(t.surfaceY(px, pz) - y) > 1e-6) return false;
            }
        }
        return true;
    }

    @Test
    void gridSlotsAndResetsNeedLevelRoad() {
        for (Pose p : loop.grid) assertTrue(level(loop, p.x(), p.z(), p.yaw(), p.y()), "grid slot on level road");
        for (Pose p : sprint.grid) assertTrue(level(sprint, p.x(), p.z(), p.yaw(), p.y()), "grid slot on level road");
        rejects(LOOP.replace("start: {at: 60}", "start: {at: 12}"), "testloop.yml", "keep the grid on level road");
        StringBuilder stairs = new StringBuilder(SPRINT.substring(0, SPRINT.indexOf("centerline:")) + "centerline:\n");
        stairs.append("  - {x: 0, z: 0, w: 9}\n  - {x: 0, z: 60}\n");
        for (int k = 1; k <= 20; k++) stairs.append("  - {x: 0, z: ").append(60 + 8 * k).append(", y: ").append(k).append("}\n");
        stairs.append("  - {x: 0, z: 260}\n  - {x: 0, z: 300}\n");
        rejects(stairs.toString(), "testsprint.yml", "no level spot for the reset");
    }

    static double angle(double a, double b) {
        double d = ((a - b) % 360 + 540) % 360 - 180;
        return Math.abs(d);
    }

    @Test
    void thePitLaneRunsBesideTheTrackBehindAWall() {
        assertNotNull(loop.pit);
        assertTrue(loop.pit.left());
        assertTrue(loop.pit.line().size() > 100, "pit line " + loop.pit.line().size());
        int pit = 0, wall = 0;
        for (double[] p : loop.pit.line()) if (loop.kind(p[0], p[1]) == Kind.PIT) pit++;
        for (int z = loop.minZ; z < loop.minZ + loop.sizeZ; z++) for (int x = loop.minX; x < loop.minX + loop.sizeX; x++) if (loop.kind(x, z) == Kind.PITWALL) wall++;
        assertTrue(pit > loop.pit.line().size() * 0.95, "the pit line runs in the pit lane: " + pit);
        assertTrue(wall > 50, "a pit wall: " + wall);
        String json = loop.toJson();
        assertTrue(json.startsWith("{\"id\":\"testloop\"") && json.contains("\"pit\":{") && json.endsWith("]}"));
        assertTrue(sprint.toJson().contains("\"pit\":null"));
    }

    // ------------------------------------------------------------------ proving ground pieces

    @Test
    void padsRingsMarkersAndLines() {
        String yaml = """
                id: testpg
                name: Test Proving
                kind: proving
                classes: [one-make, road, sport, offroad, heavy]
                surface: polished_andesite
                runoff: {width: 4}
                lines: [{name: "100", at: 120}, {name: trap, at: 200}]
                markers: [{name: slalom, from: 60, to: 140, every: 16, offset: 2}]
                pads: [{name: skidpad, rect: [-80, 20, -20, 80], block: smooth_stone}]
                rings: [{name: circle, x: -50, z: 50, r: 20, w: 1, block: yellow_concrete}]
                centerline:
                  - {x: 0, z: 0, w: 14}
                  - {x: 0, z: 300}
                """;
        BuiltTrack t = build(yaml, "testpg.yml");
        assertEquals(2, t.gates(GateKind.LINE).size());
        assertEquals("100", t.gates(GateKind.LINE).get(0).name());
        assertEquals(-1, t.gates(GateKind.LINE).get(0).order());
        assertEquals(6, t.markers.size());
        assertTrue(t.startLights.isEmpty(), "no gantry on a proving ground by default");
        assertEquals(Kind.ROAD, t.kind(-50, 30));
        assertEquals("yellow_concrete", t.blockAt(-50, -1, 69), "the painted circle");
        assertEquals("smooth_stone", t.blockAt(-50, -1, 50), "the pad");
        assertTrue(t.allowed(-79, 79) && !t.allowed(-81, 50));
        for (BuiltTrack.Marker m : t.markers) assertEquals("orange_carpet", t.blockAt(m.x(), 0, m.z()));
    }

    // ------------------------------------------------------------------ bad files

    static void rejects(String yaml, String file, String... words) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> TrackBuild.build(TrackSpec.parse(yaml, file)), String.join(" ", words));
        for (String w : words) assertTrue(e.getMessage().contains(w), "'" + e.getMessage() + "' should say '" + w + "'");
        assertTrue(e.getMessage().startsWith(file), e.getMessage());
    }

    @Test
    void badFilesAreRefusedWithAClearReason() {
        String f = "testloop.yml";
        rejects("just text", f, "map");
        rejects("id: [", f, "not valid YAML");
        rejects(LOOP.replace("id: testloop", "id: other"), f, "must match the file name");
        rejects(LOOP.replace("id: testloop", "id: Bad-Id"), f, "a-z");
        rejects(LOOP + "speed: 3\n", f, "unknown key 'speed'");
        rejects(LOOP.replace("kind: circuit", "kind: oval"), f, "circuit, sprint or proving");
        rejects(LOOP.replace("classes: [road, one-make]", "classes: [rocket]"), f, "rocket");
        rejects(LOOP.replace("classes: [road, one-make]", "classes: []"), f, "at least one class");
        rejects(LOOP.replace("surface: smooth_stone", "surface: gravel"), f, "road blocks");
        rejects(LOOP.replace("surface: smooth_stone", "surface: gray_concrete"), f, "no slab");
        rejects(LOOP.replace("y: 3", "y: 40"), f, "too steep");
        rejects(LOOP.replace("{x: 0, z: 0, w: 12}", "{x: 0, z: 0, w: 120}"), f, "w", "3 to 40");
        rejects(LOOP.replace("{x: 0, z: 0, w: 12}", "{x: 0, z: 0}"), f, "centerline[0].w", "missing");
        rejects(LOOP.replace("{x: 0, z: 0, w: 12}", "{x: zero, z: 0, w: 12}"), f, "must be a number");
        rejects(LOOP.replace("{x: 0, z: 0, w: 12}", "{x: 0, z: 0, w: 12, ro: [1]}"), f, "[left, right]");
        rejects(LOOP.replace("{x: 0, z: 0, w: 12}", "{x: 0, z: 0, w: 12, ro: [1, 99]}"), f, "0 to 60");
        rejects(LOOP.replace("{x: 0, z: 0, w: 12}", "{x: 0, z: 0, w: 12, bank: 5}"), f, "banking");
        rejects(LOOP.replace("{x: 100, z: 0}", "{x: 0.5, z: 0.5}"), f, "closer than 2 blocks");
        rejects(LOOP.replace("sectors: [0.33, 0.66]", "sectors: [0.66, 0.33]"), f, "increasing");
        rejects(LOOP.replace("laps: 3", "laps: 0"), f, "laps", "1 to 50");
        rejects(LOOP.replace("laps: 3", "laps: two"), f, "whole number");
        rejects(LOOP.replace("elevation: slabs", "").replace("kind: circuit", "kind: circuit\nelevation: blocks"), f, "offroad class");
        rejects(LOOP.replace("kind: circuit", "kind: circuit\nelevation: ramps"), f, "slabs or blocks");
        rejects(LOOP.replace("pole: left", "pole: middle"), f, "left or right");
        rejects(LOOP.replace("side: left", "side: up"), f, "left or right");
        rejects(LOOP.replace("from: 0.85, to: 0.05", "from: 0.85, to: 0.9"), f, "at least 80 blocks");
        rejects(LOOP.replace("barrier: {block: white_concrete", "barrier: {block: oak_fence"), f, "full block");
        rejects(LOOP.replace("start: {at: 60}", "start: {at: 9000}"), f, "past the end");
        rejects(LOOP + "finish: {at: 100}\n", f, "finishes on its start line");
        rejects(LOOP + "limits: {off-track: one-wheel}\n", f, "all-wheels");
        rejects(LOOP + "gantry: maybe\n", f, "true or false");
        rejects(LOOP + "surfaces: [{from: 10, to: 5, block: smooth_stone}]\n", f, "after from");
        rejects(LOOP + "surfaces: [{from: 10, to: 50, block: grass_block}]\n", f, "can't be a road surface");
        rejects(LOOP + "markers: [{name: m, from: 10, to: 50, every: 10, block: stone}]\n", f, "carpets");
        rejects(LOOP + "pads: [{name: p, rect: [0, 0, 1]}]\n", f, "x0, z0, x1, z1");
        rejects(LOOP + "pads: [{name: p, rect: [0, 0, 1, 1], y: 0.3}]\n", f, "half block");
        rejects(LOOP.replace("name: \"Test Loop\"", "name: [x]"), f, "must be text");
        rejects(LOOP.replace("centerline:", "centerline: 5\nold:"), f, "must be a list");
        rejects(LOOP.replace("runoff: {width: 8, block: gravel}", "runoff: 8"), f, "must be a map");
        // geometry the generator refuses
        rejects("""
                id: tiny
                name: Tiny
                kind: circuit
                classes: [road]
                surface: smooth_stone
                centerline: [{x: 0, z: 0, w: 6}, {x: 6, z: 0}, {x: 6, z: 6}, {x: 0, z: 6}]
                """, "tiny.yml", "only", "blocks long");
        rejects("""
                id: spiral
                name: Spiral
                kind: sprint
                classes: [road]
                surface: smooth_stone
                runoff: {width: 10}
                centerline: [{x: 0, z: 0, w: 12}, {x: 200, z: 0}, {x: 200, z: 100}, {x: 0, z: 100}, {x: 0, z: 30}, {x: 150, z: 30}, {x: 150, z: 60}]
                """, "spiral.yml", "overlaps itself");
        // a real hairpin is fine: the insides' run-off meet in one gravel bed
        assertDoesNotThrow(() -> build("""
                id: hairpin
                name: Hairpin
                kind: circuit
                classes: [road]
                surface: smooth_stone
                runoff: {width: 10}
                centerline: [{x: 0, z: 0, w: 12}, {x: 200, z: 0}, {x: 200, z: 30}, {x: 0, z: 30}]
                """, "hairpin.yml"));
        rejects(SPRINT + "finish: {at: 415}\n", "testsprint.yml", "20 blocks to stop");
        rejects(SPRINT + "finish: {at: 40}\n", "testsprint.yml", "50 blocks after the start");
        rejects(SPRINT.replace("kind: sprint", "kind: sprint\nlaps: 2"), "testsprint.yml", "only a circuit has laps");
        rejects(SPRINT + "pit: {from: 0.1, to: 0.3}\n", "testsprint.yml", "only a circuit has a pit");
        rejects(SPRINT.replace("{x: 0, z: 140, y: 2}", "{x: 0, z: 140, y: 30}"), "testsprint.yml", "too steep");
        rejects(SPRINT.replace("{x: 50, z: 250}", "{x: 50, z: 250, y: 4}"), "testsprint.yml", "doesn't run along x or z");
        rejects(SPRINT + "start: {at: 2}\n", "testsprint.yml", "off the end");
        rejects(SPRINT + "markers: [{name: m, from: 100, to: 120, every: 10, offset: 15}]\n", "testsprint.yml", "not on a level road");
    }
}
