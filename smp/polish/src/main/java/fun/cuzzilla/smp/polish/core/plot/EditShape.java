package fun.cuzzilla.smp.polish.core.plot;

import fun.cuzzilla.smp.polish.core.schem.BlockBox;

import java.util.List;

/** Directions and marked boxes: what "10 up", //expand, //contract, //shift, //move and //stack mean, without a world. */
public final class EditShape {
    /** One step in a direction. */
    public record Step(int x, int y, int z) {
        public Step back() { return new Step(-x, -y, -z); }
        public Step times(int n) { return new Step(x * n, y * n, z * n); }
    }

    private static final List<String> ROUND = List.of("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest");

    private EditShape() {}

    /** The way they look: up or down when they look steeply, else the nearest of north, east, south, west. */
    public static Step looking(float yaw, float pitch) {
        if (pitch < -67.5f) return new Step(0, 1, 0);
        if (pitch > 67.5f) return new Step(0, -1, 0);
        return switch (Math.floorMod(Math.round(yaw / 90f), 4)) {
            case 0 -> new Step(0, 0, 1);
            case 1 -> new Step(-1, 0, 0);
            case 2 -> new Step(0, 0, -1);
            default -> new Step(1, 0, 0);
        };
    }

    /** A direction word as {@link EditCommands} lets through; null = none given, the way they look. */
    public static Step direction(String word, float yaw, float pitch) {
        String w = word == null ? "me" : switch (word) {
            case "n" -> "north"; case "s" -> "south"; case "e" -> "east"; case "w" -> "west"; case "u" -> "up"; case "d" -> "down";
            case "ne" -> "northeast"; case "nw" -> "northwest"; case "se" -> "southeast"; case "sw" -> "southwest";
            case "f", "forward" -> "me"; case "b" -> "back"; case "l" -> "left"; case "r" -> "right";
            default -> word;
        };
        return switch (w) {
            case "me" -> looking(yaw, pitch);
            case "back" -> looking(yaw, pitch).back();
            case "left" -> looking(yaw - 90, 0);
            case "right" -> looking(yaw + 90, 0);
            case "up" -> new Step(0, 1, 0);
            case "down" -> new Step(0, -1, 0);
            default -> {
                int i = ROUND.indexOf(w);
                if (i < 0) throw new IllegalArgumentException("direction " + word);
                int x = i >= 1 && i <= 3 ? 1 : i >= 5 ? -1 : 0, z = i <= 1 || i == 7 ? -1 : i >= 3 && i <= 5 ? 1 : 0;
                yield new Step(x, 0, z);
            }
        };
    }

    /** Bigger by {@code n} that way (and by {@code back} the other way). */
    public static BlockBox expand(BlockBox b, Step d, int n, int back) {
        Step a = d.times(n), r = d.back().times(back);
        return new BlockBox(b.x1() + Math.min(0, Math.min(a.x, r.x)), b.y1() + Math.min(0, Math.min(a.y, r.y)), b.z1() + Math.min(0, Math.min(a.z, r.z)),
                b.x2() + Math.max(0, Math.max(a.x, r.x)), b.y2() + Math.max(0, Math.max(a.y, r.y)), b.z2() + Math.max(0, Math.max(a.z, r.z)));
    }

    /** Smaller: the side they come from moves {@code n} that way, the far side {@code back} towards it; null = nothing would be left. */
    public static BlockBox contract(BlockBox b, Step d, int n, int back) {
        Step a = d.times(n), r = d.back().times(back);
        int x1 = b.x1() + Math.max(0, a.x) + Math.max(0, r.x), x2 = b.x2() + Math.min(0, a.x) + Math.min(0, r.x);
        int y1 = b.y1() + Math.max(0, a.y) + Math.max(0, r.y), y2 = b.y2() + Math.min(0, a.y) + Math.min(0, r.y);
        int z1 = b.z1() + Math.max(0, a.z) + Math.max(0, r.z), z2 = b.z2() + Math.min(0, a.z) + Math.min(0, r.z);
        return x1 > x2 || y1 > y2 || z1 > z2 ? null : new BlockBox(x1, y1, z1, x2, y2, z2);
    }

    public static BlockBox shift(BlockBox b, Step by) {
        return new BlockBox(b.x1() + by.x, b.y1() + by.y, b.z1() + by.z, b.x2() + by.x, b.y2() + by.y, b.z2() + by.z);
    }

    /** How far one copy of //stack moves: the box's own size, that way. */
    public static Step stride(BlockBox b, Step d) {
        return new Step(d.x * (int) b.sizeX(), d.y * (int) b.sizeY(), d.z * (int) b.sizeZ());
    }

    /** The plot the whole box is in; null when it isn't in one. */
    public static PlotGrid.Cell plotOf(BlockBox b) {
        PlotGrid.Cell c = PlotGrid.at(b.x1(), b.z1());
        return c != null && c.box().contains(b) ? c : null;
    }
}
