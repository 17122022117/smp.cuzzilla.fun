package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack.Kind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What stands beside a track ({@code scenery:}): it may look like anything, but no car can ever touch it. */
class SceneryTest {
    static final String WIDE = "ground: {block: grass_block, fill: stone, margin: 50, hull: true}\n";
    static final BuiltTrack bare = track("");

    static BuiltTrack track(String items) {
        return TrackBuildTest.build(TrackBuildTest.box("scenic", 200, 100, 30, WIDE + (items.isEmpty() ? "" : "scenery:\n" + items)), "scenic.yml");
    }

    static String error(String item) {
        return assertThrows(IllegalArgumentException.class, () -> track("  - " + item + "\n"), item).getMessage();
    }

    /** The blocks a build has that the bare track doesn't (cell → block, the last one placed). */
    static Map<List<Integer>, String> added(BuiltTrack t) {
        Map<List<Integer>, String> was = new HashMap<>(), is = new HashMap<>();
        bare.forEachBlock((x, y, z, id) -> was.put(List.of(x, y, z), id));
        t.forEachBlock((x, y, z, id) -> is.put(List.of(x, y, z), id));
        is.entrySet().removeIf(e -> e.getValue().equals(was.get(e.getKey())));
        assertFalse(is.isEmpty(), "it built something");
        return is;
    }

    /** The promise of the class: the track is the same track, and over it nothing hangs lower than CLEAR. */
    static void outOfReach(BuiltTrack t) {
        assertEquals(bare.gates, t.gates);
        assertEquals(bare.grid, t.grid);
        assertEquals(bare.resets, t.resets);
        for (var e : added(t).entrySet()) {
            int x = e.getKey().get(0), y = e.getKey().get(1), z = e.getKey().get(2);
            Kind k = t.kind(x, z);
            assertEquals(bare.kind(x, z), k, "the cell map is untouched");
            if (!k.allowed()) continue;
            double road = t.surfaceY(x + 0.5, z + 0.5);
            assertEquals(bare.surfaceY(x + 0.5, z + 0.5), road, 0);
            if (y >= Math.ceil(road)) assertTrue(y >= Math.ceil(road) + Scenery.CLEAR - 1, e + " hangs " + (y - road) + " over the road");
            else {
                assertEquals(Math.ceil(road) - 1, y, 0, "only the top of the road is painted: " + e);
                assertEquals(Surfaces.ROAD, CarBlocks.surface(e.getValue()), "paint is road to a car: " + e);
            }
        }
    }

    private static long count(BuiltTrack t, String block) { return added(t).values().stream().filter(b -> b.startsWith(block)).count(); }

    static final String EVERYTHING = """
              - {type: tower, x: 100, z: 80, look: spire, height: 40, radius: 6}
              - {type: water, side: right, start: 12, wobble: 10}
              - {type: terrain, height: 20, ramp: 20, scale: 40}
              - {type: tunnel, from: 330, to: 400, cover: 8}
              - {type: stand, from: 10, to: 60, side: left}
              - {type: sign, at: 90, text: "SMP.CUZZILLA.FUN"}
              - {type: arch, at: 120, look: steel}
              - {type: lamps, every: 20}
              - {type: edge}
              - {type: dashes, from: 700, to: 60, lanes: 3}
              - {type: strip, from: 700, to: 60, in: 1}
              - {type: zebra, at: 40}
              - {type: overpass, at: 150, reach: 12}
              - {type: shops, from: 200, to: 300, side: left, start: 8, text: "FUEL TEA"}
              - {type: wall, from: 200, to: 300, side: right}
              - {type: flags, from: 310, to: 380}
              - {type: rocks, every: 14}
              - {type: trees, every: 8}
            """;

    @Test
    void everythingAtOnceStaysOutOfReachAndIsTheSameEveryTime() {
        BuiltTrack t = track(EVERYTHING);
        outOfReach(t);
        assertEquals(t.hash(), track(EVERYTHING).hash(), "the same file, the same blocks");
        assertNotEquals(t.hash(), track(EVERYTHING.replace("{type: trees, every: 8}", "{type: trees, every: 8, seed: 2}")).hash());
        int[] a = bare.bounds(), b = t.bounds();
        assertArrayEquals(new int[]{a[0], a[2], a[3], a[5]}, new int[]{b[0], b[2], b[3], b[5]}, "never wider than the track's own box");
    }

    @Test
    void hillsFallToTheRoadAndTerracesHaveBands() {
        for (String look : new String[]{"grass", "rock", "mesa"}) {
            BuiltTrack t = track("  - {type: terrain, look: " + look + ", height: 30, start: 6, ramp: 15, scale: 30, steps: " + (look.equals("mesa") ? 6 : 0) + "}\n");
            outOfReach(t);
            assertTrue(t.bounds()[4] > 12, look + " rises: " + t.bounds()[4]);
        }
        assertTrue(count(track("  - {type: terrain, look: mesa, height: 30, start: 2, ramp: 10, scale: 30, steps: 6}\n"), "white_terracotta") > 0);
        assertEquals("white_terracotta", Scenery.strata(3, 0));
        assertEquals(Scenery.strata(5, 0), Scenery.strata(-8, 0), "bands repeat, below zero too");
    }

    @Test
    void waterLiesInTheGroundAndKeepsToItsRect() {
        BuiltTrack t = track("  - {type: water, rect: [40, 60, 160, 110], start: 6, shore: 2}\n");
        outOfReach(t);
        for (var e : added(t).entrySet()) {
            if (e.getValue().equals("water")) assertTrue(e.getKey().get(0) >= 40 && e.getKey().get(0) <= 160 && e.getKey().get(2) >= 60 && e.getKey().get(2) <= 110);
            assertTrue(e.getKey().get(1) < 0, "nothing above the ground: " + e);
        }
        assertTrue(count(t, "water") > 1000);
    }

    @Test
    void aCityHasTallBuildingsWithLitWindowsAndNoneNearerThanItsStart() {
        BuiltTrack t = track("  - {type: city, start: 4, lot: 16, street: 4, min: 20, max: 60, lit: 0.5, x: 100, z: 80, spread: 200}\n");
        outOfReach(t);
        assertTrue(t.bounds()[4] > 30);
        assertTrue(count(t, "ochre_froglight") + count(t, "sea_lantern") > 50, "lit windows");
        for (List<Integer> c : added(t).keySet())
            for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++)
                if (Math.hypot(dx, dz) <= 3) assertFalse(t.kind(c.get(0) + dx, c.get(2) + dz).allowed(), "a building at " + c + " stands against the road");
    }

    /** 12-27: at the night track's hairpin a lamp post stood right in front of the "3". */
    @Test
    void noLampPostStandsInFrontOfABrakingBoard() {
        for (int every : new int[]{9, 10, 13}) {
            BuiltTrack t = TrackBuildTest.build(TrackBuildTest.box("tight", 200, 120, 14, WIDE + "scenery:\n  - {type: lamps, every: " + every + ", height: 7, post: dark_prismarine}\n"), "tight.yml");
            assertTrue(t.boards.size() >= 6, "boards: " + t.boards.size());
            Set<List<Integer>> posts = new HashSet<>();
            for (var e : added(t).entrySet()) if (e.getValue().equals("dark_prismarine") && t.kind(e.getKey().get(0), e.getKey().get(2)) == Kind.GROUND) posts.add(List.of(e.getKey().get(0), e.getKey().get(2)));
            assertTrue(posts.size() > 20, "lamps still stand: " + posts.size());
            for (BuiltTrack.Board b : t.boards) for (List<Integer> p : posts) {
                double before = b.s() - t.distanceAlong(p.get(0) + 0.5, p.get(1) + 0.5);
                double far = Math.hypot(p.get(0) - b.cells()[0][0], p.get(1) - b.cells()[0][1]);      // across the road it's more than 20
                assertFalse(before > 1 && before < 18 && far < 20, "every " + every + ": a post at " + p + " hides board " + b.number() + " at s=" + b.s());
            }
        }
    }

    @Test
    void aTunnelHasARoofAllTheWayWithAndWithoutAHill() {
        for (int cover : new int[]{0, 10}) {
            BuiltTrack t = track("  - {type: tunnel, from: 20, to: 80, height: 8, cover: " + cover + "}\n" + (cover > 0 ? "  - {type: terrain, height: 6}\n" : ""));
            outOfReach(t);
            for (BuiltTrack.Sample s : t.samples) {
                if (s.s() < 21 || s.s() > 79) continue;
                assertNotNull(t.blockAt((int) Math.floor(s.x()), (int) Math.ceil(s.y()) + 8, (int) Math.floor(s.z())), "the roof at " + s.s());
            }
            assertTrue(count(t, "sea_lantern") > 10, "lit");
        }
    }

    @Test
    void archesStandClearOfTheRoadOrAreRefused() {
        for (String look : new String[]{"mesa", "rock", "steel", "neon"})
            outOfReach(track("  - {type: arch, at: 60, look: " + look + ", rise: 22, foot: 12}\n"));
        assertTrue(error("{type: arch, at: 60, look: rock, rise: 9, foot: 4}").contains("blocks over the road at its edge"));
    }

    @Test
    void edgeLinesAndZebrasLieWhereTheFileSays() {
        // the box's first stretch runs straight along x; lat = blocks from the road's middle
        double half = bare.samples.get(0).width() / 2;
        BuiltTrack line = track("  - {type: strip, from: 30, to: 60, in: 2, width: 1, side: left}\n");
        outOfReach(line);
        for (var e : added(line).keySet()) {
            var at = bare.nearestSample(e.get(0) + 0.5, e.get(2) + 0.5);
            double left = (e.get(0) + 0.5 - at.x()) * at.hz() - (e.get(2) + 0.5 - at.z()) * at.hx();
            assertTrue(left > 0 && half - left >= 1.9 && half - left <= 3.1, e + " is " + (half - left) + " from the left edge");
            assertTrue(at.s() >= 29 && at.s() <= 61, e + " at " + at.s());
        }
        BuiltTrack zebra = track("  - {type: zebra, at: 30, length: 10, bar: 2, gap: 2, in: 1}\n");
        outOfReach(zebra);
        Set<Integer> rows = new HashSet<>();
        for (var e : added(zebra).keySet()) {
            var at = bare.nearestSample(e.get(0) + 0.5, e.get(2) + 0.5);
            assertTrue(at.s() >= 29 && at.s() <= 41, e + " at " + at.s());
            rows.add(e.get(2));
        }
        assertTrue(rows.size() >= 2 * half / 2 - 3 && rows.size() <= half + 3, "bars and gaps by turns: " + rows);
    }

    @Test
    void anOverpassCrossesTheWholeRoadOnPillarsBesideIt() {
        BuiltTrack t = track("  - {type: overpass, at: 60, height: 9, depth: 8, reach: 12}\n");
        outOfReach(t);
        var at = bare.samples.stream().min(java.util.Comparator.comparingDouble(q -> Math.abs(q.s() - 60))).orElseThrow();
        Set<List<Integer>> put = added(t).keySet();
        int road = (int) Math.ceil(bare.surfaceY(at.x(), at.z()));
        for (double lat = -at.width() / 2; lat <= at.width() / 2; lat++) {
            List<Integer> over = List.of((int) Math.floor(at.x() + lat * at.hz()), road - 1 + 9, (int) Math.floor(at.z() - lat * at.hx()));
            assertTrue(put.stream().anyMatch(c -> c.get(0).equals(over.get(0)) && c.get(2).equals(over.get(2)) && Math.abs(c.get(1) - over.get(1)) <= 1), "a gap in the deck at " + lat);
        }
        assertTrue(put.stream().anyMatch(c -> c.get(1) <= road + 1 && !bare.kind(c.get(0), c.get(2)).allowed()), "pillars reach the ground");
    }

    @Test
    void shopsShowTheirNamesToTheRoadOnBothSides() {
        for (String side : new String[]{"left", "right"}) {
            BuiltTrack t = track("  - {type: shops, from: 40, to: 61, side: " + side + ", start: 8, width: 21, gap: 0, text: \"TEA\"}\n");
            outOfReach(t);
            Map<List<Integer>, String> put = added(t);
            // the name's plate: the rows over the roof; read along the road, from the driver's side
            int low = put.entrySet().stream().filter(e -> e.getValue().equals("light_blue_concrete")).mapToInt(e -> e.getKey().get(1)).min().orElseThrow() - 1;
            var at = bare.samples.stream().min(java.util.Comparator.comparingDouble(q -> Math.abs(q.s() - 50))).orElseThrow();
            int way = (int) Math.signum(at.hx()) * (side.equals("left") ? 1 : -1);
            assertEquals(1, Math.abs(at.hx()), 1e-6, "the box's first stretch runs along x");
            List<Integer> xs = new ArrayList<>(put.entrySet().stream().filter(e -> e.getKey().get(1) == low + 6 + 6 && e.getValue().endsWith("_concrete")).map(e -> e.getKey().get(0)).distinct().sorted().toList());
            if (way < 0) java.util.Collections.reverse(xs);
            assertEquals(13, xs.size(), "three letters, two gaps and an edge each side: " + xs);
            StringBuilder top = new StringBuilder();
            for (int x : xs) top.append(put.entrySet().stream().anyMatch(e -> e.getKey().get(0) == x && e.getKey().get(1) == low + 6 + 6 && e.getValue().equals("white_concrete")) ? '#' : '.');
            assertEquals("." + TrackBuild.glyph('T')[0] + "." + TrackBuild.glyph('E')[0] + "." + TrackBuild.glyph('A')[0] + ".", top.toString(), side);
        }
        assertTrue(error("{type: shops, from: 1, to: 60, width: 12, text: \"TYRES\"}").contains("too long"));
    }

    @Test
    void aWallStandsWhereItIsPutAndASignCanHavePosts() {
        BuiltTrack wall = track("  - {type: wall, from: 40, to: 80, side: right, start: 5, height: 4}\n");
        outOfReach(wall);
        assertTrue(count(wall, "light_gray_concrete") >= 100, "35 blocks, 4 high");
        String sign = "  - {type: sign, at: 60, side: left, place: beside, look: plain, text: \"500\", height: 8";
        assertEquals(0, count(track(sign + "}\n"), "polished_blackstone"));
        assertEquals(16, count(track(sign + ", posts: 1}\n"), "polished_blackstone"), "two posts of eight");
    }

    @Test
    void anOverpassComesDownToTheGroundOnBothSides() {
        BuiltTrack t = track("  - {type: overpass, at: 60, height: 8, depth: 8, reach: 6}\n");
        outOfReach(t);
        assertTrue(count(t, "dirt") > 200, "a bank of earth");
        for (var e : added(t).entrySet()) if (e.getValue().equals("dirt")) assertFalse(bare.kind(e.getKey().get(0), e.getKey().get(2)).allowed(), "beside the road");
    }

    @Test
    void theWordmarkReadsFromTheRoadAndHasAPlainBack() {
        BuiltTrack over = track("  - {type: sign, at: 60, text: \"SMP.\", height: 9}\n"), beside = track("  - {type: sign, at: 60, side: right, place: beside, text: \"SMP.A\", look: plain}\n");
        outOfReach(over);
        outOfReach(beside);
        assertTrue(count(over, "verdant_froglight") > 20, "SMP. in the glow green");
        assertTrue(count(beside, "lime_concrete") > 20 && count(beside, "white_concrete") > 5, "the rest white");
        // heading +x: a driver sees +z on the right, so the S (first letter) is on the left = the smaller z
        int first = Integer.MAX_VALUE, last = Integer.MIN_VALUE, face = Integer.MAX_VALUE;
        for (var e : added(over).entrySet()) {
            if (!e.getValue().equals("verdant_froglight")) continue;
            face = Math.min(face, e.getKey().get(0));
        }
        List<Integer> dot = new ArrayList<>();
        for (var e : added(over).entrySet()) {
            if (!e.getValue().equals("verdant_froglight")) continue;
            assertEquals(face, e.getKey().get(0), "letters only on the face the drivers see");
            assertEquals("black_concrete", over.blockAt(face + 1, e.getKey().get(1), e.getKey().get(2)), "a plain back");
            first = Math.min(first, e.getKey().get(2));
            last = Math.max(last, e.getKey().get(2));
        }
        for (var e : added(over).entrySet()) if (e.getValue().equals("verdant_froglight") && e.getKey().get(2) >= last - 1) dot.add(e.getKey().get(1));
        assertEquals(1, dot.size(), "the full stop is the last letter on the right: " + dot);
    }

    @Test
    void everyKindOfTreeAndTowerStands() {
        for (String k : new String[]{"pine", "round", "dead", "cypress"}) {
            BuiltTrack t = track("  - {type: trees, kind: " + k + ", every: 8, min: 6, max: 9, share: 1}\n");
            outOfReach(t);
            assertTrue(t.bounds()[4] >= 6, k);
        }
        for (String k : new String[]{"lighthouse", "spire", "mast"}) {
            BuiltTrack t = track("  - {type: tower, look: " + k + ", x: 100, z: 80, height: 50}\n");
            outOfReach(t);
            assertTrue(t.bounds()[4] >= 49, k);
        }
        assertTrue(error("{type: tower, x: 100, z: 0}").contains("no free ground"));
        assertTrue(error("{type: tower, x: 3000, z: 0}").contains("no free ground"));
    }

    @Test
    void mistakesInTheFileAreNamed() {
        assertTrue(error("{type: volcano}").contains("'volcano' is not one of"));
        assertTrue(error("{type: trees, kind: palm}").contains("'palm' is not one of"));
        assertTrue(error("{type: trees, colour: red}").contains("colour"));
        assertTrue(error("{type: trees, every: 1}").contains("every"));
        assertTrue(error("{type: water, rect: [1, 2, 3]}").contains("[x0, z0, x1, z1]"));
        assertTrue(error("{type: water, rect: [5, 0, 1, 9]}").contains("x1 ≥ x0"));
        assertTrue(error("{type: rocks, from: 5}").contains("go together"));
        assertTrue(error("{type: stand, side: left}").contains("needs from and to"));
        assertTrue(error("{type: stand, from: 1, to: 9}").contains("needs a side"));
        assertTrue(error("{type: sign, at: 5, place: beside, text: HI}").contains("needs a side"));
        assertTrue(error("{type: sign, at: 5, text: \"a_b\"}").contains("no block letter"));
        assertTrue(error("{type: trees, side: up}").contains("left, right or both"));
        assertTrue(error("{type: edge, light: tnt}").contains("'tnt'"));
        for (String paint : new String[]{"dashes, from: 1, to: 9", "strip, from: 1, to: 9", "zebra, at: 5"})
            assertTrue(error("{type: " + paint + ", block: sand}").contains("road blocks"), paint);
        assertTrue(error("{type: overpass, at: 60, height: 4}").contains("height"));
    }

    @Test
    void theFilesOtherNewKeysAreChecked() {
        String box = TrackBuildTest.box("keys", 200, 100, 30, "format: grand\nabout: \"a line\"\ntime: 18000\nboard-radius: 40\nchevron-radius: 40\n");
        BuiltTrack t = TrackBuildTest.build(box, "keys.yml");
        assertEquals(TrackSpec.Format.GRAND, t.spec.format);
        assertEquals("a line", t.spec.about);
        assertEquals(18000, t.spec.time);
        assertFalse(t.boards.isEmpty(), "a radius-30 corner gets boards when the file asks for them");
        assertFalse(t.chevrons.isEmpty());
        assertTrue(bare.boards.isEmpty(), "and none by default");
        assertEquals(TrackSpec.Format.CLUB, bare.spec.format);
        assertEquals(-1, bare.spec.time);
        assertEquals("", bare.spec.about);
        for (String[] bad : new String[][]{{"format: grand", "format: huge"}, {"a line", "a line that is much too long for a track's card"}, {"time: 18000", "time: 24000"}})
            assertThrows(IllegalArgumentException.class, () -> TrackSpec.parse(box.replace(bad[0], bad[1]), "keys.yml"), bad[1]);
    }

    @Test
    void theBlocksCanBeReadInPartsAndLetGo() {
        BuiltTrack t = track("");
        int n = t.blockCount();
        List<String> whole = new ArrayList<>(), parts = new ArrayList<>();
        t.forEachBlock((x, y, z, id) -> whole.add(x + " " + y + " " + z + " " + id));
        for (int i = 0; i < n; i += 1000) t.blocks(i, Math.min(n, i + 1000), (x, y, z, id) -> parts.add(x + " " + y + " " + z + " " + t.palette().get(id)));
        assertEquals(whole, parts);
        int[] bounds = t.bounds();
        double y = t.surfaceY(100, 0.5);
        t.dropBlocks();
        assertEquals(n, t.blockCount());
        assertEquals(bare.hash(), t.hash());
        assertArrayEquals(bounds, t.bounds());
        assertEquals(y, t.surfaceY(100, 0.5));
    }
}
