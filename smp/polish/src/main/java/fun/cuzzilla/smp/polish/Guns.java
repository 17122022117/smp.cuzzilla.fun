package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CombatMath;
import fun.cuzzilla.smp.polish.core.GunMath;
import fun.cuzzilla.smp.polish.core.ReloadPlan;
import fun.cuzzilla.smp.polish.core.GunMath.Armour;
import fun.cuzzilla.smp.polish.core.GunMath.Bucket;
import fun.cuzzilla.smp.polish.core.GunMath.Spec;
import fun.cuzzilla.smp.polish.core.GunMath.Target;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers;
import com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ElderGuardian;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EnderDragonPart;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Warden;
import org.bukkit.entity.Wither;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Guns, server side (owner 2026-12-14, docs/GUNS-PLAN.md). The client (SmpGuns, browser) predicts the shot; this decides:
 * fire rate, ammo, aim plausibility, a lag-compensated hitscan (other players rewound by the shooter's ping, capped),
 * damage by {@link GunMath} (our own armour model: vanilla armour and Protection are taken out of the bullet's damage
 * event), and answers on smp:gun (hit / headshot / kill, ammo). Other players hear the shot (3p sound).
 *
 * Protocol numbers: SmpGunNet in the client (keep both in step). Items: a carrot-on-a-stick base (stack 1, no use of
 * its own) with item_model smp:gun/&lt;id&gt;, the gun id and the magazine in its PDC.
 */
final class Guns implements Listener, PluginMessageListener {
    static final String CHANNEL = "smp:gun";
    static final int VERSION = 1;
    private static boolean inShot;   // a bullet's damage event is being processed (Combat skips its PvP armour)

    private final SmpPolish plugin;
    private final NamespacedKey gunKey, magKey, ammoKey, attachKey;
    private Map<String, Spec> specs = Map.of();
    private Map<String, Map<String, Object>> raw = Map.of();
    private Armour armour;
    private double bossMult, headPlayer, headMob, aimTol, eyeTol, burst, burstMs, knockback, hear;
    private int rewindCap;
    private boolean infiniteReserve;
    private final Map<UUID, Bucket> buckets = new HashMap<>();
    private final Map<UUID, Reload> reloads = new HashMap<>();
    private final Map<UUID, BoundingBox[]> history = new HashMap<>();
    private int tick;
    /** Hooks for a game mode (Deathmatch): who may shoot / be shot right now (spawn protection). */
    Predicate<Player> mayShoot = p -> true;
    BiPredicate<Player, LivingEntity> mayHit = (a, b) -> true;
    /** Not in the game right now (the deathmatch respawn screen): no blast or flash reaches them, their own included. */
    Predicate<Player> offMap = p -> false;
    /** Deathmatch: a kill by a gun (shooter, victim, gun id). */
    java.util.function.BiConsumer<Player, Player> onKill = (a, b) -> {};

    /** A running reload: its scheduled tasks (one for a magazine; one per round + the end for a tube). */
    private record Reload(String gun, int slot, int[] tasks, ReloadPlan plan, long at, int[] fed) {}

    /** The client counts its reload from the key press, we from the message: how much earlier than our end it may fire. */
    private static final long RELOAD_SLACK_MS = 150;

    Guns(SmpPolish plugin) {
        this.plugin = plugin;
        this.gunKey = new NamespacedKey(plugin, "gun");
        this.magKey = new NamespacedKey(plugin, "gun-mag");
        this.ammoKey = new NamespacedKey(plugin, "ammo");
        this.attachKey = new NamespacedKey(plugin, "attachments");   // "type=id;..." (the client reads it from custom_data)
        load();
        loadAttachments();
        loadActions();
        if (on() && !infiniteReserve) Bukkit.getScheduler().runTask(plugin, this::addAmmoRecipes);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        Bukkit.getScheduler().runTaskTimer(plugin, this::record, 1, 1);
        plugin.testHooks().state("gun-give", a -> {
            String[] p = a.trim().split("\\s+");
            Player pl = p.length > 0 ? Bukkit.getPlayerExact(p[0]) : null;
            ItemStack it = p.length > 2 && p[1].equals("ammo") ? ammo(p[2], p.length > 3 ? Integer.parseInt(p[3]) : 64)
                    : p.length > 1 ? item(p[1]) : null;
            if (pl != null && it != null) pl.getInventory().addItem(it);
            return Map.of("given", pl != null && it != null);
        });
        plugin.testHooks().state("gun-attach", a -> {         // `state gun-attach <player> <type=id;...>` on the held gun
            String[] v = a.trim().split("\\s+", 2);
            Player pl = Bukkit.getPlayerExact(v[0]);
            ItemStack it = pl == null ? null : pl.getInventory().getItemInMainHand();
            boolean ok = it != null && isGun(it);
            if (ok) setAttachments(it, v.length > 1 ? v[1] : "");
            return Map.of("ok", ok);
        });
        plugin.testHooks().state("gun-mag", a -> {            // `state gun-mag <player> <rounds>`: in the held gun
            String[] v = a.trim().split("\\s+");
            Player pl = Bukkit.getPlayerExact(v[0]);
            ItemStack it = pl == null ? null : pl.getInventory().getItemInMainHand();
            boolean ok = it != null && isGun(it);
            if (ok) {
                setMag(it, Integer.parseInt(v[1]));
                sendAmmo(pl);
            }
            return Map.of("ok", ok);
        });
        // `state gun-raw <player> <hex>`: a smp:gun message as if that player's client had sent these bytes (what a
        // modified client can send; the e2e harness has no other way to forge one)
        plugin.testHooks().state("gun-raw", a -> {
            String[] v = a.trim().split("\\s+");
            Player pl = Bukkit.getPlayerExact(v[0]);
            if (pl == null) return Map.of("ok", false);
            byte[] data = v.length > 1 ? java.util.HexFormat.of().parseHex(v[1]) : new byte[0];
            int times = v.length > 2 ? Integer.parseInt(v[2]) : 1;
            long t0 = System.nanoTime();
            String thrown = "";
            for (int i = 0; i < times; i++) {
                try {
                    onPluginMessageReceived(CHANNEL, pl, data);
                } catch (RuntimeException ex) {                 // (Bukkit's messenger would log it with its stack trace)
                    thrown = ex.toString();
                }
            }
            return Map.of("ok", true, "thrown", thrown, "ms", (System.nanoTime() - t0) / 1_000_000.0, "tick", Bukkit.getCurrentTick());
        });
        // `state gun-at <shooter> <victim> <seq> [gun]`: the shooter turned to the victim's head and their client's SHOOT
        // (aimed) from their eye, in one tick: a target in a moving car is where the server has it, not a console round
        // trip later (cars e2e: a death by gunshot at speed)
        plugin.testHooks().state("gun-at", a -> {
            String[] v = a.trim().split("\\s+");
            Player sh = Bukkit.getPlayerExact(v[0]), vi = Bukkit.getPlayerExact(v[1]);
            if (sh == null || vi == null) return Map.of("ok", false);
            Location eye = sh.getEyeLocation();
            Vector d = vi.getEyeLocation().toVector().subtract(new Vector(0, 0.15, 0)).subtract(eye.toVector());
            float yaw = (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ()));
            float pitch = (float) Math.toDegrees(-Math.atan2(d.getY(), Math.hypot(d.getX(), d.getZ())));
            sh.setRotation(yaw, pitch);
            byte[] g = (v.length > 3 ? v[3] : "glock_17").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(1 + 4 + 2 + g.length + 24 + 8 + 1 + 4);
            bb.put((byte) 1).putInt(Integer.parseInt(v[2])).putShort((short) g.length).put(g)
                    .putDouble(eye.getX()).putDouble(eye.getY()).putDouble(eye.getZ()).putFloat(yaw).putFloat(pitch)
                    .put((byte) 1).putInt(0);
            onPluginMessageReceived(CHANNEL, sh, bb.array());
            return Map.of("ok", true, "yaw", yaw, "pitch", pitch, "tick", Bukkit.getCurrentTick());
        });
        plugin.testHooks().state("gun-recipes", a -> {        // `state gun-recipes <player>`: which ammo recipes they know
            Player pl = Bukkit.getPlayerExact(a.trim());
            Map<String, Object> out = new LinkedHashMap<>();
            for (String kind : AMMO_KINDS) out.put(kind, pl != null && pl.hasDiscoveredRecipe(new NamespacedKey(plugin, "ammo_" + kind)));
            return out;
        });
        plugin.testHooks().state("gun-wear", a -> {           // `state gun-wear <player>`: the held gun one shot from worn
            Player pl = Bukkit.getPlayerExact(a.trim());
            ItemStack it = pl == null ? null : pl.getInventory().getItemInMainHand();
            Integer max = it == null ? null : it.getData(DataComponentTypes.MAX_DAMAGE);
            if (max != null) it.setData(DataComponentTypes.DAMAGE, max - 2);
            return Map.of("max", max == null ? 0 : max);
        });
    }

    boolean on() {
        return plugin.settings().on("guns.enabled");
    }

    /** Survival guns: on, and ammo is real (not the deathmatch server): the Gunsmith's Bench and ammo recipes. */
    boolean survival() {
        return on() && !infiniteReserve;
    }

    static boolean inShot() {
        return inShot;
    }

    // ------------------------------------------------------------------ config

    @SuppressWarnings("unchecked")
    void load() {
        var c = plugin.settings().merged();
        ConfigurationSection a = c.getConfigurationSection("guns.armour");
        armour = new Armour(a.getDouble("per-point"), a.getDouble("per-toughness"), a.getDouble("cap"),
                a.getDouble("per-epf"), a.getDouble("epf-cap"), a.getInt("projectile-epf-weight"));
        bossMult = c.getDouble("guns.boss-multiplier");
        headPlayer = c.getDouble("guns.head-fraction-player");
        headMob = c.getDouble("guns.head-fraction-mob");
        rewindCap = c.getInt("guns.rewind-cap-ms");
        aimTol = c.getDouble("guns.aim-tolerance-deg");
        eyeTol = c.getDouble("guns.eye-tolerance");
        burst = c.getDouble("guns.burst");
        burstMs = c.getDouble("guns.burst-ms");
        knockback = c.getDouble("guns.knockback");
        hear = c.getDouble("guns.hear-range");
        infiniteReserve = c.getBoolean("guns.infinite-reserve");
        Map<String, Spec> s = new LinkedHashMap<>();
        Map<String, Map<String, Object>> r = new LinkedHashMap<>();
        // the public list, then per-gun overrides from the private file (Bukkit returns an EMPTY section for a path
        // that only the defaults layer has once the private file has its own `guns:`, so read both layers by hand)
        for (org.bukkit.configuration.Configuration layer : new org.bukkit.configuration.Configuration[] {c.getDefaults(), c}) {
            ConfigurationSection list = layer == null ? null : layer.getConfigurationSection("guns.list");
            if (list == null) continue;
            for (String id : list.getKeys(false)) {
                ConfigurationSection one = list.getConfigurationSection(id);
                if (one == null) continue;
                Map<String, Object> v = new LinkedHashMap<>(one.getValues(false));   // nested maps (tube:, cost:) as plain maps
                v.replaceAll((k, x) -> x instanceof ConfigurationSection cs ? cs.getValues(false) : x);
                r.computeIfAbsent(id, k -> new LinkedHashMap<>()).putAll(v);
            }
        }
        r.forEach((id, m) -> s.put(id, scaled(GunMath.spec(id, m))));
        specs = s;
        raw = r;
    }

    /** guns.recoil-scale: one knob over every gun's recoil-v / recoil-h (owner 2026-12-15: all guns +30 %). */
    private Spec scaled(Spec s) {
        double k = plugin.getConfig().getDouble("guns.recoil-scale");
        return k > 0 && k != 1 ? GunMath.withMods(s, Map.of("recoil-v", k, "recoil-h", k)) : s;
    }

    Map<String, Spec> specs() {
        return specs;
    }

    /** /gun set: change one number live (the next shot uses it; clients get the new table). */
    boolean set(String gun, String key, Object value) {
        Map<String, Object> m = raw.get(gun);
        if (m == null) return false;
        m.put(key, value);
        Map<String, Spec> s = new LinkedHashMap<>(specs);
        s.put(gun, scaled(GunMath.spec(gun, m)));
        specs = s;
        for (Player p : Bukkit.getOnlinePlayers()) sendSpec(p);
        return true;
    }

    String name(String gun) {
        Map<String, Object> m = raw.get(gun);
        return m == null ? gun : String.valueOf(m.getOrDefault("name", gun));
    }

    Map<String, Object> raw(String gun) {
        return raw.getOrDefault(gun, Map.of());
    }

    String dump(String gun) {
        Map<String, Object> m = raw.get(gun);
        return m == null ? null : gun + ": " + m;
    }

    // ------------------------------------------------------------------ items

    ItemStack item(String id) {
        Spec s = specs.get(id);
        if (s == null) return null;
        ItemStack it = new ItemStack(Material.CARROT_ON_A_STICK);
        it.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("smp", "gun/" + id));
        it.setData(DataComponentTypes.MAX_STACK_SIZE, 1);
        it.unsetData(DataComponentTypes.MAX_DAMAGE);
        int dur = durability(id);
        if (dur > 0) {                                      // survival: the bar shows the wear (deathmatch: none)
            it.setData(DataComponentTypes.MAX_DAMAGE, dur);
            it.setData(DataComponentTypes.DAMAGE, 0);
        }
        it.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.itemAttributes().build());
        String name = String.valueOf(raw.get(id).getOrDefault("name", id));
        it.editMeta(m -> {
            m.itemName(Component.text(name));
            m.lore(lore(s));
            m.getPersistentDataContainer().set(gunKey, PersistentDataType.STRING, id);
            m.getPersistentDataContainer().set(magKey, PersistentDataType.INTEGER, s.mag());
        });
        return it;
    }

    private static List<Component> lore(Spec s) {
        List<Component> l = new ArrayList<>();
        l.add(line("Damage", fmt(s.damage()) + (s.pellets() > 1 ? " × " + s.pellets() : "") + "  (head ×" + fmt(s.headMult()) + ")"));
        l.add(line("Fire rate", s.rpm() + " rpm" + (s.auto() ? ", automatic" : "")));
        l.add(line("Magazine", s.mag() + "  ·  " + s.ammo() + " ammo"));
        l.add(line("Armour piercing", Math.round(s.pen() * 100) + "%"));
        return l;
    }

    private static Component line(String k, String v) {
        return Component.text(k + ": ", NamedTextColor.GRAY).append(Component.text(v, NamedTextColor.WHITE))
                .decoration(TextDecoration.ITALIC, false);
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(Math.round(d * 10) / 10.0);
    }

    // ------------------------------------------------------------------ attachments (docs/GUNS-PLAN.md § Attachments)

    private Map<String, String> attachTypes = Map.of();             // id -> "type" or "extended_mag/N"
    private Map<String, String> attachVision = Map.of();            // id -> TaCZ vision mode (thermal sights)
    private Map<String, java.util.Set<String>> attachAllow = Map.of(); // our gun id -> attachment ids that fit

    /** gun-actions.yml (TaCZ's timings, written by tools/guns_pack.py): what each action takes. The client gets it too. */
    private Map<String, Map<String, Object>> actions = Map.of();
    private Map<String, Map<String, Double>> reloadTimes = Map.of();

    private void loadActions() {
        try (var in = new java.io.InputStreamReader(plugin.getResource("gun-actions.yml"), StandardCharsets.UTF_8)) {
            ConfigurationSection g = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(in).getConfigurationSection("guns");
            Map<String, Map<String, Object>> all = new HashMap<>();
            Map<String, Map<String, Double>> times = new HashMap<>();
            for (String id : g.getKeys(false)) {
                Map<String, Object> m = new LinkedHashMap<>(g.getConfigurationSection(id).getValues(false));
                Map<String, Double> t = new LinkedHashMap<>();
                ConfigurationSection r = g.getConfigurationSection(id + ".reload");
                for (String k : r.getKeys(false)) t.put(k, r.getDouble(k));
                m.put("reload", t);
                all.put(id, m);
                times.put(id, t);
            }
            actions = all;
            reloadTimes = times;
        } catch (Exception e) {
            plugin.getLogger().warning("gun-actions.yml: " + e);
        }
    }

    private void loadAttachments() {
        try (var in = new java.io.InputStreamReader(plugin.getResource("attachments.yml"), StandardCharsets.UTF_8)) {
            var y = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(in);
            Map<String, String> types = new HashMap<>();
            ConfigurationSection ts = y.getConfigurationSection("types");
            if (ts != null) for (String k : ts.getKeys(false)) types.put(k, ts.getString(k));
            Map<String, java.util.Set<String>> allow = new HashMap<>();
            ConfigurationSection as = y.getConfigurationSection("allow");
            if (as != null) for (String k : as.getKeys(false)) allow.put(k, new java.util.HashSet<>(as.getStringList(k)));
            Map<String, String> vision = new HashMap<>();
            ConfigurationSection vs = y.getConfigurationSection("vision");
            if (vs != null) for (String k : vs.getKeys(false)) vision.put(k, vs.getString(k));
            attachTypes = types;
            attachAllow = allow;
            attachVision = vision;
        } catch (Exception e) {
            plugin.getLogger().warning("attachments.yml: " + e);
        }
    }

    /** TaCZ's vision mode of an optic ("THERMAL_WHITE_HOT", ...), null for an ordinary lens. */
    String attachVision(String id) {
        return attachVision.get(id);
    }

    /** "scope", "muzzle", ... for an attachment id (null: unknown). */
    String attachType(String id) {
        String t = attachTypes.get(id);
        return t == null ? null : t.contains("/") ? t.substring(0, t.indexOf('/')) : t;
    }

    boolean fits(String gun, String id) {
        return attachAllow.getOrDefault(gun, java.util.Set.of()).contains(id);
    }

    java.util.Set<String> fitting(String gun) {
        return attachAllow.getOrDefault(gun, java.util.Set.of());
    }

    /** Multipliers of one attachment: config guns.attachments.ids.<id>, else its kind's. */
    Map<String, Double> mods(String id) {
        String t = attachTypes.get(id);
        if (t == null) return Map.of();
        var c = plugin.settings().merged();
        ConfigurationSection s = c.getConfigurationSection("guns.attachments.ids." + id);
        if (s == null || s.getKeys(false).isEmpty())
            s = c.getConfigurationSection("guns.attachments.kinds." + GunMath.kind(id, t));
        if ((s == null || s.getKeys(false).isEmpty()) && c.getDefaults() != null)
            s = c.getDefaults().getConfigurationSection("guns.attachments.kinds." + GunMath.kind(id, t));
        Map<String, Double> m = new HashMap<>();
        if (s != null) for (String k : s.getKeys(false)) m.put(k, s.getDouble(k));
        return m;
    }

    private Map<String, Double> modsOf(ItemStack it) {
        List<Map<String, Double>> all = new ArrayList<>();
        for (String part : attachments(it).split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) all.add(mods(part.substring(eq + 1)));
        }
        return GunMath.combine(all);
    }

    /** The gun as this item has it: base numbers x its attachments. */
    Spec spec(String gun, ItemStack it) {
        Spec s = specs.get(gun);
        return s == null || it == null ? s : GunMath.withMods(s, modsOf(it));
    }

    /** A silencer on the muzzle (muzzle_silencer_*): TaCZ's silenced 3p sound, on top of the shorter hearing range. */
    boolean silenced(ItemStack it) {
        String mz = AttachMenu.parse(attachments(it)).get("muzzle");
        return mz != null && mz.contains("silencer");
    }

    /** The gun's attachments, "type=id;type=id" (docs/GUNS-PLAN.md § Attachments). */
    String attachments(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return "";
        String s = it.getItemMeta().getPersistentDataContainer().get(attachKey, PersistentDataType.STRING);
        return s == null ? "" : s;
    }

    void setAttachments(ItemStack it, String value) {
        it.editMeta(m -> {
            if (value == null || value.isEmpty()) m.getPersistentDataContainer().remove(attachKey);
            else m.getPersistentDataContainer().set(attachKey, PersistentDataType.STRING, value);
        });
    }

    /** Thermal sights' one-time hint (owner 2026-12-21): the first time a gun with one is in hand. */
    void thermalHint(Player p, ItemStack it) {
        if (gunOf(it) == null || plugin.hints().seen(p, "thermal")) return;
        String optic = AttachMenu.parse(attachments(it)).get("scope");
        if (optic != null && AttachMenu.thermal(attachVision(optic)) != null) plugin.hints().offer(p, "thermal");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHeldThermal(org.bukkit.event.player.PlayerItemHeldEvent e) {
        thermalHint(e.getPlayer(), e.getPlayer().getInventory().getItem(e.getNewSlot()));
    }

    String gunOf(ItemStack it) {
        if (it == null || it.getType() != Material.CARROT_ON_A_STICK || !it.hasItemMeta()) return null;
        String id = it.getItemMeta().getPersistentDataContainer().get(gunKey, PersistentDataType.STRING);
        return id != null && specs.containsKey(id) ? id : null;
    }

    boolean isGun(ItemStack it) {
        return gunOf(it) != null;
    }

    private int mag(ItemStack it) {
        Integer v = it.getItemMeta().getPersistentDataContainer().get(magKey, PersistentDataType.INTEGER);
        return v == null ? 0 : v;
    }

    private void setMag(ItemStack it, int n) {
        it.editMeta(m -> m.getPersistentDataContainer().set(magKey, PersistentDataType.INTEGER, n));
    }

    /** Rounds the player could load: infinite on the fps server (and in creative); in survival, their ammo items. */
    private int reserve(Player p, Spec s) {
        if (infiniteReserve || p.getGameMode() == GameMode.CREATIVE) return 999;
        int n = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) if (s.ammo().equals(ammoOf(it))) n += it.getAmount();
        return n;
    }

    private void takeReserve(Player p, Spec s, int n) {
        if (infiniteReserve || p.getGameMode() == GameMode.CREATIVE) return;
        // slot by slot: rewriting the whole inventory would detach the held gun the caller is about to update
        var inv = p.getInventory();
        for (int i = 0; i < inv.getStorageContents().length && n > 0; i++) {
            ItemStack it = inv.getItem(i);
            if (!s.ammo().equals(ammoOf(it))) continue;
            int take = Math.min(n, it.getAmount());
            it.setAmount(it.getAmount() - take);
            inv.setItem(i, it.getAmount() > 0 ? it : null);
            n -= take;
        }
    }

    // ------------------------------------------------------------------ ammo items

    String ammoOf(ItemStack it) {
        if (it == null || it.getType() != Material.IRON_NUGGET || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(ammoKey, PersistentDataType.STRING);
    }

    boolean isAmmo(ItemStack it) {
        return ammoOf(it) != null;
    }

    ItemStack ammo(String kind, int n) {
        var c = plugin.settings().merged();
        String set = c.getString("guns.ammo." + kind + ".name");    // no inline default: it would skip the shipped layer
        String name = set != null ? set : kind + " rounds";
        ItemStack it = new ItemStack(Material.IRON_NUGGET, Math.max(1, Math.min(64, n)));
        it.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("smp", "ammo/" + kind));
        it.editMeta(m -> {
            m.itemName(Component.text(name));
            m.lore(List.of(line("Ammo for", ammoUsers(kind))));   // "ammo" is the word every other text uses: the recipe book searches name + lore
            m.getPersistentDataContainer().set(ammoKey, PersistentDataType.STRING, kind);
        });
        return it;
    }

    private String ammoUsers(String kind) {
        List<String> names = new ArrayList<>();
        for (Spec s : specs.values()) if (s.ammo().equals(kind) && !s.tier().equals("dm")) names.add(name(s.id()));
        return names.size() > 4 ? String.join(", ", names.subList(0, 4)) + " +" + (names.size() - 4) : String.join(", ", names);
    }

    private static final String[] AMMO_KINDS = {"pistol", "rifle", "shell", "sniper"};

    /** The ammo recipes in everyone's recipe book (custom recipes aren't discovered by themselves): how a player who
     *  just made a gun finds out how its rounds are made, without the wiki. */
    private void discoverAmmo(Player p) {
        if (!survival()) return;
        List<NamespacedKey> keys = new ArrayList<>();
        for (String kind : AMMO_KINDS) {
            NamespacedKey k = new NamespacedKey(plugin, "ammo_" + kind);
            if (Bukkit.getRecipe(k) != null) keys.add(k);
        }
        p.discoverRecipes(keys);
    }

    /** Shapeless recipes from config `guns.ammo.<kind>.recipe` (survival servers only). */
    private void addAmmoRecipes() {
        var c = plugin.settings().merged();
        for (String kind : AMMO_KINDS) {
            int yield = c.getInt("guns.ammo." + kind + ".yield");
            List<String> mats = c.getStringList("guns.ammo." + kind + ".recipe");
            if (yield <= 0 || mats.isEmpty()) continue;
            NamespacedKey key = new NamespacedKey(plugin, "ammo_" + kind);
            Bukkit.removeRecipe(key);
            org.bukkit.inventory.ShapelessRecipe r = new org.bukkit.inventory.ShapelessRecipe(key, ammo(kind, yield));
            for (String m : mats) {
                Material mat = Material.matchMaterial(m);
                if (mat != null) r.addIngredient(mat);
            }
            Bukkit.addRecipe(r);
        }
        for (Player p : Bukkit.getOnlinePlayers()) discoverAmmo(p);     // a /reload or a late enable: those already on
    }

    // ------------------------------------------------------------------ lag compensation

    /** Every tick: each player's box, kept for a second. */
    private void record() {
        tick++;
        if (!on()) return;
        if (!reloads.isEmpty()) endLostReloads();
        boolean sync = tick % 5 == 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            BoundingBox[] h = history.computeIfAbsent(p.getUniqueId(), k -> new BoundingBox[20]);
            h[tick % 20] = p.getBoundingBox();
            if (sync) syncAmmo(p);
        }
    }

    /** What each client was last told (held slot, gun, magazine, reserve): resend when it changed by any route (a
     *  pickup into the held slot, a command, a refused shot). Cheap: one PDC read per player every 5 ticks. */
    private final Map<UUID, String> told = new HashMap<>();

    private void syncAmmo(Player p) {
        ItemStack it = p.getInventory().getItemInMainHand();
        String id = gunOf(it);
        String now = id == null ? "" : p.getInventory().getHeldItemSlot() + "/" + id + "/" + mag(it) + "/" + reserve(p, specs.get(id))
                + "/" + attachments(it);
        String before = told.put(p.getUniqueId(), now);
        if (now.equals(before)) return;
        if (id != null) {
            sendHeld(p, id, it);
            sendAmmo(p);
        }
    }

    private BoundingBox rewound(LivingEntity e, int ticks) {
        if (e instanceof Player p && ticks > 0) {
            BoundingBox[] h = history.get(p.getUniqueId());
            BoundingBox b = h == null ? null : h[Math.floorMod(tick - ticks, 20)];
            if (b != null) return b.clone();
        }
        return e.getBoundingBox();
    }

    // ------------------------------------------------------------------ protocol

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] data) {
        if (!CHANNEL.equals(channel) || !on()) return;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            switch (in.readByte()) {
                case 0 -> {
                    in.readInt();
                    told.remove(p.getUniqueId());   // a fresh client: the next sync tells it everything
                    counted.remove(p.getUniqueId());
                    sendSpec(p);
                    sendAmmo(p);
                }
                case 1 -> shoot(p, in.readInt(), in.readUTF(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readFloat(), in.readFloat(), in.readByte() != 0, in.readInt());
                case 2 -> reload(p, in.readUTF());
                case 3 -> cutReload(p, in.readUTF());
                default -> {
                }
            }
        } catch (IOException e) {
            plugin.getLogger().fine("smp:gun from " + p.getName() + ": " + e);
        }
    }

    private void send(Player p, byte[] data) {
        p.sendPluginMessage(plugin, CHANNEL, data);
    }

    void sendSpec(Player p) {
        Map<String, Object> guns = new LinkedHashMap<>();
        for (Spec s : specs.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", String.valueOf(raw.get(s.id()).getOrDefault("name", s.id())));
            m.put("rpm", s.rpm());
            m.put("auto", s.auto());
            m.put("mag", s.mag());
            m.put("pellets", s.pellets());
            m.put("recoil_v", s.recoilV());
            m.put("recoil_h", s.recoilH());
            m.put("spread_hip", s.spreadHip());
            m.put("spread_ads", s.spreadAds());
            m.put("zoom", s.zoom());
            m.put("actions", actions.getOrDefault(s.id(), Map.of()));
            guns.put(s.id(), m);
        }
        byte[] json = new com.google.gson.Gson().toJson(Map.of("guns", guns)).getBytes(StandardCharsets.UTF_8);
        msg(p, o -> {
            o.writeByte(0);
            o.writeInt(json.length);
            o.write(json);
        });
    }

    /** 7 HELD(utf gun, int n, json): the held gun's numbers with its attachments (the client's recoil, mag size, ...). */
    private void sendHeld(Player p, String gun, ItemStack it) {
        Spec s = spec(gun, it);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mag", s.mag());
        m.put("recoil_v", s.recoilV());
        m.put("recoil_h", s.recoilH());
        m.put("spread_hip", s.spreadHip());
        m.put("spread_ads", s.spreadAds());
        byte[] json = new com.google.gson.Gson().toJson(m).getBytes(StandardCharsets.UTF_8);
        msg(p, o -> {
            o.writeByte(7);
            o.writeUTF(gun);
            o.writeInt(json.length);
            o.write(json);
        });
    }

    /** Per player since their client's HELLO: {the last SHOOT's number, rounds reloaded}. AMMO carries both, so the
     *  client can tell which of its own predicted shots and reload steps a count already includes. */
    private final Map<UUID, int[]> counted = new HashMap<>();

    /** The held gun's magazine + reserve (after a switch, a shot the server refused, a reload). */
    void sendAmmo(Player p) {
        ItemStack it = p.getInventory().getItemInMainHand();
        String id = gunOf(it);
        if (id == null) return;
        Spec s = spec(id, it);
        int mag = mag(it), res = reserve(p, s);
        msg(p, o -> {
            o.writeByte(2);
            o.writeUTF(id);
            o.writeInt(mag);
            o.writeInt(res);
            int[] c = counted.getOrDefault(p.getUniqueId(), new int[2]);
            o.writeInt(c[0]);
            o.writeInt(c[1]);
        });
    }

    /** 6 FLASH(float strength 0..1): a flashbang's white-out + ringing on that player's screen (Grenades). */
    void sendFlash(Player p, float strength) {
        msg(p, o -> {
            o.writeByte(6);
            o.writeFloat(strength);
        });
    }

    double bossMultiplier() {
        return bossMult;
    }

    private interface Writer {
        void write(DataOutputStream o) throws IOException;
    }

    private void msg(Player p, Writer w) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            w.write(new DataOutputStream(b));
            send(p, b.toByteArray());
        } catch (IOException e) {
            plugin.getLogger().warning("smp:gun: " + e);
        }
    }

    // ------------------------------------------------------------------ shooting

    private boolean eyeNear(Location eye, double ex, double ey, double ez, double slack) {
        return GunMath.eyeNear(ex, ey, ez, eye.getX(), eye.getY(), eye.getZ(), eyeTol + slack);
    }

    /**
     * Where the bullet starts: the eye the client fired from (already within guns.eye-tolerance of ours), unless a
     * block stands between our eye and it. Then it starts at ours. An honest client's eye is where the server has it,
     * or a moment away along a path the player really moved (a pose change, a ride): nothing in between. A modified
     * client could claim an eye on the far side of a one-block wall and shoot whoever stood behind it (hard-test
     * phase 2026-12-22). Not refused: a shot that was honest after all (a ride round a corner) still fires.
     */
    private Location origin(Player p, double ex, double ey, double ez) {
        Location ours = p.getEyeLocation();
        Vector to = new Vector(ex - ours.getX(), ey - ours.getY(), ez - ours.getZ());
        double d = to.length();
        Location claimed = new Location(p.getWorld(), ex, ey, ez);
        if (d < 1e-3) return claimed;
        RayTraceResult wall = p.getWorld().rayTraceBlocks(ours, to.multiply(1 / d), d, FluidCollisionMode.NEVER, true);
        if (wall == null) return claimed;
        log(p, Map.of("event", "eye-behind-a-block", "off", d));
        return new Location(p.getWorld(), ours.getX(), ours.getY(), ours.getZ());
    }

    private void shoot(Player p, int seq, String gun, double ex, double ey, double ez, float yaw, float pitch,
                       boolean aiming, int clientSeed) {
        ItemStack it = p.getInventory().getItemInMainHand();
        thermalHint(p, it);
        Spec s = spec(gun, it);
        String refused = null;
        long now = plugin.clock().millis();
        counted.computeIfAbsent(p.getUniqueId(), k -> new int[2])[0] = seq;
        dropStaleReload(p, gun);
        if (reloads.containsKey(p.getUniqueId())) feed(p, now - reloads.get(p.getUniqueId()).at() + RELOAD_SLACK_MS);
        if (s == null || !gun.equals(gunOf(it))) refused = "not-held";
        else if (p.isDead() || p.getGameMode() == GameMode.SPECTATOR) refused = "dead";
        else if (stillReloading(p, now)) refused = "reloading";
        else if (mag(it) <= 0) refused = "empty";
        else if (worn(it)) refused = "worn";
        else if (!mayShoot.test(p)) refused = "not-allowed";
        else if (!GunMath.aimPlausible(yaw, pitch, p.getYaw(), p.getPitch(), aimTol)) refused = "aim";
        else if (!eyeNear(p.getEyeLocation(), ex, ey, ez, carSlack(p))) refused = "eye";   // (a passenger's eye lags by the ride)
        Map<String, Object> rate = Map.of();                      // for the log: how early the shot was
        if (refused == null) {
            Bucket was = buckets.getOrDefault(p.getUniqueId(), Bucket.fresh(now - s.intervalMs()));
            Bucket b = was.shoot(s, now, burst, burstMs);
            buckets.put(p.getUniqueId(), b);
            if (!b.ok()) {
                refused = "rate";
                rate = Map.of("gap", now - was.at(), "interval", s.intervalMs(), "had", was.tokens());
            }
        }
        if (refused != null) {
            Map<String, Object> l = new LinkedHashMap<>(Map.of("event", "refused", "why", refused, "seq", seq));
            l.putAll(rate);
            log(p, l);
            confirm(p, seq, (byte) 0, 0);
            sendAmmo(p);
            return;
        }
        cancelReload(p);                                          // (its last moments, see RELOAD_SLACK_MS)
        setMag(it, mag(it) - 1);
        // the server picks the spread (a client choosing its own seed could pick a perfect one)
        long seed = ThreadLocalRandom.current().nextLong();
        double spread = aiming ? s.spreadAds() : s.spreadHip();
        if (p.isSprinting() || !p.isOnGround()) spread = Math.max(spread, s.spreadHip()) * 1.5;
        Location eye = origin(p, ex, ey, ez);
        int rewind = GunMath.rewindTicks(p.getPing(), rewindCap);
        byte best = 0;
        float total = 0;
        Vector tracerEnd = null;
        Map<LivingEntity, double[]> hits = new LinkedHashMap<>();   // victim -> {damage, head?}
        for (int i = 0; i < Math.max(1, s.pellets()); i++) {
            double[] d = GunMath.direction(yaw, pitch, spread, seed, i);
            Vector dir = new Vector(d[0], d[1], d[2]);
            Hit h = trace(p, eye, dir, s.range(), rewind);
            if (tracerEnd == null) {
                double d0 = h != null ? h.dist : blockDist(eye, dir, s.range());
                tracerEnd = eye.toVector().add(dir.clone().multiply(d0));
            }
            if (h == null && carHit != null) {                    // the hull of a car (docs/CARS-PLAN.md § Damage and repair)
                double dmg = GunMath.damage(s, armour, new Target(0, 0, 0, 0, false), (double) carHit[1], false, bossMult);
                plugin.cars().hurt((SurvivalCars.Live) carHit[0], dmg, "bullet", p);
                impact(eye, dir, (double) carHit[1] + 0.3);
                if (best == 0) best = 1;
                log(p, Map.of("event", "hit-car", "seq", seq, "gun", gun, "damage", dmg));
                continue;
            }
            if (h == null) {
                org.bukkit.block.Block on = impact(eye, dir, s.range());
                if (on != null && plugin.bases() != null) plugin.bases().turrets().hurt(p, on, GunMath.damage(s, armour, Target.BARE, on.getLocation().add(0.5, 0.5, 0.5).distance(eye), false, bossMult), "gun");
                continue;
            }
            if (plugin.friendFire().stops(h.victim, p.getUniqueId(), "gun")) continue;   // a friend: the bullet stops there, nothing else
            blood(eye.clone().add(dir.clone().multiply(h.dist)));
            Target t = target(h.victim);
            double dmg = GunMath.damage(s, armour, t, h.dist, h.head, bossMult);
            double[] acc = hits.computeIfAbsent(h.victim, k -> new double[2]);
            acc[0] += dmg;
            if (h.head) acc[1] = 1;
        }
        for (Map.Entry<LivingEntity, double[]> e : hits.entrySet()) {
            LivingEntity v = e.getKey();
            if (v instanceof Wither w && w.getHealth() <= w.getAttribute(Attribute.MAX_HEALTH).getValue() / 2) {
                continue; // the wither's armour phase stops bullets like arrows
            }
            boolean head = e.getValue()[1] > 0;
            double dmg = e.getValue()[0];
            boolean killed = apply(p, v, dmg, it);
            if (v instanceof Player vp && !killed) msg(vp, w -> {   // HURT_FROM: the victim's red arc toward the shooter
                w.writeByte(5);
                w.writeDouble(p.getX());
                w.writeDouble(p.getZ());
            });
            total += (float) dmg;
            byte kind = killed ? (byte) 3 : head ? (byte) 2 : (byte) 1;
            if (kind > best) best = kind;
            log(p, Map.of("event", "hit", "seq", seq, "gun", gun, "victim", v.getName(), "damage", dmg, "head", head,
                    "killed", killed, "rewind", rewind));
        }
        if (hits.isEmpty()) log(p, Map.of("event", "miss", "seq", seq, "gun", gun));
        if (raw.get(gun).get("blast") instanceof Map<?, ?> blast && tracerEnd != null) {
            // launchers: the round goes off where it lands (just short of the surface, so line of sight works),
            // blocks untouched like a frag (owner rule)
            Vector back = tracerEnd.clone().subtract(eye.toVector());
            Location at = tracerEnd.clone().subtract(back.lengthSquared() > 0.09 ? back.normalize().multiply(0.3) : new Vector())
                    .toLocation(p.getWorld());
            int n = plugin.grenades().blast(p, at, num(blast.get("radius"), 4), num(blast.get("damage"), 18), 1 / 3.0);
            log(p, Map.of("event", "blast", "seq", seq, "gun", gun, "hit", n));
            if (n > 0 && best == 0) best = 1;                      // the hit marker for a splash hit
        }
        confirm(p, seq, best, total);
        hearShot(p, gun, tracerEnd);
        wear(p, it);
        noise(p, now);
    }

    // ------------------------------------------------------------------ wear + noise (survival)

    /** Shots a gun of this tier lasts before it needs the bench (config guns.durability; 0 = never wears). */
    int durability(String gun) {
        Spec s = specs.get(gun);
        return s == null || !survival() ? 0 : plugin.settings().merged().getInt("guns.durability." + s.tier());
    }

    /** Vanilla's durability bar shows the wear; at the last point the gun stops firing until repaired (never breaks). */
    boolean worn(ItemStack it) {
        Integer max = it.getData(DataComponentTypes.MAX_DAMAGE), dmg = it.getData(DataComponentTypes.DAMAGE);
        return max != null && dmg != null && dmg >= max - 1;
    }

    private void wear(Player p, ItemStack it) {
        Integer max = it.getData(DataComponentTypes.MAX_DAMAGE);
        if (max == null || p.getGameMode() == GameMode.CREATIVE) return;
        int d = Math.min(max - 1, (it.hasData(DataComponentTypes.DAMAGE) ? it.getData(DataComponentTypes.DAMAGE) : 0) + 1);
        it.setData(DataComponentTypes.DAMAGE, d);
        if (d >= max - 1) {
            plugin.messenger().send(p, "gun-worn", Messenger.Channel.ACTIONBAR);
            log(p, Map.of("event", "worn", "gun", String.valueOf(gunOf(it))));
        }
    }

    /** Has it any wear to repair? */
    boolean damaged(ItemStack it) {
        Integer dmg = it == null ? null : it.getData(DataComponentTypes.DAMAGE);
        return it != null && it.hasData(DataComponentTypes.MAX_DAMAGE) && dmg != null && dmg > 0;
    }

    /** Back to new (the bench's repair). */
    void repair(ItemStack it) {
        if (it.hasData(DataComponentTypes.MAX_DAMAGE)) it.setData(DataComponentTypes.DAMAGE, 0);
    }

    private final Map<UUID, Long> lastNoise = new HashMap<>();

    /** Gunfire is loud: idle monsters nearby come to see (once a second per shooter; survival only). */
    private void noise(Player p, long now) {
        double r = plugin.settings().merged().getDouble("guns.noise-range");
        if (r <= 0 || !survival() || now - lastNoise.getOrDefault(p.getUniqueId(), 0L) < 1000) return;
        lastNoise.put(p.getUniqueId(), now);
        int n = 0;
        for (Entity e : p.getNearbyEntities(r, r / 2, r)) {
            if (e instanceof org.bukkit.entity.Monster m && m.getTarget() == null && !(m instanceof org.bukkit.entity.Enderman)) {
                m.getPathfinder().moveTo(p.getLocation(), 1.0);
                n++;
            }
        }
        if (n > 0) log(p, Map.of("event", "noise", "drawn", n));
    }

    private record Hit(LivingEntity victim, double dist, boolean head) {}

    /** The car the last trace met before anyone (null = none): {SurvivalCars.Live, distance}. */
    private Object[] carHit;

    /** A rider's eye moves with the car while the shot is on its way. */
    private double carSlack(Player p) {
        return plugin.cars() == null ? 0 : plugin.cars().eyeSlack(p);
    }

    /** Blocks first (they cap the ray), then the nearest living thing along it (players rewound). */
    private Hit trace(Player shooter, Location eye, Vector dir, double range, int rewind) {
        World w = eye.getWorld();
        RayTraceResult block = w.rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
        double max = block == null ? range : block.getHitPosition().distance(eye.toVector());
        carHit = plugin.cars() == null ? null : plugin.cars().bullet(shooter, eye, dir, max);
        if (carHit != null) max = (double) carHit[1];
        Vector end = eye.toVector().add(dir.clone().multiply(max));
        BoundingBox sweep = BoundingBox.of(eye.toVector(), end).expand(2.5);
        Hit best = null;
        for (Entity e : w.getNearbyEntities(sweep)) {
            LivingEntity v = e instanceof EnderDragonPart part ? part.getParent() : e instanceof LivingEntity l ? l : null;
            if (v == null || v.equals(shooter) || v.isDead() || v instanceof org.bukkit.entity.ArmorStand) continue;
            if (v instanceof Player vp && (vp.getGameMode() == GameMode.SPECTATOR || vp.getGameMode() == GameMode.CREATIVE)) continue;
            if (!mayHit.test(shooter, v)) continue;
            if (v instanceof Player vp && plugin.cars() != null && plugin.cars().shielded(vp)) continue;   // the car takes it
            BoundingBox box = e instanceof EnderDragonPart ? e.getBoundingBox() : rewound(v, rewind);
            box.expand(0.05);
            double t = GunMath.rayBox(eye.getX(), eye.getY(), eye.getZ(), dir.getX(), dir.getY(), dir.getZ(),
                    box.getMinX(), box.getMinY(), box.getMinZ(), box.getMaxX(), box.getMaxY(), box.getMaxZ());
            if (t < 0 || t > max || (best != null && t >= best.dist)) continue;
            double hitY = eye.getY() + dir.getY() * t;
            boolean head = GunMath.head(hitY, box.getMinY(), box.getMaxY(), v instanceof Player ? headPlayer : headMob);
            best = new Hit(v, t, head);
        }
        if (best != null) carHit = null;
        return best;
    }

    /** Where a bullet that hit no one stopped: a puff of that block's dust + its hit sound (everyone nearby sees it). */
    private org.bukkit.block.Block impact(Location eye, Vector dir, double range) {
        RayTraceResult r = eye.getWorld().rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
        if (r == null || r.getHitBlock() == null) return null;
        if (plugin.bases() != null && plugin.bases().turrets().at(r.getHitBlock()) != null) return r.getHitBlock();   // (sparks of its own; a hole would hang in the air)
        Location at = r.getHitPosition().toLocation(eye.getWorld());
        if (r.getHitBlockFace() != null) at.add(r.getHitBlockFace().getDirection().multiply(0.05));
        var data = r.getHitBlock().getBlockData();
        eye.getWorld().spawnParticle(org.bukkit.Particle.BLOCK, at, 10, 0.05, 0.05, 0.05, 0.15, data);
        if (r.getHitBlockFace() != null) {          // IMPACT: the client draws the spark, the dust and the hole
            int face = switch (r.getHitBlockFace()) {
                case DOWN -> 0; case UP -> 1; case NORTH -> 2; case SOUTH -> 3; case WEST -> 4; default -> 5;
            };
            for (Player o : eye.getWorld().getPlayers()) {
                if (o.getLocation().distanceSquared(at) > 96 * 96) continue;
                msg(o, w -> {
                    w.writeByte(8);
                    w.writeDouble(at.getX());
                    w.writeDouble(at.getY());
                    w.writeDouble(at.getZ());
                    w.writeByte(face);
                });
            }
        }
        eye.getWorld().playSound(at, data.getSoundGroup().getHitSound(), SoundCategory.BLOCKS, 0.6f, 1.3f);
        return r.getHitBlock();
    }

    // ------------------------------------------------------------------ base turrets (BaseTurrets): nobody's shots
    /** What this one's armour lets through of so much bullet damage. */
    double soften(LivingEntity v, double dmg, double pen) { return dmg * GunMath.armourFactor(armour, target(v), pen); }

    /** The hit itself, with nobody behind it: no kill credit, no fight, no friend's fire. */
    void turretHit(LivingEntity v, double dmg) {
        int before = v.getNoDamageTicks();
        v.setNoDamageTicks(0);
        inShot = true;
        try {
            v.damage(dmg, DamageSource.builder(DamageType.ARROW).build());
        } finally {
            inShot = false;
        }
        if (!v.isDead()) v.setNoDamageTicks(Math.min(before, v.getMaximumNoDamageTicks()));
        blood(v.getLocation().add(0, v.getHeight() * 0.6, 0));
    }

    /** Sound and tracer of a shot that left this head, for everybody this near. */
    void turretShot(Entity head, Vector end, double range) {
        String snd = plugin.settings().merged().getString("bases.turret.sound");
        for (Player o : head.getWorld().getPlayers()) {
            if (o.getLocation().distanceSquared(head.getLocation()) > range * range) continue;
            if (snd != null) o.playSound(head.getLocation(), snd, SoundCategory.BLOCKS, 1.5f, 1.25f);
            if (head.getTrackedBy().contains(o)) msg(o, w -> {
                w.writeByte(3);
                w.writeInt(head.getEntityId());
                w.writeUTF("turret");
                w.writeDouble(end.getX());
                w.writeDouble(end.getY());
                w.writeDouble(end.getZ());
            });
        }
    }

    /** The red arc on somebody's screen: from over there. */
    void from(Player v, Location at) {
        msg(v, w -> {
            w.writeByte(5);
            w.writeDouble(at.getX());
            w.writeDouble(at.getZ());
        });
    }

    /** A hit on someone: a small red burst where the bullet went in. */
    private static void blood(Location at) {
        at.getWorld().spawnParticle(org.bukkit.Particle.DUST, at, 8, 0.08, 0.08, 0.08, 0,
                new org.bukkit.Particle.DustOptions(org.bukkit.Color.fromRGB(150, 10, 10), 1.1f));
    }

    private Target target(LivingEntity v) {
        AttributeInstance a = v.getAttribute(Attribute.ARMOR), t = v.getAttribute(Attribute.ARMOR_TOUGHNESS);
        int prot = 0, proj = 0;
        if (v.getEquipment() != null) {
            for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                ItemStack piece = v.getEquipment().getItem(slot);
                if (piece == null || piece.isEmpty()) continue;
                prot += piece.getEnchantmentLevel(Enchantment.PROTECTION);
                proj += piece.getEnchantmentLevel(Enchantment.PROJECTILE_PROTECTION);
            }
        }
        boolean boss = v instanceof Wither || v instanceof EnderDragon || v instanceof Warden || v instanceof ElderGuardian;
        return new Target(a == null ? 0 : a.getValue(), t == null ? 0 : t.getValue(), prot, proj, boss);
    }

    /** Deals a bullet's damage (already through our armour model). True when it killed. */
    private boolean apply(Player shooter, LivingEntity v, double dmg, ItemStack gun) {
        int before = v.getNoDamageTicks();
        v.setNoDamageTicks(0);   // bullets aren't swings: no hurt cooldown between them
        DamageSource src = DamageSource.builder(DamageType.ARROW).withCausingEntity(shooter).withDirectEntity(shooter)
                .withDamageLocation(v.getLocation()).build();
        inShot = true;
        try {
            v.damage(dmg, src);
        } finally {
            inShot = false;
        }
        boolean killed = v.isDead() || v.getHealth() <= 0;
        if (!killed) v.setNoDamageTicks(Math.min(before, v.getMaximumNoDamageTicks()));
        if (killed && v instanceof Player victim) onKill.accept(shooter, victim);
        return killed;
    }

    /** A bullet's damage event: our number stands. Vanilla armour and Protection come out (GunMath already did both),
     *  Resistance and absorption keep working, totems too. Runs after Combat (which skips bullets). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBulletDamage(EntityDamageEvent e) {
        if (!inShot || !(e.getEntity() instanceof LivingEntity v)) return;
        double pre = get(e, DamageModifier.BASE);
        CombatMath.Chain vanilla = new CombatMath.Chain(get(e, DamageModifier.ARMOR), get(e, DamageModifier.RESISTANCE), 0, 0);
        CombatMath.Chain c = CombatMath.rechain(pre, vanilla, 0, v.getAbsorptionAmount());
        set(e, DamageModifier.ARMOR, 0);
        set(e, DamageModifier.MAGIC, 0);
        set(e, DamageModifier.RESISTANCE, c.resistance());
        set(e, DamageModifier.ABSORPTION, c.absorption());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onBulletKnockback(EntityKnockbackByEntityEvent e) {
        if (inShot) e.setKnockback(e.getKnockback().multiply(knockback));
    }

    private static double get(EntityDamageEvent e, DamageModifier m) {
        return e.isApplicable(m) ? e.getDamage(m) : 0;
    }

    @SuppressWarnings("deprecation")
    private static void set(EntityDamageEvent e, DamageModifier m, double v) {
        if (e.isApplicable(m)) e.setDamage(m, v);
    }

    private void confirm(Player p, int seq, byte kind, float dmg) {
        msg(p, o -> {
            o.writeByte(1);
            o.writeInt(seq);
            o.writeByte(kind);
            o.writeFloat(dmg);
        });
    }

    /** Everyone else in earshot hears the shot (the shooter's client already played its own 1st-person sound). */
    private void hearShot(Player shooter, String gun, Vector end) {
        Object snd = raw.get(gun).get("sound-3p");
        if (snd != null && silenced(shooter.getInventory().getItemInMainHand())) {
            snd = String.valueOf(snd).replace("_shoot_3p", "_silence_3p");   // every gun a silencer fits has both (test_configs)
        }
        Location at = shooter.getLocation();
        double range = hear * modsOf(shooter.getInventory().getItemInMainHand()).getOrDefault("hear-range", 1.0);   // silencers
        float volume = (float) (range / 16.0);   // a sound's range is 16 × volume blocks
        List<String> heard = new ArrayList<>();
        if (end != null) tracer(shooter, shooter, gun, end);   // your own: just the path
        for (Player o : shooter.getWorld().getPlayers()) {
            if (o.equals(shooter) || o.getLocation().distanceSquared(at) > range * range) continue;
            heard.add(o.getName());
            if (snd != null) o.playSound(at, String.valueOf(snd), SoundCategory.PLAYERS, volume, 1f);
            if (end != null) tracer(o, shooter, gun, end);
        }
        plugin.testHooks().log("SMPGUN", Map.of("event", "heard", "player", shooter.getName(), "gun", gun,
                "sound", String.valueOf(snd), "range", Math.round(range), "by", heard));
    }

    /** REMOTE_SHOT: the client draws the tracer (+ the near miss). */
    private void tracer(Player to, Player shooter, String gun, Vector end) {
        msg(to, w -> {
            w.writeByte(3);
            w.writeInt(shooter.getEntityId());
            w.writeUTF(gun);
            w.writeDouble(end.getX());
            w.writeDouble(end.getY());
            w.writeDouble(end.getZ());
        });
    }

    private static double num(Object o, double def) {
        return o instanceof Number n ? n.doubleValue() : def;
    }

    private static double blockDist(Location eye, Vector dir, double range) {
        RayTraceResult r = eye.getWorld().rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
        return r == null ? range : r.getHitPosition().distance(eye.toVector());
    }

    // ------------------------------------------------------------------ reloading

    private ReloadPlan plan(Player p, String gun, ItemStack it, Spec s) {
        int level = 0;
        for (String part : attachments(it).split(";")) {
            String t = attachTypes.getOrDefault(part.substring(part.indexOf('=') + 1), "");
            if (t.startsWith("extended_mag/")) level = Integer.parseInt(t.substring(13));
        }
        return ReloadPlan.of(reloadTimes.getOrDefault(gun, Map.of()), mag(it), s.mag(), reserve(p, s), level,
                AttachMenu.parse(attachments(it)).containsKey("scope"));
    }

    private void reload(Player p, String gun) {
        ItemStack it = p.getInventory().getItemInMainHand();
        Spec s = spec(gun, it);
        long now = plugin.clock().millis();
        dropStaleReload(p, gun);
        if (s == null || !gun.equals(gunOf(it)) || stillReloading(p, now)) return;
        cancelReload(p);
        ReloadPlan plan = plan(p, gun, it, s);
        if (plan == null) {
            sendAmmo(p);
            if (mag(it) < s.mag() && reserve(p, s) == 0) outOfAmmo(p, s, now);
            return;
        }
        int slot = p.getInventory().getHeldItemSlot();
        int[] tasks = new int[plan.at.length + 1];
        for (int i = 0; i < plan.at.length; i++) {
            long due = plan.at[i];
            tasks[i] = later(due, () -> feed(p, due));
        }
        tasks[plan.at.length] = later(plan.end, () -> finishReload(p, gun));
        reloads.put(p.getUniqueId(), new Reload(gun, slot, tasks, plan, now, new int[1]));
        log(p, Map.of("event", "reload", "gun", gun, "ms", plan.end, "rounds", java.util.Arrays.stream(plan.rounds).sum(),
                "steps", plan.at.length));
    }

    private final Map<UUID, Long> toldEmpty = new HashMap<>();

    /** R with nothing left to load did nothing at all: say what is missing (at most every 5 s). */
    private void outOfAmmo(Player p, Spec s, long now) {
        Long last = toldEmpty.get(p.getUniqueId());
        if (last != null && now - last < 5000) return;
        toldEmpty.put(p.getUniqueId(), now);
        plugin.messenger().send(p, survival() ? "gun-no-ammo" : "gun-no-ammo-arena", Messenger.Channel.ACTIONBAR, net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component("ammo",
                ammo(s.ammo(), 1).effectiveName().color(null)));    // (the line's own colour, not an item's white)
    }

    private int later(long ms, Runnable r) {
        return Bukkit.getScheduler().runTaskLater(plugin, r, Math.max(1, Math.round(ms / 50.0))).getTaskId();
    }

    /** Not yet allowed to fire: everything but the last moments of the reload. */
    private boolean stillReloading(Player p, long now) {
        Reload r = reloads.get(p.getUniqueId());
        return r != null && now - r.at() < r.plan().end - RELOAD_SLACK_MS;
    }

    /**
     * Rounds from the inventory into the gun, every step up to `elapsed` that isn't in yet: from here they stay in,
     * whatever happens next (a swap, a shot). A shot asks too, so a server that runs late doesn't call a loaded gun empty.
     */
    private void feed(Player p, long elapsed) {
        Reload r = reloads.get(p.getUniqueId());
        if (r == null || !p.isOnline() || p.getInventory().getHeldItemSlot() != r.slot()) return;
        ItemStack it = p.getInventory().getItemInMainHand();
        Spec s = spec(r.gun(), it);
        if (s == null || !r.gun().equals(gunOf(it))) return;
        for (; r.fed()[0] < r.plan().at.length && r.plan().at[r.fed()[0]] <= elapsed; r.fed()[0]++) {
            int got = Math.min(Math.min(r.plan().rounds[r.fed()[0]], s.mag() - mag(it)), reserve(p, s));
            if (got <= 0) continue;
            takeReserve(p, s, got);
            setMag(it, mag(it) + got);
            counted.computeIfAbsent(p.getUniqueId(), k -> new int[2])[1] += got;
            sendAmmo(p);
            log(p, Map.of("event", "round-in", "gun", r.gun(), "mag", mag(it), "rounds", got));
        }
    }

    private void finishReload(Player p, String gun) {
        if (reloads.remove(p.getUniqueId()) == null || !p.isOnline()) return;
        ItemStack it = p.getInventory().getItemInMainHand();
        if (gun.equals(gunOf(it))) log(p, Map.of("event", "reloaded", "gun", gun, "mag", mag(it)));
    }

    /** The trigger during a shell-by-shell reload: no more shells, the closing movement, then it may fire. */
    private void cutReload(Player p, String gun) {
        Reload r = reloads.get(p.getUniqueId());
        ItemStack it = p.getInventory().getItemInMainHand();
        long now = plugin.clock().millis();
        // (the gun may have left the hand in this very tick, by an inventory click: an empty hand has no magazine to read)
        if (r == null || !r.gun().equals(gun) || !r.gun().equals(gunOf(it)) || !r.plan().tube || mag(it) <= 0
                || now - r.at() >= r.plan().finishing) return;
        feed(p, now - r.at());
        cancelReload(p);
        ReloadPlan cut = r.plan().cut(now - r.at());
        int task = later(cut.end - cut.finishing, () -> finishReload(p, gun));
        reloads.put(p.getUniqueId(), new Reload(gun, r.slot(), new int[] {task}, cut, r.at(), r.fed()));
        log(p, Map.of("event", "reload-interrupted", "gun", gun, "mag", mag(it)));
    }

    /**
     * A reload belongs to one gun in one slot. If that gun isn't what's in hand any more (dropped, cleared, swapped by
     * a command or an inventory click: no held-slot change), the reload is over: it must not block the gun now held
     * (found by the all-guns e2e: a Kar98 reload kept the next gun from firing for 5 s).
     */
    private void dropStaleReload(Player p, String gun) {
        Reload r = reloads.get(p.getUniqueId());
        if (r != null && (!r.gun().equals(gun) || r.slot() != p.getInventory().getHeldItemSlot()
                || !r.gun().equals(gunOf(p.getInventory().getItemInMainHand())))) cancelReload(p);
    }

    /**
     * A reload ends the moment its gun leaves the hand by any route (thrown with Q, a death, an inventory click, a
     * command), not only on a held-slot change. Otherwise it ran on unseen: a gun thrown in the middle of a long reload
     * (an LMG's takes 6-10 s) and picked up again came back into the same slot, the server went on loading it and
     * refused every shot as "reloading" until the old reload's end, while the client showed a gun ready to fire.
     */
    private void endLostReloads() {
        for (UUID id : List.copyOf(reloads.keySet())) {
            Player p = Bukkit.getPlayer(id);
            Reload r = reloads.get(id);
            if (p != null && !p.isDead() && p.getInventory().getHeldItemSlot() == r.slot()
                    && r.gun().equals(gunOf(p.getInventory().getItemInMainHand()))) continue;
            for (int task : reloads.remove(id).tasks()) Bukkit.getScheduler().cancelTask(task);
            if (p != null) log(p, Map.of("event", "reload-lost", "gun", r.gun()));
        }
    }

    private void cancelReload(Player p) {
        Reload r = reloads.remove(p.getUniqueId());
        if (r != null) for (int task : r.tasks()) Bukkit.getScheduler().cancelTask(task);
    }

    @EventHandler
    void onHeld(PlayerItemHeldEvent e) {
        cancelReload(e.getPlayer());
        Bukkit.getScheduler().runTask(plugin, () -> sendAmmo(e.getPlayer()));
    }

    @EventHandler
    void onSwap(PlayerSwapHandItemsEvent e) {
        if (isGun(e.getOffHandItem())) {               // guns fire from the main hand only: F doesn't move one over
            e.setCancelled(true);
            return;
        }
        cancelReload(e.getPlayer());
        Bukkit.getScheduler().runTask(plugin, () -> sendAmmo(e.getPlayer()));
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        buckets.remove(e.getPlayer().getUniqueId());
        offHandOut(e.getPlayer());
        discoverAmmo(e.getPlayer());
    }

    // A gun sits on a carrot on a stick (the client's model hook). Vanilla still treats it as one in two ways a player
    // would notice: pigs follow whoever holds it, and using it on a saddled pig boosts the pig for 7 durability, which
    // on a worn gun turns it into a fishing rod. Our wear writes the damage itself, so no vanilla damage ever applies.

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onGunDamage(org.bukkit.event.player.PlayerItemDamageEvent e) {
        if (isGun(e.getItem())) {
            e.setCancelled(true);
            log(e.getPlayer(), Map.of("event", "vanilla-wear-blocked", "amount", e.getDamage()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onTempt(org.bukkit.event.entity.EntityTargetLivingEntityEvent e) {
        if (e.getReason() != org.bukkit.event.entity.EntityTargetEvent.TargetReason.TEMPT
                || !(e.getEntity() instanceof org.bukkit.entity.Pig pig) || !(e.getTarget() instanceof Player p)) return;
        var inv = p.getInventory();
        if (!isGun(inv.getItemInMainHand()) && !isGun(inv.getItemInOffHand())) return;
        if (tempts(pig, inv.getItemInMainHand()) || tempts(pig, inv.getItemInOffHand())) return;  // a real carrot too
        e.setCancelled(true);
        log(p, Map.of("event", "tempt-blocked"));
    }

    private boolean tempts(org.bukkit.entity.Pig pig, ItemStack it) {
        return it != null && !it.getType().isAir() && !isGun(it)
                && (it.getType() == Material.CARROT_ON_A_STICK || pig.isBreedItem(it));
    }

    // Off-hand: a gun there would draw as a giant flat icon and can't fire (owner 2026-12-15). Rather than filter every
    // click type (shift, number keys, drags, the off-hand key in a menu), look once the click has landed.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p) Bukkit.getScheduler().runTask(plugin, () -> offHandOut(p));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDrag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if (e.getWhoClicked() instanceof Player p) Bukkit.getScheduler().runTask(plugin, () -> offHandOut(p));
    }

    /** A gun in the off-hand goes to the main hand if that's empty, else the inventory, else swaps with the main hand. */
    void offHandOut(Player p) {
        if (!p.isOnline()) return;
        org.bukkit.inventory.PlayerInventory inv = p.getInventory();
        ItemStack off = inv.getItemInOffHand();
        if (!isGun(off)) return;
        inv.setItemInOffHand(null);
        if (inv.getItemInMainHand().getType().isAir()) {
            inv.setItemInMainHand(off);
        } else if (!inv.addItem(off).isEmpty()) {               // a full inventory
            if (isGun(inv.getItemInMainHand())) {
                p.getWorld().dropItem(p.getLocation(), off);        // two guns, no room: at their feet, never lost
            } else {
                inv.setItemInOffHand(inv.getItemInMainHand());
                inv.setItemInMainHand(off);
            }
        }
        plugin.testHooks().log("SMPGUN", Map.of("event", "offhand-out", "player", p.getName()));
        Bukkit.getScheduler().runTask(plugin, () -> sendAmmo(p));
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        cancelReload(e.getPlayer());
        buckets.remove(id);
        history.remove(id);
        told.remove(id);
        counted.remove(id);
    }

    private void log(Player p, Map<String, Object> m) {
        if (!plugin.testHooks().active()) return;
        Map<String, Object> l = new LinkedHashMap<>(m);
        l.put("player", p.getName());
        plugin.testHooks().log("SMPGUN", l);
    }

    // ------------------------------------------------------------------ owner's tuning command (ops only, hidden)

    /** /gun give <id> [player] · /gun set <id> <key> <value> · /gun dump [id] · /gun reload */
    com.mojang.brigadier.tree.LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> adminNode() {
        var ids = (com.mojang.brigadier.suggestion.SuggestionProvider<io.papermc.paper.command.brigadier.CommandSourceStack>)
                (c, b) -> {
                    specs.keySet().forEach(b::suggest);
                    return b.buildFuture();
                };
        return io.papermc.paper.command.brigadier.Commands.literal("gun")
                .requires(s -> on() && s.getSender().hasPermission("smppolish.admin"))
                .then(io.papermc.paper.command.brigadier.Commands.literal("give")
                        .then(io.papermc.paper.command.brigadier.Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.word()).suggests(ids)
                                .executes(c -> {
                                    if (!(c.getSource().getExecutor() instanceof Player p)) return 0;
                                    ItemStack it = item(com.mojang.brigadier.arguments.StringArgumentType.getString(c, "id"));
                                    if (it == null) return 0;
                                    p.getInventory().addItem(it);
                                    return 1;
                                })))
                .then(io.papermc.paper.command.brigadier.Commands.literal("set")
                        .then(io.papermc.paper.command.brigadier.Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.word()).suggests(ids)
                                .then(io.papermc.paper.command.brigadier.Commands.argument("key", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .then(io.papermc.paper.command.brigadier.Commands.argument("value", com.mojang.brigadier.arguments.StringArgumentType.word())
                                                .executes(c -> {
                                                    String id = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "id");
                                                    String key = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "key");
                                                    String v = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "value");
                                                    Object val = v.equals("true") || v.equals("false") ? (Object) Boolean.parseBoolean(v) : parseNum(v);
                                                    boolean ok = val != null && set(id, key, val);
                                                    c.getSource().getSender().sendMessage(Component.text(ok ? dump(id) : "no such gun / value",
                                                            ok ? NamedTextColor.GRAY : NamedTextColor.RED));
                                                    return ok ? 1 : 0;
                                                })))))
                .then(io.papermc.paper.command.brigadier.Commands.literal("dump").executes(c -> {
                    specs.keySet().forEach(id -> c.getSource().getSender().sendMessage(Component.text(dump(id), NamedTextColor.GRAY)));
                    return 1;
                }))
                .then(io.papermc.paper.command.brigadier.Commands.literal("reload").executes(c -> {
                    plugin.reload();
                    load();
                    for (Player p : Bukkit.getOnlinePlayers()) sendSpec(p);
                    c.getSource().getSender().sendMessage(Component.text("guns reloaded from config (" + specs.size() + ")", NamedTextColor.GRAY));
                    return 1;
                }))
                .build();
    }

    private static Number parseNum(String v) {
        try {
            return v.contains(".") ? Double.parseDouble(v) : Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
