package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook;
import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.BaseShield;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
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
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;

/**
 * The Signal Jammer on a base block (docs/BASE-PROTECTION.md § 3): real days without raids. How long it still runs is kept with
 * its owner (core/BaseShield), so it moves along with the base; here it is put on, paid once, and shown on the block.
 */
final class BaseJammer {
    private final SmpPolish plugin;
    private final Bases bases;
    private final Map<UUID, List<Display>> looks = new HashMap<>();
    private final Map<UUID, String> shown = new HashMap<>();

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
                    || !looks.get(u).get(0).getLocation().getBlock().equals(block(b))) hide(u);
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
                Location at = new Location(w, b.x() + 0.5, b.y() + 0.99, b.z() + 0.5);
                ItemStack model = bases.items().jammer(0);
                ItemDisplay stand = w.spawn(at, ItemDisplay.class, d -> {
                    d.setItemStack(model);
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.HEAD);
                    d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(0, 0.25f, 0), new org.joml.AxisAngle4f(),
                            new org.joml.Vector3f(0.5f, 0.5f, 0.5f), new org.joml.AxisAngle4f()));
                    d.setBrightness(new Display.Brightness(15, 15));
                    d.setPersistent(false);
                });
                TextDisplay sign = w.spawn(at, TextDisplay.class, d -> {
                    d.setBillboard(Display.Billboard.CENTER);
                    d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(0, 0.75f, 0), new org.joml.AxisAngle4f(),
                            new org.joml.Vector3f(0.6f, 0.6f, 0.6f), new org.joml.AxisAngle4f()));
                    d.setBackgroundColor(Color.fromARGB(110, 10, 14, 12));
                    d.setViewRange((float) (bases.cfg("jammer.see", 8) / 64.0));     // (nobody reads it from outside a house)
                    d.setPersistent(false);
                });
                looks.put(u, List.of(stand, sign));
            }
            ((TextDisplay) looks.get(u).get(1)).text(text);
            shown.put(u, time);
        });
    }

    private static org.bukkit.block.Block block(Base b) { return Bukkit.getWorld(b.world()).getBlockAt(b.x(), b.y(), b.z()); }

    private void hide(UUID u) {
        List<Display> l = looks.remove(u);
        shown.remove(u);
        if (l != null) l.forEach(Display::remove);
    }

    boolean visible(UUID u) { return looks.containsKey(u); }

    void shutdown() { List.copyOf(looks.keySet()).forEach(this::hide); }
}
