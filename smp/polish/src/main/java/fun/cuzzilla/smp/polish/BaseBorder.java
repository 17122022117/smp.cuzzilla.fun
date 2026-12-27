package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseRules.Area;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;
import org.joml.Matrix4f;

/**
 * The border of a base, for one player: four see-through walls from the bottom of the world to its top and a post in each
 * corner. Holding a base block shows where it would go, with the reason when it can't go there (red); a click on the
 * block's menu shows the border of a standing one for a while. Only that player sees it (nothing here tells anyone else
 * where a base is), and nothing is in the world for real: display entities no other client is told about.
 */
final class BaseBorder implements Listener {
    private static final int EVERY = 4;                       // ticks between two looks at who holds a block
    private static final double POST = 0.24;
    /** The displays stay this close to their player (further away the client stops drawing them). */
    private static final double FAR = 40;

    private static final class View {
        Area area;
        boolean bad;
        long until;                                           // 0 = as long as the block is held
        Location anchor;
        final List<Display> parts = new ArrayList<>();
    }

    /** What a held block last looked at: the answer is asked again when it moves, or after a second. */
    private record Held(int x, int z, int level, String no, long at) { }

    private final SmpPolish plugin;
    private final Bases bases;
    private final Map<UUID, View> views = new HashMap<>();
    private final Map<UUID, Held> held = new HashMap<>();

    BaseBorder(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, EVERY, EVERY);
        plugin.testHooks().state("base-border", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            View v = p == null ? null : views.get(p.getUniqueId());
            return v == null ? Map.of("shown", false) : Map.of("shown", true, "x", v.area.x(), "z", v.area.z(), "radius", v.area.r(),
                    "bad", v.bad, "held", v.until == 0, "parts", (int) v.parts.stream().filter(Display::isValid).count());
        });
    }

    /** Shows this border to this player for so many seconds. */
    void show(Player p, Area a, boolean bad, int seconds) { draw(p, a, bad, bases.now() + seconds * 1000L); }

    private void tick() {
        long now = bases.now();
        for (Player p : Bukkit.getOnlinePlayers()) {
            View v = views.get(p.getUniqueId());
            ItemStack in = p.getInventory().getItemInMainHand();
            if (bases.isBaseItem(in) && bases.on(p.getWorld()) && !p.isDead()) {
                if (v == null || v.until == 0 || v.until < now) preview(p, bases.levelOf(in), now);
                else follow(p, v);
            } else {
                held.remove(p.getUniqueId());
                if (v != null && (v.until == 0 || v.until < now)) hide(p.getUniqueId());
                else if (v != null) follow(p, v);
            }
        }
    }

    private void preview(Player p, int level, long now) {
        Base mine = bases.baseOf(p.getUniqueId());
        int x, z;
        if (mine != null && mine.world().equals(p.getWorld().getName())) {     // one per player: the one they have
            draw(p, bases.area(mine), false, 0);
            x = mine.x();
            z = mine.z();
        } else {
            RayTraceResult t = p.rayTraceBlocks(5, FluidCollisionMode.NEVER);
            Block at = t == null || t.getHitBlock() == null ? p.getLocation().getBlock()
                    : t.getHitBlock().isReplaceable() || t.getHitBlockFace() == null ? t.getHitBlock() : t.getHitBlock().getRelative(t.getHitBlockFace());
            x = at.getX();
            z = at.getZ();
        }
        Held was = held.get(p.getUniqueId());
        Held is = was;
        if (was == null || was.x != x || was.z != z || was.level != level || now - was.at >= 1000 || now < was.at) {
            is = new Held(x, z, level, bases.refusal(p, p.getWorld(), x, z, level), now);
            held.put(p.getUniqueId(), is);
        }
        if (mine == null || !mine.world().equals(p.getWorld().getName()))
            draw(p, new Area(p.getWorld().getName(), x, z, bases.level(level).radius()), is.no != null, 0);
        // one line under it: fits, or why not (never over a hint that is still up)
        if (is != was && !plugin.hints().holdsActionBar(p)) {
            if (is.no == null) bases.bar(p, "base-fits", Bases.ph("side", bases.level(level).side()));
            else bases.bar(p, is.no, bases.values(p));
        }
    }

    // ------------------------------------------------------------------ drawing
    private void follow(Player p, View v) { draw(p, v.area, v.bad, v.until); }

    private void draw(Player p, Area a, boolean bad, long until) {
        View v = views.get(p.getUniqueId());
        Location eye = p.getLocation();
        if (v != null && (!v.anchor.getWorld().equals(eye.getWorld()) || v.anchor.distanceSquared(eye) > FAR * FAR
                || v.bad != bad || v.parts.stream().anyMatch(d -> !d.isValid()))) {
            hide(p.getUniqueId());
            v = null;
        }
        if (v == null) {
            if (!a.world().equals(eye.getWorld().getName())) return;
            v = new View();
            v.anchor = new Location(eye.getWorld(), eye.getBlockX(), eye.getBlockY(), eye.getBlockZ());
            v.bad = bad;
            v.area = a;
            v.until = until;
            spawn(p, v);
            views.put(p.getUniqueId(), v);
            return;
        }
        v.until = until;
        if (v.area.equals(a)) return;
        v.area = a;
        List<Matrix4f> m = shapes(v);
        for (int i = 0; i < v.parts.size(); i++) {
            Display d = v.parts.get(i);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(EVERY);
            d.setTransformationMatrix(m.get(i));
        }
    }

    private void spawn(Player p, View v) {
        List<Matrix4f> m = shapes(v);
        int rgb = (v.bad ? Brand.BLOOD : Brand.GLOW).value();
        Color wall = Color.fromARGB(v.bad ? 80 : 64, rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255);
        World w = v.anchor.getWorld();
        for (int i = 0; i < m.size(); i++) {
            Matrix4f t = m.get(i);
            if (i < 8) v.parts.add(w.spawn(v.anchor, TextDisplay.class, d -> {
                d.text(Component.text(" "));
                d.setBackgroundColor(wall);
                d.setBillboard(Display.Billboard.FIXED);
                common(d, t);
            }));
            else v.parts.add(w.spawn(v.anchor, BlockDisplay.class, d -> {
                d.setBlock((v.bad ? Material.RED_CONCRETE : Material.LIME_CONCRETE).createBlockData());
                common(d, t);
            }));
        }
        for (Display d : v.parts) p.showEntity(plugin, d);
    }

    private static void common(Display d, Matrix4f t) {
        d.setVisibleByDefault(false);
        d.setPersistent(false);
        d.setBrightness(new Display.Brightness(15, 15));
        d.setViewRange(8);
        d.setDisplayWidth(0);                                 // (0 = never culled: the parts are far bigger than their entity)
        d.setDisplayHeight(0);
        d.setTransformationMatrix(t);
    }

    /** Eight wall faces (a text display has one side, so each wall has two), then four posts; from the anchor's corner. */
    private static List<Matrix4f> shapes(View v) {
        World w = v.anchor.getWorld();
        Area a = v.area;
        float x0 = (float) (a.x() - a.r() - v.anchor.getX()), x1 = (float) (a.x() + a.r() + 1 - v.anchor.getX());
        float z0 = (float) (a.z() - a.r() - v.anchor.getZ()), z1 = (float) (a.z() + a.r() + 1 - v.anchor.getZ());
        float y = (float) (w.getMinHeight() - v.anchor.getY()), h = w.getMaxHeight() - w.getMinHeight(), s = x1 - x0;
        List<Matrix4f> m = new ArrayList<>();
        float half = (float) (Math.PI / 2);
        m.add(face(x0, y, z1, 0, s, h));                      // south wall, seen from the south
        m.add(face(x1, y, z1, 2 * half, s, h));               //             and from inside
        m.add(face(x0, y, z0, 0, s, h));
        m.add(face(x1, y, z0, 2 * half, s, h));
        m.add(face(x1, y, z1, half, s, h));                   // east
        m.add(face(x1, y, z0, -half, s, h));
        m.add(face(x0, y, z1, half, s, h));                   // west
        m.add(face(x0, y, z0, -half, s, h));
        float p = (float) POST;
        for (float px : new float[]{x0, x1}) for (float pz : new float[]{z0, z1})
            m.add(new Matrix4f().translate(px - p / 2, y, pz - p / 2).scale(p, h, p));
        return m;
    }

    /** The background of a one-space text is 1/8 × 1/4 of a block: scaled up to s × h, its lower left corner here. */
    private static Matrix4f face(float x, float y, float z, float turn, float s, float h) {
        return new Matrix4f().translate(x, y, z).rotateY(turn).scale(s, h, 1).translate(0.4f, 0, 0).scale(8, 4, 1);
    }

    private void hide(UUID u) {
        View v = views.remove(u);
        if (v != null) v.parts.forEach(Display::remove);
    }

    void hideAll() {
        List.copyOf(views.keySet()).forEach(this::hide);
        held.clear();
    }

    @EventHandler void onQuit(PlayerQuitEvent e) { hide(e.getPlayer().getUniqueId()); held.remove(e.getPlayer().getUniqueId()); }
    @EventHandler void onWorld(PlayerChangedWorldEvent e) { hide(e.getPlayer().getUniqueId()); }

    void shutdown() { hideAll(); }
}
