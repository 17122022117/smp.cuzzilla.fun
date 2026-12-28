package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseShield;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * The Signal Jammer on a base block (docs/BASE-PROTECTION.md § 3): real days without raids. How long it still runs is kept with
 * its owner (core/BaseShield), so it moves along with the base; here it is put on, paid once, and shown on the block.
 */
final class BaseJammer {
    private final SmpPolish plugin;
    private final Bases bases;
    private final Map<UUID, List<Display>> looks = new HashMap<>();
    private final Map<UUID, String> shown = new HashMap<>();
    private static final double ANTENNA = 0.5, SIGN = 0.24;             // how high each is, in blocks

    BaseJammer(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        Bukkit.getScheduler().runTaskTimer(plugin, this::look, 20, 20);
    }

    long breakMs() { return (long) (plugin.settings().merged().getDouble("bases.jammer.break-hours", 24) * 3_600_000); }
    long freeMs() { return (long) (plugin.settings().merged().getDouble("bases.jammer.free-hours", 24) * 3_600_000); }

    /** The owner right-clicks their base block with one. */
    void use(Player p, int tier) {
        UUID u = p.getUniqueId();
        BaseShield s = bases.book().get(u).shield();
        long now = bases.now();
        String no = bases.raids().running(u) ? "base-jam-raid" : switch (s.jam(now)) {
            case RUNNING -> "base-jam-running";
            case BREAK -> "base-jam-break";
            case OK -> bases.busy(p) ? "base-busy" : null;
        };
        if (no != null) {
            bases.bar(p, no, Bases.ph("time", Bases.time(Math.max(s.jamUntil(), s.jamFrom()) - now)));
            return;
        }
        long ms = (long) (bases.items().days(tier) * 86_400_000);
        ItemStack held = p.getInventory().getItemInMainHand();
        Stack[] slots = bases.slots(p);
        Stack[] after = p.getGameMode() == GameMode.CREATIVE ? slots : BaseBook.without(slots, ShopFiles.stack(held.asOne()), 1, p.getInventory().getHeldItemSlot());
        if (after == null || bases.commit(p, after, r -> r.withShield(r.shield().jammed(now, ms, breakMs())), "jammer") != BaseBook.Result.OK) {
            bases.bar(p, "base-failed");
            return;
        }
        look();
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_BEACON_POWER_SELECT, SoundCategory.BLOCKS, 0.8f, 1.6f);
        bases.chat(p, "base-jam-on", Bases.ph("time", Bases.time(ms)));
    }

    // ------------------------------------------------------------------ what the block shows
    /** A little antenna on the block and the time left above it, for whoever stands next to it. */
    private void look() {
        long now = bases.now();
        for (UUID u : List.copyOf(looks.keySet())) {
            Base b = bases.baseOf(u);
            if (b == null || bases.book().get(u).shield().jamUntil() <= now || looks.get(u).stream().anyMatch(d -> !d.isValid())
                    || !stands(looks.get(u), block(b))) hide(u);
        }
        bases.book().all().forEach((u, r) -> {
            Base b = r.base();
            long left = r.shield().jamUntil() - now;
            if (b == null || left <= 0) return;
            World w = Bukkit.getWorld(b.world());
            if (w == null || !w.isChunkLoaded(b.x() >> 4, b.z() >> 4)) return;
            String time = Bases.time(left);
            if (looks.containsKey(u) && time.equals(shown.get(u))) return;
            Component text = plugin.messenger().render("base-jam-sign", Messenger.Channel.ACTIONBAR, Bases.ph("time", time));
            if (!looks.containsKey(u)) {
                // both stand in the air above the block: inside it there is no light, and the text was black there
                double room = room(block(b));
                Location at = new Location(w, b.x() + 0.5, b.y() + 1.01, b.z() + 0.5);
                List<Display> look = new ArrayList<>();
                look.add(w.spawn(at.clone().add(0, signAt(room), 0), TextDisplay.class, d -> {
                    d.setBillboard(Display.Billboard.CENTER);
                    d.setTransformation(scaled(0, 0.85f));
                    d.setBackgroundColor(Color.fromARGB(200, 10, 14, 12));
                    d.setBrightness(new Display.Brightness(15, 15));
                    // (64 blocks at 100 % entity distance; our default graphics preset has half of that)
                    d.setViewRange((float) (bases.cfg("jammer.see", 8) / 32.0));     // (nobody reads it from outside a house)
                    d.setPersistent(false);
                }));
                if (antenna(room)) {
                    ItemStack model = bases.items().jammer(0);
                    look.add(w.spawn(at, ItemDisplay.class, d -> {
                        d.setItemStack(model);
                        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                        d.setTransformation(scaled((float) ANTENNA / 2, (float) ANTENNA));
                        d.setBrightness(new Display.Brightness(15, 15));
                        d.setPersistent(false);
                    }));
                }
                looks.put(u, look);
            }
            ((TextDisplay) looks.get(u).get(0)).text(text);
            shown.put(u, time);
        });
    }

    private static Transformation scaled(float up, float by) {
        return new Transformation(new Vector3f(0, up, 0), new AxisAngle4f(), new Vector3f(by, by, by), new AxisAngle4f());
    }

    /** Free height above the block, up to one block: a roof right there is no room, a slab under the next ceiling half of it. */
    private static double room(Block b) {
        Block over = b.getRelative(BlockFace.UP);
        return over.getCollisionShape().getBoundingBoxes().stream().mapToDouble(BoundingBox::getMinY).min().orElse(1);
    }

    /** Under a low roof the antenna makes way for the sign. */
    private static boolean antenna(double room) { return room >= ANTENNA + SIGN + 0.1; }

    private static double signAt(double room) { return antenna(room) ? ANTENNA + 0.06 : Math.max(0.02, (room - SIGN) / 2); }

    /** Still on that block, and as the room above it wants it (somebody built or dug there)? */
    private static boolean stands(List<Display> look, Block b) {
        Location at = look.get(0).getLocation();
        double room = room(b);
        return at.getWorld().equals(b.getWorld()) && at.getBlockX() == b.getX() && at.getBlockZ() == b.getZ()
                && Math.abs(at.getY() - (b.getY() + 1.01 + signAt(room))) < 0.01 && (look.size() == 2) == antenna(room);
    }

    private static Block block(Base b) { return Bukkit.getWorld(b.world()).getBlockAt(b.x(), b.y(), b.z()); }

    private void hide(UUID u) {
        List<Display> l = looks.remove(u);
        shown.remove(u);
        if (l != null) l.forEach(Display::remove);
    }

    boolean visible(UUID u) { return looks.containsKey(u); }

    void shutdown() { List.copyOf(looks.keySet()).forEach(this::hide); }
}
