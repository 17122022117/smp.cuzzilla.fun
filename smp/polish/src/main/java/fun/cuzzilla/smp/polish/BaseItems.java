package fun.cuzzilla.smp.polish;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * The items around a base (docs/BASE-PROTECTION.md § 2-3b): the breach charge that starts a raid, the Signal Jammer that stops
 * them and the alarm. What they cost and how long a jammer runs is config; what they do is {@link BaseRaids}', {@link BaseJammer}'s
 * and {@link BaseAlarm}'s.
 */
final class BaseItems implements Listener {
    static final NamespacedKey CHARGE = new NamespacedKey("smp", "breach_charge"), JAMMER = new NamespacedKey("smp", "signal_jammer"),
            ALARM = new NamespacedKey("smp", "base_alarm"), ALARM_OFF = new NamespacedKey("smp", "base_alarm_off"),
            ALARM_BROKEN = new NamespacedKey("smp", "base_alarm_broken");
    /** The turret: its item, its foot, and its head as it is right now (aiming, shooting, empty, off, broken). */
    static final NamespacedKey TURRET = new NamespacedKey("smp", "base_turret"), TURRET_FOOT = new NamespacedKey("smp", "turret_foot"), TURRET_HEAD = new NamespacedKey("smp", "turret_head"),
            TURRET_WARN = new NamespacedKey("smp", "turret_head_warn"), TURRET_FIRE = new NamespacedKey("smp", "turret_head_fire"), TURRET_EMPTY = new NamespacedKey("smp", "turret_head_empty"),
            TURRET_OFF = new NamespacedKey("smp", "turret_head_off"), TURRET_BROKEN = new NamespacedKey("smp", "turret_head_broken");
    /** (No use of its own; SpecialItems keeps it out of the vanilla recipe.) */
    private static final Material SHARD = Material.ECHO_SHARD;

    private final SmpPolish plugin;
    private final Bases bases;
    private final List<NamespacedKey> recipes = new ArrayList<>();

    BaseItems(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        if (!bases.enabled() || plugin.settings().qolWorlds().isEmpty()) return;
        // (offered when they craft one: the card waits until the screen is closed)
        plugin.howTo().add(HowTo.card("breach-charge", p -> charge()).values(p -> new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]{
                Bases.ph("minutes", bases.cfg("raid.total-minutes", 30))}));
        plugin.howTo().add(HowTo.card("jammer", p -> jammer(0)).values(p -> new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]{
                Bases.ph("time", days(days(0)))}));
        var c = plugin.settings().merged();
        // (key by key: a section's own list of values leaves out what only the jar's config has)
        recipe("breach_charge", charge(), one("bases.charge"));
        if (bases.alarmsOn()) recipe("base_alarm", alarm(), one("bases.alarm"));
        if (bases.turretsOn()) recipe("base_turret", turret(0), one("bases.turret"));
        int i = 0;
        for (Map<?, ?> m : tiers()) {
            Map<String, Object> v = new java.util.LinkedHashMap<>();
            m.forEach((k, x) -> v.put(String.valueOf(k), x));
            recipe("signal_jammer_" + i, jammer(i), v);
            i++;
        }
    }

    private Map<String, Object> one(String at) {
        var c = plugin.settings().merged();
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("shape", c.getList(at + ".shape"));
        for (String row : c.getStringList(at + ".shape")) for (char k : row.toCharArray()) m.put(String.valueOf(k), c.getString(at + "." + k));
        return m;
    }

    private List<Map<?, ?>> tiers() { return plugin.settings().merged().getMapList("bases.jammer.tiers"); }

    /** `shape: [three rows]` and one key per letter in them. A mistake in the config costs this one recipe, not the plugin. */
    private void recipe(String name, ItemStack result, Map<String, Object> v) {
        NamespacedKey key = new NamespacedKey("smp", name);
        Bukkit.removeRecipe(key);
        try {
            ShapedRecipe r = new ShapedRecipe(key, result);
            r.shape(((List<?>) v.get("shape")).stream().map(String::valueOf).toArray(String[]::new));
            v.forEach((k, m) -> {
                if (k.length() == 1 && !k.equals(" ")) r.setIngredient(k.charAt(0), java.util.Objects.requireNonNull(Material.matchMaterial(String.valueOf(m)), k + ": " + m));
            });
            Bukkit.addRecipe(r);
            recipes.add(key);
        } catch (RuntimeException e) {
            plugin.getLogger().severe("bases: the recipe " + name + " in the config is wrong, nobody can craft it: " + e);
        }
    }

    static Component line(String s, net.kyori.adventure.text.format.TextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    ItemStack charge() {
        ItemStack s = new ItemStack(SHARD);
        s.editMeta(m -> {
            m.displayName(line("Breach Charge", Brand.EMBER));
            m.lore(List.of(line("starts a raid on someone's base", Brand.TEXT),
                    line("right-click any block in their base while they're online", Brand.IRON)));
            m.setItemModel(CHARGE);
            m.setMaxStackSize(16);
            m.getPersistentDataContainer().set(CHARGE, PersistentDataType.BOOLEAN, true);
        });
        return s;
    }

    /** (Bedrock like the base block, so it can be placed like a block.) */
    ItemStack alarm() {
        ItemStack s = new ItemStack(Bases.BLOCK);
        s.editMeta(m -> {
            m.displayName(line("Base Alarm", Brand.GLOW));
            m.lore(List.of(line("strangers in your base glow for you + friends", Brand.TEXT),
                    line("away? it sends you a message on Discord", Brand.IRON),
                    line("place it in your base, with one side open", Brand.IRON),
                    line("if your base falls, it comes back to you", Brand.IRON)));
            m.setItemModel(ALARM);
            m.setDamageResistant(org.bukkit.tag.DamageTypeTags.IS_FIRE);      // (too dear to lose to lava)
            m.setMaxStackSize(1);
            m.getPersistentDataContainer().set(ALARM, PersistentDataType.BOOLEAN, true);
        });
        return s;
    }

    static boolean isAlarm(ItemStack s) {
        return s != null && s.getType() == Bases.BLOCK && s.hasItemMeta() && s.getItemMeta().getPersistentDataContainer().has(ALARM, PersistentDataType.BOOLEAN);
    }

    /** It keeps the rounds that are in it, like a base block its size. */
    ItemStack turret(int rounds) {
        ItemStack s = new ItemStack(BaseTurrets.BLOCK);
        s.editMeta(m -> {
            m.displayName(line("Base Turret", Brand.GLOW));
            m.lore(List.of(line("shoots monsters + raiders in your base", Brand.TEXT),
                    line("place it in your base, then load it with rifle rounds", Brand.IRON),
                    line("raiders shoot it? it shoots back, up to " + Math.max(bases.cfg("turret.range", 16), bases.cfg("turret.back-range", 48)) + " blocks", Brand.IRON),
                    line("rounds in it: " + rounds, rounds > 0 ? Brand.TEXT : Brand.IRON),
                    line("if your base falls, it comes back to you", Brand.IRON)));
            m.setItemModel(TURRET);
            m.setDamageResistant(org.bukkit.tag.DamageTypeTags.IS_FIRE);
            m.setMaxStackSize(1);
            m.getPersistentDataContainer().set(TURRET, PersistentDataType.INTEGER, rounds);
        });
        return s;
    }

    static boolean isTurret(ItemStack s) {
        return s != null && s.getType() == BaseTurrets.BLOCK && s.hasItemMeta() && s.getItemMeta().getPersistentDataContainer().has(TURRET, PersistentDataType.INTEGER);
    }

    static int roundsIn(ItemStack s) { return s.getItemMeta().getPersistentDataContainer().getOrDefault(TURRET, PersistentDataType.INTEGER, 0); }

    /** How long this one runs, in days. */
    double days(int tier) {
        List<Map<?, ?>> t = tiers();
        return ((Number) t.get(Math.max(0, Math.min(t.size() - 1, tier))).get("days")).doubleValue();
    }

    static String days(double d) {
        String n = d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        return n + (d == 1 ? " day" : " days");
    }

    ItemStack jammer(int tier) {
        ItemStack s = new ItemStack(SHARD);
        s.editMeta(m -> {
            m.displayName(line("Signal Jammer · " + days(days(tier)), Brand.GLOW));
            m.lore(List.of(line("nobody can raid your base for " + days(days(tier)), Brand.TEXT),
                    line("right-click your base block with it", Brand.IRON)));
            m.setItemModel(JAMMER);
            m.setMaxStackSize(1);
            m.getPersistentDataContainer().set(JAMMER, PersistentDataType.INTEGER, tier);
        });
        return s;
    }

    private static <T> T tag(ItemStack s, NamespacedKey k, PersistentDataType<?, T> t) {
        return s == null || s.getType() != SHARD || !s.hasItemMeta() ? null : s.getItemMeta().getPersistentDataContainer().get(k, t);
    }

    boolean isCharge(ItemStack s) { return tag(s, CHARGE, PersistentDataType.BOOLEAN) != null; }

    /** Which jammer; -1 = none. */
    int jammerOf(ItemStack s) {
        Integer t = tag(s, JAMMER, PersistentDataType.INTEGER);
        return t == null ? -1 : t;
    }

    boolean ours(ItemStack s) { return isCharge(s) || jammerOf(s) >= 0 || isAlarm(s) || isTurret(s); }

    @EventHandler
    void onJoin(PlayerJoinEvent e) { if (bases.enabled()) e.getPlayer().discoverRecipes(recipes); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onCraft(CraftItemEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        ItemStack s = e.getRecipe().getResult();
        if (isCharge(s)) plugin.howTo().offer(p, "breach-charge");
        else if (jammerOf(s) >= 0) plugin.howTo().offer(p, "jammer");
        else if (isAlarm(s)) plugin.howTo().offer(p, "alarm");
        else if (isTurret(s)) plugin.howTo().offer(p, "turret");
    }
}
