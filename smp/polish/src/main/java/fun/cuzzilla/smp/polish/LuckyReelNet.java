package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LuckyDebts.Debt;
import fun.cuzzilla.smp.polish.core.LuckyPick;
import fun.cuzzilla.smp.polish.core.LuckyReel;
import fun.cuzzilla.smp.polish.core.LuckyTable;
import fun.cuzzilla.smp.polish.core.LuckyTable.Tier;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * The strip an opener sees, over smp:qol 11 (the overlay's SmpReel; numbers in core/LuckyReel). Only a show: the result is
 * rolled and owed before the first message, and nothing the client sends changes it.
 * <pre>
 * server → client 11: 0 START(int show, int ms, byte items, byte start, byte land, short rest (ms it stands still first), short slack ‰, short power × 100, byte n, n × item)
 *                     1 ITEMS(int show, byte from, byte n, n × item)   2 RESULT(int show, item, UTF tier, UTF name)
 *                     item = byte tier, UTF item id ("" = the gold emblem), UTF item model or "", byte 1 = shimmers
 * client → server 11: 0 SKIP(int show)   1 WATCH(byte 1 = the player wants the strip)
 * </pre>
 * A client that never says WATCH (an older one, or switched off in SMP Settings) gets the opening without a strip.
 * <p>
 * What a modified client could learn: START has only filler. The result goes out {@link #LEAD} ticks before it rolls into
 * view, which leaves two to three seconds in which anyone, modified or not, can see a trap coming. That is worth nothing: the
 * result stays owed, whatever they do (core/LuckyDebts). Gold shows as a plain gold emblem until the reveal.
 */
final class LuckyReelNet implements Listener {
    static final int TYPE = 11, FEATURE = 8192;
    private static final int LEAD = 8;

    private record Show(int id, Debt debt, int ticks, int slack, int resultAt, List<String> strip, boolean[] sent) {}

    private final SmpPolish plugin;
    private final LuckyBlocks lucky;
    private final Set<UUID> watch = new HashSet<>();
    private final Map<UUID, Show> shows = new HashMap<>();
    /** The filler has its own numbers: the roll never shares a generator with anything a client sees. */
    private final Random rnd = new Random();
    private int ids;

    LuckyReelNet(SmpPolish plugin, LuckyBlocks lucky) {
        this.plugin = plugin;
        this.lucky = lucky;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.qolNet().addFeatures(p -> on() && plugin.settings().play(p.getWorld()) ? FEATURE : 0);
        plugin.qolNet().on(TYPE, -1, (p, in) -> {
            int op = in.readByte();
            if (op == 1) {
                if (in.readByte() == 1) watch.add(p.getUniqueId()); else watch.remove(p.getUniqueId());
            } else if (op == 0) {
                int id = in.readInt();
                Show s = shows.get(p.getUniqueId());
                if (s != null && s.id == id) lucky.skip(p, s.debt.id());
            }
        });
        plugin.testHooks().state("lucky-reel", a -> {
            Player p = org.bukkit.Bukkit.getPlayerExact(a.trim());
            Show s = p == null ? null : shows.get(p.getUniqueId());
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("watch", p != null && watch.contains(p.getUniqueId()));
            m.put("ticks", ticks());
            m.put("show", s == null ? Map.of() : Map.of("id", s.id, "strip", s.strip, "slack", s.slack, "resultAt", s.resultAt, "ticks", s.ticks));
            return m;
        });
    }

    boolean on() {
        return lucky.on() && plugin.settings().on("lucky-blocks.reel");
    }

    /** The whole show: it stands still a moment, then it rolls. */
    int ticks() {
        return rest() + roll();
    }

    private int rest() {
        return Math.max(0, lucky.num("reel-rest-ticks", 10));
    }

    private int roll() {
        return Math.max(20, lucky.num("reel-ticks", 120));
    }

    boolean watches(Player p) {
        return on() && watch.contains(p.getUniqueId()) && plugin.qolNet().helloed(p);
    }

    /** Starts the strip for the opener; false = their client doesn't show one. */
    boolean start(Player p, Debt debt) {
        if (!watches(p)) return false;
        List<String> strip = LuckyReel.strip(debt.pick(), rnd, lucky.weights(), lucky.unavailable());
        strip.replaceAll(o -> lucky.exact(o, rnd));
        int slack = LuckyReel.slack(rnd), ticks = ticks();
        Show s = new Show(++ids, debt, ticks, slack, rest() + LuckyReel.sendResultAt(roll(), slack, LEAD), strip, new boolean[1]);
        shows.put(p.getUniqueId(), s);
        plugin.qolNet().send(p, o -> {
            o.writeByte(TYPE);
            o.writeByte(0);
            o.writeInt(s.id);
            o.writeInt(roll() * 50);
            o.writeByte(LuckyReel.COUNT);
            o.writeByte(LuckyReel.START);
            o.writeByte(LuckyReel.LAND);
            o.writeShort(rest() * 50);
            o.writeShort(slack);
            o.writeShort((int) Math.round(LuckyReel.POWER * 100));
            items(o, strip.subList(0, LuckyReel.LAND));
        });
        plugin.testHooks().log("SMPLUCKY", Map.of("event", "reel", "player", p.getName(), "id", s.id, "ms", ticks * 50, "slack", slack));
        return true;
    }

    /** Every server tick of a show: the result follows shortly before it rolls into view. */
    void tick(Player p, int now) {
        Show s = shows.get(p.getUniqueId());
        if (s == null || s.sent[0] || now < s.resultAt) return;
        s.sent[0] = true;
        plugin.qolNet().send(p, o -> {
            o.writeByte(TYPE);
            o.writeByte(1);
            o.writeInt(s.id);
            o.writeByte(LuckyReel.LAND);
            items(o, s.strip.subList(LuckyReel.LAND, s.strip.size()));
        });
        plugin.testHooks().log("SMPLUCKY", Map.of("event", "reel-result-sent", "player", p.getName(), "tick", now, "of", s.ticks));
    }

    /** The end of a show: what it is, by name. False = there was no strip. */
    boolean reveal(Player p, Debt d) {
        Show s = shows.get(p.getUniqueId());
        if (s == null || !s.debt.id().equals(d.id())) return false;
        shows.remove(p.getUniqueId());
        Tier tier = LuckyTable.tier(LuckyBlocks.idOf(d.pick()));
        String name = lucky.text("lucky-name-", d.pick());
        var label = plugin.messenger().render("lucky-tier-" + tier.name().toLowerCase(), Messenger.Channel.ACTIONBAR);
        plugin.qolNet().send(p, o -> {
            o.writeByte(TYPE);
            o.writeByte(2);
            o.writeInt(s.id);
            item(o, d.pick(), true);
            o.writeUTF(label == null ? tier.name() : LuckyBlocks.plain(label));
            o.writeUTF(name);
        });
        return true;
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        watch.remove(e.getPlayer().getUniqueId());
        shows.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ pictures

    private void items(DataOutputStream o, List<String> picks) throws IOException {
        o.writeByte(picks.size());
        for (String pick : picks) item(o, pick, false);
    }

    private void item(DataOutputStream o, String pick, boolean revealed) throws IOException {
        Tier tier = LuckyTable.tier(LuckyBlocks.idOf(pick));
        o.writeByte(tier.ordinal());
        if (tier == Tier.JACKPOT && !revealed) {
            o.writeUTF("");
            o.writeUTF("");
            o.writeByte(0);
            return;
        }
        ItemStack s = picture(pick);
        NamespacedKey model = s.hasItemMeta() && s.getItemMeta().hasItemModel() ? s.getItemMeta().getItemModel() : null;
        o.writeUTF(s.getType().getKey().getKey());
        o.writeUTF(model == null ? "" : model.toString());
        o.writeByte(pick.startsWith("tool:") || pick.equals("books") ? 1 : 0);
    }

    /** One item that stands for an outcome. */
    ItemStack picture(String pick) {
        LuckyPick k = LuckyPick.of(pick);
        return switch (k.key()) {
            case "metals" -> new ItemStack(Material.GOLD_INGOT);
            case "food" -> new ItemStack(Material.GOLDEN_CARROT);
            case "sheep" -> new ItemStack(Material.PINK_WOOL);
            case "confetti" -> new ItemStack(Material.FIREWORK_ROCKET);
            case "dead-bush" -> new ItemStack(Material.DEAD_BUSH);
            case "gadget-glider" -> lucky.glider().item();
            case "gadget-radio" -> plugin.radios().item(1);
            case "gadget-elevators" -> lucky.elevators().item();
            case "pearls" -> new ItemStack(Material.ENDER_PEARL);
            case "discs" -> new ItemStack(Material.matchMaterial(k.with().get(0)));
            case "guns-ammo" -> plugin.guns().ammo(k.with().get(0), 1);
            case "guns-grenades" -> plugin.grenades().item(k.with().get(0), 1);
            case "guns-parts" -> plugin.gunsmith().part(lucky.gunParts(k.with().get(0)).get(0), 1);
            case "cars-wheels" -> plugin.cars().parts().part("wheel", 1);
            case "cars-service" -> plugin.cars().parts().part(CarParts.KIT, 1);
            case "cars-part" -> plugin.cars().parts().part(k.with().get(0), 1);
            case "diamonds" -> new ItemStack(Material.DIAMOND);
            case "books" -> new ItemStack(Material.ENCHANTED_BOOK);
            case "tool" -> new ItemStack(Material.matchMaterial(k.with().get(0)));
            case "netherite" -> new ItemStack(Material.NETHERITE_INGOT);
            case "totem" -> new ItemStack(Material.TOTEM_OF_UNDYING);
            case "loader" -> plugin.loaders().item();
            case "coal" -> new ItemStack(Material.COAL);
            case "zombies" -> new ItemStack(Material.ZOMBIE_HEAD);
            case "blind" -> new ItemStack(Material.INK_SAC);
            case "launch" -> new ItemStack(Material.WIND_CHARGE);
            case "creeper" -> new ItemStack(Material.CREEPER_HEAD);
            case "lava" -> new ItemStack(Material.LAVA_BUCKET);
            case "cage" -> new ItemStack(Material.IRON_BARS);
            case "pit" -> new ItemStack(Material.IRON_SHOVEL);
            case "tnt" -> new ItemStack(Material.TNT);
            default -> new ItemStack(Material.BARRIER);
        };
    }
}
