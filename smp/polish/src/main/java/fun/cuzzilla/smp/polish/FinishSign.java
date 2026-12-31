package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.race.BuiltTrack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * The sign over a drift map's finish, for the maps that have none of their own: a beam from wall to wall with FINISH on it. Made of display
 * entities, not blocks: another block would be another layout, and the map's boards would start over. It is put up when somebody comes near
 * (the chunks are loaded then) and goes with them.
 */
final class FinishSign {
    /** Blocks before the line from which it stands: beyond what a client is sent, so nobody sees it appear. */
    static final double NEAR = 260;
    private static final double UP = 5, TALL = 3, THICK = 0.5, POST = 0.8, WIDEST = 30;

    private final Map<String, List<Display>> up = new HashMap<>();

    /** Somebody is {@code left} blocks before the finish of this copy. */
    void near(World w, RaceWorld.Track t, int copy, double left) {
        if (left > NEAR || own(t)) return;
        List<Display> had = up.get(t.id + "#" + copy);
        if (had != null && had.stream().allMatch(Display::isValid)) return;
        BuiltTrack.Gate g = t.built.gates(BuiltTrack.GateKind.FINISH).get(0);
        double cx = (g.x0() + g.x1()) / 2, cz = (g.z0() + g.z1()) / 2, y = t.built.surfaceY(cx, cz);
        // from the driver's left to their right, to just behind the walls
        double lx = g.fz(), lz = -g.fx(), left0 = wall(t.built, cx, cz, lx, lz), right0 = wall(t.built, cx, cz, -lx, -lz);
        BuiltTrack.Pose at = t.world(copy, new BuiltTrack.Pose(cx, y, cz, 0));
        Location l = new Location(w, at.x(), at.y(), at.z());
        if (!w.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) return;
        if (had != null) had.forEach(Display::remove);
        l.setYaw((float) Math.toDegrees(Math.atan2(g.fx(), -g.fz())));       // its face looks at who comes
        List<Display> made = new ArrayList<>();
        // seen from the front its own x runs from the driver's left to their right
        made.add(box(w, l, -left0, UP, left0 + right0, TALL, THICK, Material.GREEN_CONCRETE));
        made.add(box(w, l, -left0 - POST, 0, POST, UP + TALL, POST, Material.POLISHED_BLACKSTONE));
        made.add(box(w, l, right0, 0, POST, UP + TALL, POST, Material.POLISHED_BLACKSTONE));
        made.add(w.spawn(l, TextDisplay.class, e -> {
            common(e);
            e.text(Component.text("FINISH"));
            e.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            float s = 10;
            e.setTransformation(new Transformation(new Vector3f(0, (float) (UP + (TALL - 0.25 * s) / 2), (float) THICK / 2 + 0.03f), new AxisAngle4f(), new Vector3f(s, s, s), new AxisAngle4f()));
        }));
        up.put(t.id + "#" + copy, made);
    }

    /** Its layout has one (docs/RACING-PLAN.md § Track file, scenery). */
    private static boolean own(RaceWorld.Track t) {
        return t.built.spec.sign("FINISH");
    }

    private static double wall(BuiltTrack t, double x, double z, double dx, double dz) {
        double d = 1;
        while (d < WIDEST && t.allowed(x + dx * d, z + dz * d)) d += 0.5;
        return d + 1.5;
    }

    private static BlockDisplay box(World w, Location l, double x, double y, double wide, double tall, double thick, Material m) {
        return w.spawn(l, BlockDisplay.class, e -> {
            common(e);
            e.setBlock(m.createBlockData());
            e.setTransformation(new Transformation(new Vector3f((float) x, (float) y, (float) -thick / 2), new AxisAngle4f(),
                    new Vector3f((float) wide, (float) tall, (float) thick), new AxisAngle4f()));
        });
    }

    private static void common(Display e) {
        e.setPersistent(false);
        e.setBillboard(Display.Billboard.FIXED);
        e.setBrightness(new Display.Brightness(15, 15));
        e.setViewRange(8);                                  // (the client halves it with our default graphics)
    }

    void clear() {
        up.values().forEach(l -> l.forEach(Display::remove));
        up.clear();
    }

    /** For the tests: what stands. */
    Map<String, Integer> state() {
        Map<String, Integer> m = new HashMap<>();
        up.forEach((k, l) -> m.put(k, (int) l.stream().filter(Display::isValid).count()));
        return m;
    }
}
