package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CombatMath;
import fun.cuzzilla.smp.polish.core.CombatMath.Vec;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BlocksAttacks;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers;
import io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction;
import io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.keys.tags.DamageTypeTagKeys;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.set.RegistrySet;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.WindCharge;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent;
import io.papermc.paper.event.entity.EntityKnockbackEvent.Cause;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * 1.8 combat on every server (owner, 2026-12-09; docs/COMBAT-PLAN.md, DECISIONS.md § 1.8 combat). Config
 * {@code legacy-combat:}; {@code enabled: false} puts every touched item and player back to vanilla.
 *
 * <p>Items get their 1.8 numbers written into their own components (tooltips tell the truth) and a tag
 * {@code smppolish:combat = <spec hash>}, so a config change re-applies and switching off resets exactly what we set.
 * The numbers live in core/CombatMath.
 */
final class Combat implements Listener {
    private static final NamespacedKey BASE_DAMAGE = NamespacedKey.minecraft("base_attack_damage");
    private static final NamespacedKey BASE_SPEED = NamespacedKey.minecraft("base_attack_speed");
    private static final double VANILLA_ATTACK_SPEED = 4.0;

    private final SmpPolish plugin;
    private final NamespacedKey tag;
    private final Random rnd = new Random();
    private final Map<UUID, Long> lastHeal = new HashMap<>();
    private final Map<UUID, Boolean> offhandEmpty = new HashMap<>();
    private final Map<UUID, Long> lastBoost = new HashMap<>();
    private final Set<UUID> rescan = new HashSet<>();
    private Settings specFor;
    private Spec spec;
    private int tick;

    /** Every number, read once per config load. */
    record Spec(boolean enabled, double attackSpeed, Map<String, Double> table, Set<String> keepSpeed,
                double sharpnessPerLevel, double critMultiplier, boolean sprintCrits, boolean sweepNeedsEnchant,
                boolean swordBlock, float blockBase, float blockFactor, float shieldMeleeBase, float shieldMeleeFactor,
                CombatMath.Knockback knockback, boolean knockbackOn, boolean pvpIgnoresResistance,
                boolean regenOn, CombatMath.Regen regen, boolean armourOn, CombatMath.Armour armour,
                List<PotionEffect> notchApple, boolean rodOn, double rodDamage, int pearlCooldownTicks,
                boolean boostOn, CombatMath.BowBoost boost, double boostDamage, long boostCooldownMs,
                boolean trajectoryOn, double spread, double throwSpeed, double offsetSide, Set<String> thrown,
                String itemHash) {}

    Combat(SmpPolish plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "combat");
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
        Bukkit.getScheduler().runTask(plugin, () -> Bukkit.getWorlds().forEach(this::gameRules));
        plugin.testHooks().state("combat", this::state);
        plugin.testHooks().reset("combat", () -> {
            lastHeal.clear();
            lastBoost.clear();
        });
    }

    // ------------------------------------------------------------------ config

    Spec spec() {
        Settings s = plugin.settings();
        if (s != specFor) {
            spec = load(s.merged().getConfigurationSection("legacy-combat"), tableKeys(s.merged()));
            specFor = s;
            Bukkit.getOnlinePlayers().forEach(p -> rescan.add(p.getUniqueId()));
            Bukkit.getWorlds().forEach(this::gameRules);
        }
        return spec;
    }

    /**
     * The damage table's item names: the private file's + the public defaults'. Bukkit lists no keys for a section only
     * the defaults have (same quirk as KitPvp.section), so both layers are asked; values then resolve through the layers.
     */
    static Set<String> tableKeys(org.bukkit.configuration.Configuration merged) {
        Set<String> keys = new java.util.LinkedHashSet<>();
        for (var root : new org.bukkit.configuration.Configuration[]{merged.getDefaults(), merged}) {
            ConfigurationSection t = root == null ? null : root.getConfigurationSection("legacy-combat.damage");
            if (t != null) keys.addAll(t.getKeys(false));
        }
        return keys;
    }

    static Spec load(ConfigurationSection c, Set<String> tableKeys) {
        if (c == null) c = new org.bukkit.configuration.MemoryConfiguration();
        Map<String, Double> table = new java.util.TreeMap<>();
        for (String k : tableKeys) table.put(k, c.getDouble("damage." + k));
        List<PotionEffect> notch = new ArrayList<>();
        for (String line : c.getStringList("notch-apple")) notch.add(effect(line));
        var kb = c.getConfigurationSection("knockback");
        var rg = c.getConfigurationSection("regen");
        var ar = c.getConfigurationSection("armour");
        var bb = c.getConfigurationSection("bow-boost");
        var pj = c.getConfigurationSection("projectiles");
        var sb = c.getConfigurationSection("sword-block");
        var sh = c.getConfigurationSection("shield-melee");
        double speed = c.getDouble("attack-speed");
        String hash = Integer.toHexString(java.util.Objects.hash(table, c.getStringList("keep-speed"), speed,
                c.getBoolean("sword-block.enabled"), c.getDouble("sword-block.base"), c.getDouble("sword-block.factor"),
                c.getDouble("shield-melee.base"), c.getDouble("shield-melee.factor"), c.getStringList("notch-apple")));
        return new Spec(c.getBoolean("enabled"), speed, table, new HashSet<>(c.getStringList("keep-speed")),
                c.getDouble("sharpness-per-level"), c.getDouble("crit-multiplier"), c.getBoolean("sprint-crits"),
                c.getBoolean("sweep-needs-sweeping-edge"),
                sb != null && sb.getBoolean("enabled"), sb == null ? 0 : (float) sb.getDouble("base"),
                sb == null ? 0 : (float) sb.getDouble("factor"),
                sh == null ? 0 : (float) sh.getDouble("base"), sh == null ? 1 : (float) sh.getDouble("factor"),
                new CombatMath.Knockback(d(kb, "friction"), d(kb, "horizontal"), d(kb, "vertical"),
                        d(kb, "vertical-limit"), d(kb, "extra-horizontal"), d(kb, "extra-vertical")),
                kb != null && kb.getBoolean("enabled"), kb != null && kb.getBoolean("pvp-ignores-resistance"),
                rg != null && rg.getBoolean("enabled"),
                new CombatMath.Regen((long) d(rg, "interval-ms"), d(rg, "amount"), (float) d(rg, "exhaustion"),
                        (int) d(rg, "min-food")),
                ar != null && ar.getBoolean("enabled"),
                new CombatMath.Armour(d(ar, "per-point"), d(ar, "per-toughness"), d(ar, "cap"), d(ar, "breach-per-level")),
                notch, c.getBoolean("rod.enabled"), c.getDouble("rod.damage"),
                c.getInt("ender-pearl-cooldown-ticks"),
                bb != null && bb.getBoolean("enabled"),
                new CombatMath.BowBoost(d(bb, "max-force"), d(bb, "min-pitch"), d(bb, "horizontal"),
                        d(bb, "punch-horizontal"), d(bb, "vertical")),
                d(bb, "damage"), (long) d(bb, "cooldown-ms"),
                pj != null && pj.getBoolean("enabled"), d(pj, "spread"), d(pj, "throw-speed"), d(pj, "offset-side"),
                new HashSet<>(pj == null ? List.of() : pj.getStringList("thrown")), hash);
    }

    private static double d(ConfigurationSection s, String k) {
        return s == null ? 0 : s.getDouble(k);
    }

    /** "type amplifier seconds" (KitSpec style). */
    static PotionEffect effect(String line) {
        String[] p = line.trim().split("\\s+");
        PotionEffectType type = Registry.EFFECT.get(NamespacedKey.minecraft(p[0]));
        if (type == null) throw new IllegalArgumentException("legacy-combat.notch-apple: unknown effect " + p[0]);
        return new PotionEffect(type, Integer.parseInt(p[2]) * 20, Integer.parseInt(p[1]));
    }

    // ------------------------------------------------------------------ players + items

    private void tick() {
        Spec s = spec();
        tick++;
        long now = plugin.clock().millis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            boolean empty = p.getInventory().getItemInOffHand().isEmpty();
            Boolean was = offhandEmpty.put(id, empty);
            if (rescan.remove(id) || was == null || was != empty || (tick + id.hashCode()) % 10 == 0) scan(p, s);
            if (s.enabled() && s.regenOn()) regen(p, s, now);
        }
    }

    /** Attack speed + every item the player carries. Cheap: 41 slots, most of them skipped by type. */
    void scan(Player p, Spec s) {
        AttributeInstance speed = p.getAttribute(Attribute.ATTACK_SPEED);
        if (speed != null) {
            double want = s.enabled() ? s.attackSpeed() : VANILLA_ATTACK_SPEED;
            if (speed.getBaseValue() != want) speed.setBaseValue(want);
        }
        PlayerInventory inv = p.getInventory();
        boolean empty = inv.getItemInOffHand().isEmpty();
        ItemStack[] all = inv.getContents();
        for (int i = 0; i < all.length; i++) {
            ItemStack it = all[i];
            if (it != null && normalize(it, s, empty)) inv.setItem(i, it);
        }
    }

    private boolean relevant(Material m) {
        String k = m.getKey().getKey();
        return m == Material.SHIELD || spec.table().containsKey(k)
                || spec.keepSpeed().contains(k) || hasVanillaSpeed(m);
    }

    private static boolean hasVanillaSpeed(Material m) {
        var type = m.asItemType();
        if (type == null) return false;
        ItemAttributeModifiers mods = type.getDefaultData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (mods == null) return false;
        for (var e : mods.modifiers()) if (e.modifier().getKey().equals(BASE_SPEED)) return true;
        return false;
    }

    /** Brings one stack to the current spec (or back to vanilla when off). True if it changed. */
    boolean normalize(ItemStack it, Spec s, boolean offhandEmpty) {
        if (it.isEmpty()) return false;
        String have = it.getPersistentDataContainer().get(tag, PersistentDataType.STRING);
        if (!s.enabled()) {
            if (have == null) return false;
            revert(it);
            return true;
        }
        Material m = it.getType();
        if (m == Material.ENCHANTED_GOLDEN_APPLE) {
            // never patched (review COMBAT-10: patched and chest apples didn't stack); the 1.8 effects are swapped in
            // when one is eaten (onEat). Apples patched by older versions go back to vanilla.
            if (have == null) return false;
            revert(it);
            return true;
        }
        if (!relevant(m)) return false;
        boolean blocks = s.swordBlock() && offhandEmpty && m.getKey().getKey().endsWith("_sword");
        // the item type is part of the tag: smithing (diamond → netherite) copies the components, so it re-applies
        String want = tagValue(s.itemHash(), m.getKey().getKey(), blocks);
        if (want.equals(have)) return false;
        // someone's own attribute modifiers (a /give with custom ones): not ours to rewrite
        if (have == null && it.isDataOverridden(DataComponentTypes.ATTRIBUTE_MODIFIERS)) return false;
        if (have != null) revert(it);
        apply(it, s, blocks);
        it.editPersistentDataContainer(pdc -> pdc.set(tag, PersistentDataType.STRING, want));
        return true;
    }

    /**
     * The item without our 1.8 patch (a copy; the item itself if it carries none). The patch depends on who holds it
     * (the sword-block variant follows the holder's off hand) and is re-applied by every holder's scan, so chest shops
     * identify and store items through this: the same sword is the same item whoever stocked it.
     */
    ItemStack canonical(ItemStack it) {
        if (it == null || it.isEmpty() || !it.getPersistentDataContainer().has(tag, PersistentDataType.STRING)) return it;
        ItemStack c = it.clone();
        revert(c);
        return c;
    }

    static String tagValue(String hash, String itemKey, boolean blocks) {
        return hash + ":" + itemKey + (blocks ? "+b" : "");
    }

    private void revert(ItemStack it) {
        it.resetData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        it.resetData(DataComponentTypes.BLOCKS_ATTACKS);
        if (it.getType() == Material.ENCHANTED_GOLDEN_APPLE) it.resetData(DataComponentTypes.CONSUMABLE);
        it.editPersistentDataContainer(pdc -> pdc.remove(tag));
    }

    private void apply(ItemStack it, Spec s, boolean blocks) {
        Material m = it.getType();
        String key = m.getKey().getKey();
        ItemAttributeModifiers proto = m.asItemType().getDefaultData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (proto != null && !proto.modifiers().isEmpty()) {
            double total = CombatMath.tableDamage(s.table(), key);
            boolean keep = s.keepSpeed().contains(key) || Double.isNaN(total);
            var b = ItemAttributeModifiers.itemAttributes();
            for (var e : proto.modifiers()) {
                AttributeModifier mod = e.modifier();
                if (mod.getKey().equals(BASE_DAMAGE) && !Double.isNaN(total)) {
                    mod = new AttributeModifier(BASE_DAMAGE, CombatMath.damageModifier(total), mod.getOperation(), mod.getSlotGroup());
                } else if (mod.getKey().equals(BASE_SPEED)) {
                    if (!keep) continue; // no cooldown: no speed line in the tooltip either
                    mod = new AttributeModifier(BASE_SPEED, CombatMath.keepSpeedModifier(mod.getAmount(), s.attackSpeed()),
                            mod.getOperation(), mod.getSlotGroup());
                }
                b.addModifier(e.attribute(), mod, e.getGroup(), e.display());
            }
            it.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, b.build());
        }
        if (blocks) {
            it.setData(DataComponentTypes.BLOCKS_ATTACKS, BlocksAttacks.blocksAttacks()
                    .blockDelaySeconds(0)
                    .disableCooldownScale(0) // an axe doesn't "disable" a sword
                    .addDamageReduction(DamageReduction.damageReduction().type(melee()).base(s.blockBase())
                            .factor(s.blockFactor()).horizontalBlockingAngle(180).build())
                    .itemDamage(ItemDamageFunction.itemDamageFunction().threshold(Float.MAX_VALUE).base(0).factor(0).build())
                    .build());
        } else if (m == Material.SHIELD) {
            BlocksAttacks v = m.asItemType().getDefaultData(DataComponentTypes.BLOCKS_ATTACKS);
            var b = BlocksAttacks.blocksAttacks()
                    .blockDelaySeconds(v.blockDelaySeconds())
                    .disableCooldownScale(v.disableCooldownScale())
                    .itemDamage(v.itemDamage())
                    // everything: (d − 1) × 50% like a sword block; projectiles + blasts: all of it (the sums are capped at the hit)
                    .addDamageReduction(DamageReduction.damageReduction().base(s.shieldMeleeBase()).factor(s.shieldMeleeFactor()).build())
                    .addDamageReduction(DamageReduction.damageReduction().type(tag(DamageTypeTagKeys.IS_PROJECTILE)).base(0).factor(1).build())
                    .addDamageReduction(DamageReduction.damageReduction().type(tag(DamageTypeTagKeys.IS_EXPLOSION)).base(0).factor(1).build());
            if (v.bypassedBy() != null) b.bypassedBy(v.bypassedBy());
            if (v.blockSound() != null) b.blockSound(v.blockSound());
            if (v.disableSound() != null) b.disableSound(v.disableSound());
            it.setData(DataComponentTypes.BLOCKS_ATTACKS, b.build());
        }
    }

    /** Eating a Notch apple: the same apple with the 1.8 effects is what gets consumed (Paper applies the replacement's
     *  consume effects; the stack in hand still shrinks by one as usual). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onEat(org.bukkit.event.player.PlayerItemConsumeEvent e) {
        Spec s = spec();
        ItemStack it = e.getItem();
        if (!s.enabled() || s.notchApple().isEmpty() || it.getType() != Material.ENCHANTED_GOLDEN_APPLE) return;
        ItemStack eat = it.clone();
        Consumable v = Material.ENCHANTED_GOLDEN_APPLE.asItemType().getDefaultData(DataComponentTypes.CONSUMABLE);
        eat.setData(DataComponentTypes.CONSUMABLE, Consumable.consumable()
                .consumeSeconds(v.consumeSeconds()).animation(v.animation()).sound(v.sound())
                .hasConsumeParticles(v.hasConsumeParticles())
                .addEffect(ConsumeEffect.applyStatusEffects(s.notchApple(), 1f)).build());
        e.setItem(eat);
    }

    private static RegistryKeySet<DamageType> melee() {
        List<TypedKey<DamageType>> keys = new ArrayList<>();
        for (String k : List.of("player_attack", "mob_attack", "mob_attack_no_aggro", "mace_smash", "spear", "sting")) {
            if (Registry.DAMAGE_TYPE.get(NamespacedKey.minecraft(k)) != null)
                keys.add(TypedKey.create(RegistryKey.DAMAGE_TYPE, Key.key("minecraft", k)));
        }
        return RegistrySet.keySet(RegistryKey.DAMAGE_TYPE, keys);
    }

    private static RegistryKeySet<DamageType> tag(io.papermc.paper.registry.tag.TagKey<DamageType> key) {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.DAMAGE_TYPE).getTag(key);
    }

    /** Re-patch this player's items on the next tick (a chest shop just handed them canonical items). */
    void rescan(Player p) {
        rescan.add(p.getUniqueId());
    }

    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        rescan.add(e.getPlayer().getUniqueId());
        lastHeal.put(e.getPlayer().getUniqueId(), plugin.clock().millis());
    }

    @EventHandler
    void onRespawn(PlayerRespawnEvent e) {
        rescan.add(e.getPlayer().getUniqueId());
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        lastHeal.remove(id);
        offhandEmpty.remove(id);
        lastBoost.remove(id);
        rescan.remove(id);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHeld(PlayerItemHeldEvent e) {
        rescan.add(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSwap(PlayerSwapHandItemsEvent e) {
        rescan.add(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p) rescan.add(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        rescan.add(e.getWhoClicked().getUniqueId());
    }

    @EventHandler
    void onWorldLoad(WorldLoadEvent e) {
        gameRules(e.getWorld());
    }

    /** 1.8 regen replaces vanilla's: natural health regeneration off while we're on (and back on when switched off). */
    private void gameRules(World w) {
        Spec s = spec();
        boolean ours = s.enabled() && s.regenOn();
        Boolean cur = w.getGameRuleValue(GameRules.NATURAL_HEALTH_REGENERATION);
        if (cur == null || cur == ours) w.setGameRule(GameRules.NATURAL_HEALTH_REGENERATION, !ours);
    }

    private void regen(Player p, Spec s, long now) {
        UUID id = p.getUniqueId();
        long last = lastHeal.getOrDefault(id, now);
        lastHeal.putIfAbsent(id, now);
        AttributeInstance max = p.getAttribute(Attribute.MAX_HEALTH);
        double cap = max == null ? 20 : max.getValue();
        if (p.isDead() || !Boolean.FALSE.equals(p.getWorld().getGameRuleValue(GameRules.NATURAL_HEALTH_REGENERATION))) return;
        if (p.getHealth() >= cap) { // full: the timer waits, so the first heal after a hit takes the whole interval
            lastHeal.put(id, now);
            return;
        }
        if (!CombatMath.regenDue(last, now, p.getFoodLevel(), p.getHealth(), cap, s.regen())) return;
        p.heal(s.regen().amount(), org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason.SATIATED);
        p.setExhaustion(p.getExhaustion() + s.regen().exhaustion());
        lastHeal.put(id, now);
        plugin.testHooks().log("SMPCOMBAT", Map.of("event", "regen", "player", p.getName(), "health", p.getHealth()));
    }

    // ------------------------------------------------------------------ melee

    private EntityDamageByEntityEvent critEvent;   // events are synchronous: set in onHit, read in onHitDone

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    void onHit(EntityDamageByEntityEvent e) {
        if (Guns.inShot()) return; // bullets: Guns owns their damage and knockback (docs/GUNS-PLAN.md)
        Spec s = spec();
        if (!s.enabled() || !(e.getDamager() instanceof Player p)) return;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (e.getCause() == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK) {
            if (s.sweepNeedsEnchant() && hand.getEnchantmentLevel(Enchantment.SWEEPING_EDGE) <= 0) e.setCancelled(true);
            return;
        }
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK
                || e.getDamageSource().getDamageType() != DamageType.PLAYER_ATTACK) return;
        double base = e.getDamage();
        double now = CombatMath.rebaseSharpness(base, hand.getEnchantmentLevel(Enchantment.SHARPNESS), s.sharpnessPerLevel());
        boolean crit = s.sprintCrits() && e.getEntity() instanceof LivingEntity
                && CombatMath.sprintCrit(p.isSprinting(), p.getFallDistance(), p.isOnGround(), p.isClimbing(),
                p.isInWater(), p.hasPotionEffect(PotionEffectType.BLINDNESS), p.isInsideVehicle());
        if (crit) {
            AttributeInstance dmg = p.getAttribute(Attribute.ATTACK_DAMAGE);
            now = CombatMath.addCrit(now, dmg == null ? 1 : dmg.getValue(), s.critMultiplier());
            critEvent = e;   // the particles come at MONITOR, only if nothing (the kitpvp safe zone) cancelled the hit
        }
        if (now != base) e.setDamage(now);
        if (plugin.testHooks().active()) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("event", "hit");
            l.put("attacker", p.getName());
            l.put("victim", e.getEntity().getName());
            l.put("item", hand.getType().getKey().getKey());
            l.put("vanilla", base);
            l.put("damage", now);
            l.put("crit", crit);
            plugin.testHooks().log("SMPCOMBAT", l);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onHitDone(EntityDamageByEntityEvent e) {
        if (critEvent != e) return;
        critEvent = null;
        if (e.isCancelled()) return;
        e.getEntity().getWorld().spawnParticle(Particle.CRIT, e.getEntity().getLocation().add(0, e.getEntity().getHeight() / 2, 0),
                12, 0.3, 0.4, 0.3, 0.2);
    }

    /** First swing with a sword: the one-time hint (owner rule: a light discovery path). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onSwing(PlayerAnimationEvent e) {
        Player p = e.getPlayer();
        if (!spec().enabled() || !p.getInventory().getItemInMainHand().getType().getKey().getKey().endsWith("_sword")) return;
        if (!plugin.hints().seen(p, "combat")) plugin.hints().offer(p, "combat");
    }

    // ------------------------------------------------------------------ armour

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (Guns.inShot()) return; // bullets: Guns owns their damage and knockback (docs/GUNS-PLAN.md)
        Spec s = spec();
        if (!s.enabled() || !s.armourOn() || !(e.getEntity() instanceof LivingEntity v)) return;
        if (!e.isApplicable(DamageModifier.ARMOR)) return;
        if (org.bukkit.tag.DamageTypeTags.BYPASSES_ARMOR.isTagged(e.getDamageSource().getDamageType())) return;
        // owner's call: the flat 1.8 armour is for player-vs-player only; mobs, explosions and the mace smash keep vanilla armour
        if (!pvpArmour(v, e.getDamageSource())) return;
        AttributeInstance a = v.getAttribute(Attribute.ARMOR), t = v.getAttribute(Attribute.ARMOR_TOUGHNESS);
        int breach = 0;
        if (e instanceof EntityDamageByEntityEvent be && be.getDamager() instanceof LivingEntity atk && atk.getEquipment() != null) {
            breach = atk.getEquipment().getItemInMainHand().getEnchantmentLevel(Enchantment.BREACH);
        }
        double factor = CombatMath.armourFactor(a == null ? 0 : a.getValue(), t == null ? 0 : t.getValue(), breach, spec.armour());
        double pre = 0;
        for (DamageModifier m : new DamageModifier[]{DamageModifier.BASE, DamageModifier.INVULNERABILITY_REDUCTION,
                DamageModifier.FREEZING, DamageModifier.HARD_HAT, DamageModifier.BLOCKING}) pre += get(e, m);
        CombatMath.Chain vanilla = new CombatMath.Chain(get(e, DamageModifier.ARMOR), get(e, DamageModifier.RESISTANCE),
                get(e, DamageModifier.MAGIC), get(e, DamageModifier.ABSORPTION));
        CombatMath.Chain c = CombatMath.rechain(Math.max(0, pre), vanilla, factor, v.getAbsorptionAmount());
        if (plugin.testHooks().active()) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("event", "armour");
            l.put("victim", v.getName());
            l.put("type", e.getDamageSource().getDamageType().getKey().getKey());
            for (DamageModifier m : DamageModifier.values()) if (e.isApplicable(m)) l.put(m.name(), get(e, m));
            l.put("final", e.getFinalDamage());
            l.put("factor", factor);
            l.put("new", List.of(c.armour(), c.resistance(), c.magic(), c.absorption()));
            plugin.testHooks().log("SMPCOMBAT", l);
        }
        set(e, DamageModifier.ARMOR, c.armour());
        set(e, DamageModifier.RESISTANCE, c.resistance());
        set(e, DamageModifier.MAGIC, c.magic());
        set(e, DamageModifier.ABSORPTION, c.absorption());
    }

    static boolean pvpArmour(Entity victim, DamageSource src) {
        if (!(victim instanceof Player) || !(src.getCausingEntity() instanceof Player atk) || atk.equals(victim)) return false;
        var type = src.getDamageType();
        return type != DamageType.MACE_SMASH && !org.bukkit.tag.DamageTypeTags.IS_EXPLOSION.isTagged(type);
    }

    @SuppressWarnings("deprecation")
    private static double get(EntityDamageEvent e, DamageModifier m) {
        return e.isApplicable(m) ? e.getDamage(m) : 0;
    }

    @SuppressWarnings("deprecation")
    private static void set(EntityDamageEvent e, DamageModifier m, double v) {
        if (e.isApplicable(m)) e.setDamage(m, v);
    }

    // ------------------------------------------------------------------ knockback

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onKnockback(EntityKnockbackByEntityEvent e) {
        if (Guns.inShot()) return; // bullets: Guns owns their damage and knockback (docs/GUNS-PLAN.md)
        // blasts push the vanilla way, the thrower's own launch too (the self-hit rule below used to cancel it, owner
        // 12-22), except a player's wind charge bursting near another player: that one throws them harder (owner 12-23)
        if (e.getCause() == Cause.EXPLOSION) {
            windChargePush(e);
            return;
        }
        Spec s = spec();
        if (!s.enabled()) return;
        LivingEntity v = e.getEntity();
        Entity src = e.getHitBy();
        if (e.getCause() == Cause.SWEEP_ATTACK) {
            if (s.sweepNeedsEnchant() && src instanceof Player p
                    && p.getInventory().getItemInMainHand().getEnchantmentLevel(Enchantment.SWEEPING_EDGE) <= 0) e.setCancelled(true);
            return;
        }
        // the bow boost's self-hit: the boost sets the velocity itself, no push from our own arrow
        // and the rod bobber: onHookHit pushes by itself
        if (src != null && src.equals(v) || src instanceof FishHook) {
            e.setCancelled(true);
            return;
        }
        // a sword block never fully blocks, so vanilla adds a shield bash on every blocked hit: 1.8 had none
        if (e.getCause() == Cause.SHIELD_BLOCK && src instanceof LivingEntity d && d.isHandRaised()
                && d.getActiveItem().getType().getKey().getKey().endsWith("_sword")) {
            e.setCancelled(true);
            return;
        }
        if (!s.knockbackOn()) return;
        double res = resistance(v);
        Player attacker = src instanceof Player p ? p : src instanceof Projectile pr && pr.getShooter() instanceof Player sp ? sp : null;
        double use = s.pvpIgnoresResistance() && v instanceof Player && attacker != null ? 0 : res;
        Vector cur = v.getVelocity();
        Vec now = new Vec(cur.getX(), cur.getY(), cur.getZ());
        Vec out;
        String kind;
        // a hit with a direct entity raises its hurt push as ENTITY_ATTACK too: only the strength tells it from the extra push
        boolean hurt = e.getCause() == Cause.DAMAGE
                || e.getCause() == Cause.ENTITY_ATTACK && CombatMath.isHurtPush(e.getKnockbackStrength(), res);
        if (hurt) {
            // Paper's knockback is the change: new = old/2 − toward, so toward = −(old/2 + change): vanilla's unit
            // vector towards the source (projectiles too) times its strength. The 1.8 push uses the same direction.
            Vector delta = e.getKnockback();
            double tx = -(now.x() / 2 + delta.getX()), tz = -(now.z() / 2 + delta.getZ());
            double dx, dz;
            if (tx * tx + tz * tz > 1e-10) {
                dx = tx;
                dz = tz;
            } else {
                dx = src.getLocation().getX() - v.getLocation().getX();
                dz = src.getLocation().getZ() - v.getLocation().getZ();
            }
            out = CombatMath.hurt(now, dx, dz, use, s.knockback());
            kind = "hurt";
        } else if (e.getCause() == Cause.ENTITY_ATTACK && src instanceof LivingEntity atk) {
            double levels = res < 1 ? CombatMath.extraLevels(e.getKnockbackStrength() / (1 - res)) : 1;
            out = CombatMath.extra(now, atk.getLocation().getYaw(), levels, use, s.knockback());
            kind = "extra";
        } else {
            return; // explosions, shield bash, pushes: vanilla
        }
        e.setKnockback(new Vector(out.x() - now.x(), out.y() - now.y(), out.z() - now.z()));
        if (plugin.testHooks().active()) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("event", "knockback");
            l.put("victim", v.getName());
            l.put("cause", e.getCause().name());
            l.put("kind", kind);
            l.put("before", List.of(now.x(), now.y(), now.z()));
            l.put("after", List.of(out.x(), out.y(), out.z()));
            plugin.testHooks().log("SMPCOMBAT", l);
        }
    }

    /**
     * {@code wind-charge.push-others}: a player's wind charge bursting near another player pushes them that many times
     * vanilla's push (same direction, same fall-off with distance), so a hit throws them about as hard as a self-launch.
     * Paper names the thrower (the burst's damage source), not the charge, as the knockback's source, so the burst is
     * told apart by the charge's own ExplosionPrimeEvent right before it (same tick, same thrower, victim within
     * BURST_REACH of the charge). Wind Burst raises no by-entity knockback; TNT/creepers have no wind charge burst; frags
     * aren't explosions; a breeze's charge isn't a WindCharge; a dispenser's has no player shooter: all stay vanilla.
     * Fall damage stays vanilla's: the game itself only counts the fall below where the burst hit them.
     */
    private void windChargePush(EntityKnockbackByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim) || !(e.getHitBy() instanceof Player thrower) || thrower.equals(victim)
                || burstTick != Bukkit.getCurrentTick()) return;
        double f = plugin.settings().merged().getDouble("wind-charge.push-others");
        if (!(f > 0) || f == 1) return;
        Location at = victim.getLocation();
        for (Burst b : bursts) {
            if (b.thrower().equals(thrower.getUniqueId()) && b.at().getWorld() == at.getWorld()
                    && b.at().distanceSquared(at) <= BURST_REACH * BURST_REACH) {
                e.setKnockback(e.getKnockback().multiply(f));
                return;
            }
        }
    }

    /** A wind charge's blast reaches feet within 2 × its 1.2 radius of the centre; the charge itself can still be up to
     *  one tick of flight (~1.5 blocks) short of that centre when it primes. */
    private static final double BURST_REACH = 4.0;

    private record Burst(UUID thrower, Location at) {}

    private final List<Burst> bursts = new ArrayList<>();
    private int burstTick = -1;

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onWindChargeBurst(ExplosionPrimeEvent e) {
        if (!(e.getEntity() instanceof WindCharge charge) || !(charge.getShooter() instanceof Player thrower)) return;
        int now = Bukkit.getCurrentTick();
        if (burstTick != now) {
            bursts.clear();
            burstTick = now;
        }
        bursts.add(new Burst(thrower.getUniqueId(), charge.getLocation()));
    }

    /** Tests: every knockback a player gets, as it finally goes out (blasts, wind charges and Wind Burst included). */
    @EventHandler(priority = EventPriority.MONITOR)
    void logKnockback(EntityKnockbackByEntityEvent e) {
        if (!plugin.testHooks().active() || !(e.getEntity() instanceof Player v)) return;
        Vector k = e.getKnockback();
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("event", "push");
        l.put("victim", v.getName());
        l.put("cause", e.getCause().name());
        l.put("by", e.getHitBy() instanceof Player p ? p.getName() : e.getHitBy().getType().getKey().getKey());
        l.put("push", List.of(k.getX(), k.getY(), k.getZ()));
        l.put("cancelled", e.isCancelled());
        plugin.testHooks().log("SMPCOMBAT", l);
    }

    private static double resistance(LivingEntity v) {
        AttributeInstance r = v.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        return r == null ? 0 : Math.max(0, Math.min(1, r.getValue()));
    }

    // ------------------------------------------------------------------ rod, pearls, bows, throws

    /** 1.8 rod: the bobber hitting a player is a tiny hit (knockback); reeling a player in does nothing. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHookHit(ProjectileHitEvent e) {
        Spec s = spec();
        if (!s.enabled() || !s.rodOn() || !(e.getEntity() instanceof FishHook hook)) return;
        if (!(e.getHitEntity() instanceof Player victim) || !(hook.getShooter() instanceof Player angler) || victim.equals(angler)) return;
        int before = victim.getNoDamageTicks();
        victim.damage(s.rodDamage(), DamageSource.builder(DamageType.THROWN).withDirectEntity(hook).withCausingEntity(angler).build());
        // vanilla raises no knockback for this hit: the 1.8 push from the bobber, only if the hit counted (hurt timer reset)
        if (!s.knockbackOn() || victim.getNoDamageTicks() <= before || victim.isDead()) return;
        Vector cur = victim.getVelocity();
        Vec now = new Vec(cur.getX(), cur.getY(), cur.getZ());
        Vec out = CombatMath.hurt(now, hook.getX() - victim.getX(), hook.getZ() - victim.getZ(),
                s.pvpIgnoresResistance() ? 0 : resistance(victim), s.knockback());
        victim.setVelocity(new Vector(out.x(), out.y(), out.z()));
        if (plugin.testHooks().active()) {
            plugin.testHooks().log("SMPCOMBAT", Map.of("event", "knockback", "victim", victim.getName(), "cause", "ROD",
                    "before", List.of(now.x(), now.y(), now.z()), "after", List.of(out.x(), out.y(), out.z())));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onReel(PlayerFishEvent e) {
        Spec s = spec();
        if (!s.enabled() || !s.rodOn() || e.getState() != PlayerFishEvent.State.CAUGHT_ENTITY || !(e.getCaught() instanceof Player)) return;
        e.setCancelled(true);
        e.getHook().remove();
        plugin.testHooks().log("SMPCOMBAT", Map.of("event", "reel", "player", e.getPlayer().getName(), "caught", e.getCaught().getName()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onThrow(com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent e) {
        Spec s = spec();
        if (!s.enabled()) return;
        Player p = e.getPlayer();
        Projectile pr = e.getProjectile();
        String item = e.getItemStack().getType().getKey().getKey();
        if (s.trajectoryOn() && s.thrown().contains(item)) launch18(p, pr, s.throwSpeed(), s);
        if (e.getItemStack().getType() == Material.ENDER_PEARL && s.pearlCooldownTicks() >= 0) {
            Bukkit.getScheduler().runTask(plugin, () -> p.setCooldown(Material.ENDER_PEARL, s.pearlCooldownTicks()));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onShoot(EntityShootBowEvent e) {
        Spec s = spec();
        if (!s.enabled() || !(e.getEntity() instanceof Player p) || e.getBow() == null || e.getBow().getType() != Material.BOW) return;
        if (!(e.getProjectile() instanceof AbstractArrow arrow)) return;
        float pitch = p.getLocation().getPitch();
        if (s.boostOn() && CombatMath.isBowBoost(e.getForce(), pitch, s.boost()) && standsOnBlock(p)) {
            long now = plugin.clock().millis();
            Long last = lastBoost.get(p.getUniqueId());
            if (last == null || now - last >= s.boostCooldownMs()) {
                lastBoost.put(p.getUniqueId(), now);
                int punch = e.getBow().getEnchantmentLevel(Enchantment.PUNCH);
                Bukkit.getScheduler().runTask(plugin, () -> boost(p, arrow, punch, s));
                return;
            }
        }
        if (s.trajectoryOn()) launch18(p, arrow, 3.0 * e.getForce(), s);
    }

    /** Bow boost: the weak arrow at your own feet hits you and launches you the way you face (Punch: further). */
    private void boost(Player p, AbstractArrow arrow, int punch, Spec s) {
        if (!p.isOnline() || p.isDead()) return;
        if (!arrow.isValid()) {   // the shot was cancelled after us (kitpvp safe zone): no launch, no cooldown
            lastBoost.remove(p.getUniqueId());
            return;
        }
        arrow.remove();
        float yaw = p.getLocation().getYaw();
        p.damage(s.boostDamage(), DamageSource.builder(DamageType.ARROW).withCausingEntity(p).withDirectEntity(p).build());
        Vector v = p.getVelocity();
        Vec out = CombatMath.bowBoostVelocity(new Vec(v.getX(), v.getY(), v.getZ()), yaw, punch, s.boost());
        p.setVelocity(new Vector(out.x(), out.y(), out.z()));
        plugin.testHooks().log("SMPCOMBAT", Map.of("event", "boost", "player", p.getName(), "punch", punch,
                "velocity", List.of(out.x(), out.y(), out.z())));
    }

    /** The client's onGround flag is the client's word: a block under the feet is the server's. */
    private static boolean standsOnBlock(Player p) {
        if (!p.isOnGround()) return false;
        var box = p.getBoundingBox();
        double y = box.getMinY() - 0.05;
        for (double x : new double[]{box.getMinX() + 1e-3, box.getMaxX() - 1e-3})
            for (double z : new double[]{box.getMinZ() + 1e-3, box.getMaxZ() - 1e-3}) {
                var b = p.getWorld().getBlockAt((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
                if (!b.isPassable() && b.getCollisionShape().overlaps(
                        new org.bukkit.util.BoundingBox(x - b.getX() - 1e-3, y - b.getY(), z - b.getZ() - 1e-3,
                                x - b.getX() + 1e-3, y - b.getY() + 0.06, z - b.getZ() + 1e-3))) return true;
            }
        return false;
    }

    /** 1.8 launch: look direction + 1.8's smaller wobble, no shooter momentum, from 0.16 to the side of the eye. */
    private void launch18(Player p, Projectile pr, double speed, Spec s) {
        var eye = p.getEyeLocation();
        Vec v = CombatMath.launch(eye.getYaw(), eye.getPitch(), speed, s.spread(), rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian());
        Vec off = CombatMath.shootOffset(eye.getYaw(), s.offsetSide(), 0);
        pr.teleport(pr.getLocation().add(off.x(), off.y(), off.z()));
        pr.setVelocity(new Vector(v.x(), v.y(), v.z()));
    }

    // ------------------------------------------------------------------ tests

    private Object state(String player) {
        Spec s = spec();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", s.enabled());
        m.put("hash", s.itemHash());
        Player p = player == null ? null : Bukkit.getPlayerExact(player);
        if (p != null) {
            AttributeInstance sp = p.getAttribute(Attribute.ATTACK_SPEED);
            m.put("attackSpeedBase", sp == null ? null : sp.getBaseValue());
            m.put("attackSpeed", sp == null ? null : sp.getValue());
            AttributeInstance dmg = p.getAttribute(Attribute.ATTACK_DAMAGE);
            m.put("attackDamage", dmg == null ? null : dmg.getValue());
            ItemStack hand = p.getInventory().getItemInMainHand();
            m.put("hand", hand.getType().getKey().getKey());
            m.put("handCount", hand.getAmount());
            m.put("handTag", hand.getPersistentDataContainer().get(tag, PersistentDataType.STRING));
            m.put("handBlocks", hand.hasData(DataComponentTypes.BLOCKS_ATTACKS));
            m.put("blocking", p.isBlocking());
            m.put("cooldown", p.getAttackCooldown());
            m.put("regenRule", p.getWorld().getGameRuleValue(GameRules.NATURAL_HEALTH_REGENERATION));
            m.put("velocity", List.of(p.getVelocity().getX(), p.getVelocity().getY(), p.getVelocity().getZ()));
            m.put("health", p.getHealth());
            m.put("absorption", p.getAbsorptionAmount());
            m.put("pearlCooldown", p.getCooldown(Material.ENDER_PEARL));
            m.put("offhand", p.getInventory().getItemInOffHand().getType().getKey().getKey());
            Map<String, Object> fx = new LinkedHashMap<>();
            for (PotionEffect pe : p.getActivePotionEffects())
                fx.put(pe.getType().getKey().getKey(), List.of(pe.getAmplifier(), pe.getDuration()));
            m.put("effects", fx);
        }
        return m;
    }
}
