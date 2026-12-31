package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.brawl.Arenas.Point;
import fun.cuzzilla.smp.polish.core.brawl.Towers;
import fun.cuzzilla.smp.polish.core.brawl.Towers.Side;
import fun.cuzzilla.smp.polish.core.brawl.Towers.Tower;
import fun.cuzzilla.smp.polish.core.brawl.Towers.Want;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.type.Piston;
import org.bukkit.block.data.type.PistonHead;
import org.bukkit.block.data.type.TechnicalPiston;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Tower Control's moving parts ({@link Towers} says what they do). The map's own pistons do the moving, so steps lift whoever
 * stands on them; the redstone between them is gone, this class switches them with a redstone block for a moment and sets
 * every block right afterwards, whatever got in a piston's way.
 */
final class BrawlTowers implements Listener {
    /** Ticks from the plate until the steps move (measured 0.3 s), and until everything has to be in place. */
    private static final int STEPS_AT = 6, SETTLED = 14;

    private final SmpPolish plugin;
    private final Towers towers = new Towers();
    private final Map<Point, BlockData> untouched = new HashMap<>();
    private final Set<Point> down = new HashSet<>(), stepPistons = new HashSet<>();
    private final Map<String, Integer> turn = new HashMap<>();
    private World w;
    private boolean on, driving;

    BrawlTowers(SmpPolish plugin) {
        this.plugin = plugin;
        for (Tower t : Towers.ALL) t.steps().values().forEach(l -> l.forEach(b -> stepPistons.add(new Point(b.x(), b.y() - 1, b.z()))));
    }

    /** Before a round, with the arena as the map has it. */
    void prepare(World world) {
        w = world;
        on = false;
        towers.reset();
        down.clear();
        turn.replaceAll((k, v) -> v + 1);
        signs();
        if (!untouched.isEmpty()) return;
        for (Tower t : Towers.ALL) {
            for (Point at : Towers.wants(t, null).keySet()) remember(at);
            for (Side s : Side.values()) {
                Point p = t.plates().get(s);
                for (int d : new int[]{1, Towers.TOP - 1, Towers.BOTTOM + 1, Towers.BOTTOM + 2}) remember(new Point(p.x(), p.y() - d, p.z()));
                for (Point b : t.steps().getOrDefault(s, java.util.List.of())) remember(new Point(b.x(), b.y() - 2, b.z()));
            }
        }
    }

    /** Four signs promise "bonus spawn potions" that never come, on the original neither: here they say what the plates do. */
    private void signs() {
        for (int x : new int[]{6044, 6048}) for (int z : new int[]{-5, -3}) {
            if (!(w.getBlockAt(x, 55, z).getState() instanceof org.bukkit.block.Sign sign)) continue;
            var front = sign.getSide(org.bukkit.block.sign.Side.FRONT);
            String[] says = {"TOWER", "", "Shows who", "took it last"};
            for (int i = 0; i < says.length; i++) front.line(i, net.kyori.adventure.text.Component.text(says[i]));
            sign.update(false, false);
        }
    }

    private void remember(Point at) {
        untouched.put(at, block(at).getBlockData());
    }

    void live(boolean fight) {
        on = fight;
    }

    private Block block(Point p) {
        return w.getBlockAt(p.x(), p.y(), p.z());
    }

    /** Plates go down under players and monsters alike, as they did. */
    void tick() {
        if (!on) return;
        for (Tower t : Towers.ALL) {
            for (Side s : Side.values()) {
                boolean lower = towers.holder(t) == s.other();
                if (pressed(t.plates().get(s)) && towers.take(t, s)) taken(t, s, lower);
                Point h = t.health().get(s);
                if (h != null && pressed(h) && towers.heals(t, s)) heal(h, s);
            }
        }
    }

    /** This tick, not before. */
    private boolean pressed(Point p) {
        boolean now = block(p).getBlockData() instanceof Powerable d && d.isPowered();
        return now ? down.add(p) : down.remove(p) && false;
    }

    private void taken(Tower t, Side s, boolean lower) {
        int mine = turn.merge(t.id(), 1, Integer::sum);
        if (plugin.testHooks().active()) plugin.testHooks().log("SMPBRAWL", Map.of("event", "tower", "tower", t.id(), "side", s.name()));
        if (Towers.column(t)) {
            Point lift = at(t, s.other(), Towers.BOTTOM + 2);
            switchOn(lift);                                            // the piston under the other column pushes it back up
            later(4, () -> back(lift));
        }
        later(STEPS_AT, () -> {
            if (turn.get(t.id()) != mine) return;
            for (Point b : t.steps().getOrDefault(s, java.util.List.of())) switchOn(new Point(b.x(), b.y() - 2, b.z()));
            if (!lower) return;                                        // nobody had it: the other steps are down already
            for (Point b : t.steps().getOrDefault(s.other(), java.util.List.of())) {
                Point under = new Point(b.x(), b.y() - 2, b.z());
                block(under).setBlockData(Material.REDSTONE_BLOCK.createBlockData(), false);   // settle() took it away; going again is what pulls them down
                back(under);
            }
        });
        later(SETTLED, () -> settle(t, mine, 0));
    }

    private static Point at(Tower t, Side s, int under) {
        Point p = t.plates().get(s);
        return new Point(p.x(), p.y() - under, p.z());
    }

    private void later(int ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, r, ticks);
    }

    private void switchOn(Point p) {
        change(p, Material.REDSTONE_BLOCK.createBlockData());
    }

    private void back(Point p) {
        change(p, untouched.get(p));
    }

    private void change(Point p, BlockData to) {
        driving = true;
        try {
            block(p).setBlockData(to, true);
        } finally {
            driving = false;
        }
    }

    /** Steps stay up and down as they are: only this class moves them. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPhysics(BlockPhysicsEvent e) {
        if (driving || e.getBlock().getType() != Material.STICKY_PISTON) return;
        Block b = e.getBlock();
        if (b.getX() > 6000 && stepPistons.contains(new Point(b.getX(), b.getY(), b.getZ()))) e.setCancelled(true);
    }

    /** Every block as it has to be; blocks still on their way and a pressed plate's piston get a little longer. */
    private void settle(Tower t, int mine, int tries) {
        if (turn.get(t.id()) != mine) return;
        Map<Point, Want> wants = Towers.wants(t, towers.holder(t));
        boolean moving = wants.keySet().stream().anyMatch(p -> block(p).getType() == Material.MOVING_PISTON);
        if (moving && tries < 10) {
            later(2, () -> settle(t, mine, tries + 1));
            return;
        }
        int wrong = 0;
        Set<Point> held = new HashSet<>();
        for (Side s : Side.values()) {
            Point plate = t.plates().get(s);
            if (Towers.column(t) && block(plate).getBlockData() instanceof Powerable d && d.isPowered()) held.add(at(t, s, Towers.TOP));
        }
        for (var e : wants.entrySet()) {
            if (held.contains(e.getKey())) continue;                   // the piston's head, as long as somebody stands on the plate
            BlockData to = look(e.getValue());
            Block b = block(e.getKey());
            if (b.getBlockData().equals(to)) continue;
            b.setBlockData(to, false);
            wrong++;
        }
        for (Side s : Side.values()) for (Point b : t.steps().getOrDefault(s, java.util.List.of())) {
            Point under = new Point(b.x(), b.y() - 2, b.z());
            block(under).setBlockData(untouched.get(under), false);
        }
        if (plugin.testHooks().active()) plugin.testHooks().log("SMPBRAWL", Map.of("event", "settled", "tower", t.id(), "corrected", wrong));
    }

    private BlockData look(Want want) {
        return switch (want.kind()) {
            case LIKE -> untouched.computeIfAbsent(want.from(), p -> block(p).getBlockData());
            case AIR -> Material.AIR.createBlockData();
            case PISTON_HEAD -> {
                PistonHead h = (PistonHead) Material.PISTON_HEAD.createBlockData();
                h.setFacing(BlockFace.UP);
                h.setType(TechnicalPiston.Type.STICKY);
                yield h;
            }
            case PISTON_OUT -> {
                BlockData d = untouched.get(want.from()).clone();
                if (d instanceof Piston p) p.setExtended(true);
                yield d;
            }
        };
    }

    /** "Free Health!": a splash potion of Healing II out of the wall behind the plate. */
    private void heal(Point plate, Side s) {
        BlockFace out = s == Side.GOLD ? BlockFace.NORTH : BlockFace.SOUTH;
        Block box = block(new Point(plate.x(), plate.y(), plate.z() - 2 * out.getModZ()));
        if (box.getBlockData() instanceof Directional d) out = d.getFacing();
        Location from = box.getLocation().add(0.5 + out.getModX() * 0.7, 0.5, 0.5 + out.getModZ() * 0.7);
        BlockFace dir = out;
        w.spawn(from, org.bukkit.entity.SplashPotion.class, p -> {
            p.setItem(BrawlGear.potion(Material.SPLASH_POTION, new PotionEffect(PotionEffectType.INSTANT_HEALTH, 1, 1), 0xf82423, ""));
            p.setVelocity(new Vector(dir.getModX(), 0.1, dir.getModZ()).multiply(1.375));
        });
        w.playSound(from, Sound.BLOCK_DISPENSER_LAUNCH, SoundCategory.BLOCKS, 1, 1.2f);
    }

    Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        towers.held().forEach((k, v) -> m.put(k, v.name()));
        return m;
    }
}
