package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.brawl.Hits147;
import fun.cuzzilla.smp.polish.core.brawl.Hits147.Gear;
import fun.cuzzilla.smp.polish.core.brawl.Hits147.Source;
import fun.cuzzilla.smp.polish.core.brawl.Kits;
import fun.cuzzilla.smp.polish.core.brawl.Monsters;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityKnockbackByEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Fighting on the Brawl server. {@code brawl.hits: "1.4.7"}: the original's feel ({@link Hits147}); {@code "kitpvp"}: the
 * arena's 1.8 numbers ({@link Combat} does it, here only the last hit is caught).
 *
 * <p>In 1.4.7 mode this class carries out the whole blow: the game's own rule that only a harder hit counts for half a
 * second runs before any event, with today's numbers, and can't be corrected afterwards. So a player's attack is taken
 * over before it starts, and every other damage (fire, falling, arrows, monsters) is cancelled and counted here. Nobody
 * really dies on this server: the last health point is a lost life ({@link Host#fell}), without a death screen.
 */
final class BrawlHits implements Listener {
    interface Host {
        /** In the middle of a fight: can hit and be hit. */
        boolean fighting(Player p);

        /** No health left. {@code by}: who did it, or null. */
        void fell(Player p, Player by);
    }

    /** What the server knows about a fighter's body between hits. */
    private static final class State {
        final Hits147.Body body = new Hits147.Body();
        final Hits147.Motion motion = new Hits147.Motion();
        UUID lastBy;
        long lastByAt;
        Vector push;            // on its way to the player, exactly this
        int air;                // ticks off the ground (test log: the up part of a push depends on it)
    }

    /** A hit counts for whoever landed it this long: pushed off the edge is their doing. */
    static final long CREDIT_MS = 10_000;

    private final SmpPolish plugin;
    private final Host host;
    private final Map<UUID, State> states = new HashMap<>();
    private final Random rnd = new Random();

    BrawlHits(SmpPolish plugin, Host host) {
        this.plugin = plugin;
        this.host = host;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    boolean original() {
        return !"kitpvp".equalsIgnoreCase(plugin.settings().merged().getString("brawl.hits"));
    }

    private boolean soften() {
        return plugin.settings().merged().getBoolean("brawl.soften-push");
    }

    private State state(Player p) {
        return states.computeIfAbsent(p.getUniqueId(), k -> new State());
    }

    private void tick() {
        for (var it = states.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null) {
                it.remove();
                continue;
            }
            e.getValue().body.tick();
            e.getValue().motion.tick(p.isOnGround());
            e.getValue().air = p.isOnGround() ? 0 : e.getValue().air + 1;
        }
    }

    /** A new life: no old push, no old hit. */
    void fresh(Player p) {
        states.remove(p.getUniqueId());
        boolean own = original();
        p.setMaximumNoDamageTicks(own ? 0 : 20);
        p.setNoDamageTicks(0);
        // 1.4.7 hurts from the fourth block on, high jumpers too. Today's jump effect takes one block per level off, and
        // the game rounds down: with this the event always comes, and the number is ours
        AttributeInstance safe = p.getAttribute(Attribute.SAFE_FALL_DISTANCE);
        if (safe != null) safe.setBaseValue(own ? 2 - level(p, PotionEffectType.JUMP_BOOST) : 3);
    }

    void forget(Player p) {
        states.remove(p.getUniqueId());
        p.setMaximumNoDamageTicks(20);
        AttributeInstance safe = p.getAttribute(Attribute.SAFE_FALL_DISTANCE);
        if (safe != null) safe.setBaseValue(3);
    }

    /** Whoever hit this player last, if it was just now. */
    Player credit(Player p) {
        State s = states.get(p.getUniqueId());
        if (s == null || s.lastBy == null || plugin.clock().millis() - s.lastByAt > CREDIT_MS) return null;
        return Bukkit.getPlayer(s.lastBy);
    }

    // ------------------------------------------------------------------ who wears and holds what

    static int level(LivingEntity p, PotionEffectType t) {
        PotionEffect e = p.getPotionEffect(t);
        return e == null ? 0 : e.getAmplifier() + 1;
    }

    static Gear gear(Player p) {
        int points = 0, prot = 0, feather = 0, thorns = 0;
        for (ItemStack it : p.getInventory().getArmorContents()) {
            if (it == null || it.isEmpty()) continue;
            points += switch (it.getType()) {
                case LEATHER_CHESTPLATE -> 3;
                case LEATHER_LEGGINGS -> 2;
                case LEATHER_BOOTS -> 1;
                default -> 0;
            };
            prot += Hits147.protectionValue(it.getEnchantmentLevel(Enchantment.PROTECTION));
            feather += Hits147.featherFallingValue(it.getEnchantmentLevel(Enchantment.FEATHER_FALLING));
            thorns = Math.max(thorns, it.getEnchantmentLevel(Enchantment.THORNS));
        }
        return new Gear(points, prot, feather, thorns);
    }

    static Hits147.Weapon weapon(ItemStack it) {
        if (it == null || it.isEmpty()) return Hits147.Weapon.FIST;
        return new Hits147.Weapon(Kits.damage(it.getType().getKey().getKey()), it.getEnchantmentLevel(Enchantment.SHARPNESS),
                it.getEnchantmentLevel(Enchantment.KNOCKBACK), it.getEnchantmentLevel(Enchantment.FIRE_ASPECT));
    }

    private static boolean blocking(Player p) {
        return p.isBlocking() || p.isHandRaised() && p.getActiveItem().getType().getKey().getKey().endsWith("_sword");
    }

    /** Critical in 1.4.7: on the way down, not on a ladder, in water, blind or riding. Sprinting doesn't matter. */
    @SuppressWarnings("deprecation")   // the client's word is what the original went by as well
    private static boolean falling(Player p) {
        return p.getFallDistance() > 0 && !p.isOnGround() && !p.isClimbing() && !p.isInWater()
                && !p.hasPotionEffect(PotionEffectType.BLINDNESS) && !p.isInsideVehicle();
    }

    // ------------------------------------------------------------------ hitting

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onAttack(PrePlayerAttackEntityEvent e) {
        Player a = e.getPlayer();
        if (!host.fighting(a) || e.getAttacked() instanceof Player v && !host.fighting(v)) {
            e.setCancelled(true);
            return;
        }
        if (!original() || !(e.getAttacked() instanceof LivingEntity target)) return;
        e.setCancelled(true);
        melee(a, target);
    }

    private void melee(Player a, LivingEntity target) {
        ItemStack held = a.getInventory().getItemInMainHand();
        Hits147.Weapon w = weapon(held);
        boolean crit = falling(a);
        int strong = level(a, PotionEffectType.STRENGTH), weak = level(a, PotionEffectType.WEAKNESS);
        if (!Hits147.lands(w, strong, weak)) return;
        int damage = Hits147.melee(w, strong, weak, crit, rnd);
        int push = w.knockback() + (a.isSprinting() ? 1 : 0);
        boolean landed;
        if (target instanceof Player v) {
            State s = state(v);
            Hits147.Result r = s.body.hit(damage, Source.MELEE, gear(v), level(v, PotionEffectType.RESISTANCE), blocking(v), rnd);
            landed = r.counts();
            if (landed) {
                credit(s, a);
                if (r.fresh()) {
                    Location al = a.getLocation(), vl = v.getLocation();
                    s.motion.hurt(al.getX() - vl.getX(), al.getZ() - vl.getZ());
                }
                // as in the original, the extra push also comes with a harder roll within the half second
                s.motion.extra(a.getLocation().getYaw(), push);
                if (r.fresh() || push > 0) shove(v, s, soften());
                log("melee", a, v, damage, r, push);
                lose(v, r, a, a.getLocation());
                thorns(v, a);
            }
        } else {
            // monsters from the falling balls: our number, today's body
            target.setNoDamageTicks(0);
            double before = target.getHealth();
            target.damage(damage, org.bukkit.damage.DamageSource.builder(DamageType.PLAYER_ATTACK).withCausingEntity(a).withDirectEntity(a).build());
            landed = target.isDead() || target.getHealth() < before;
            if (landed && push > 0) {
                double y = Math.toRadians(a.getLocation().getYaw());
                target.setVelocity(target.getVelocity().add(new Vector(-Math.sin(y) * push * 0.5, 0.1, Math.cos(y) * push * 0.5)));
            }
        }
        if (!landed) return;
        if (w.fireAspect() > 0) target.setFireTicks(Math.max(target.getFireTicks(), w.fireAspect() * 80));
        if (crit) target.getWorld().spawnParticle(Particle.CRIT, target.getLocation().add(0, 1.2, 0), 12, 0.3, 0.4, 0.3, 0.2);
        if (push > 0) {
            Vector m = a.getVelocity();
            a.setSprinting(false);          // the client slows itself down as well; told again it would stutter
            state(a).motion.x = m.getX() * 0.6;
            state(a).motion.z = m.getZ() * 0.6;
        }
        a.setExhaustion(a.getExhaustion() + 0.3f);
        ((Brawl) host).usedWeapon(a, held);
    }

    private void credit(State s, Player by) {
        s.lastBy = by.getUniqueId();
        s.lastByAt = plugin.clock().millis();
    }

    private void thorns(Player victim, Player attacker) {
        int back = Hits147.thorns(gear(victim).thorns(), rnd);
        if (back == 0 || !host.fighting(attacker) || !host.fighting(victim)) return;
        State s = state(attacker);
        Hits147.Result r = s.body.hit(back, Source.THORNS, gear(attacker), level(attacker, PotionEffectType.RESISTANCE), false, rnd);
        if (!r.counts()) return;
        credit(s, victim);
        if (r.fresh()) {
            Location al = victim.getLocation(), vl = attacker.getLocation();
            s.motion.hurt(al.getX() - vl.getX(), al.getZ() - vl.getZ());
            shove(attacker, s, soften());
        }
        attacker.getWorld().playSound(attacker.getLocation(), Sound.ENCHANT_THORNS_HIT, SoundCategory.PLAYERS, 0.5f, 1);
        lose(attacker, r, victim, victim.getLocation());
    }

    @SuppressWarnings("deprecation")
    private void shove(Player v, State s, boolean soften) {
        double[] m = s.motion.sent(soften, v.isOnGround());
        s.push = new Vector(m[0], m[1], m[2]);
        v.setVelocity(s.push);
    }

    /**
     * The server sends a push at the end of a tick. An arrow, a fire or a blast comes before the player's own turn in that
     * tick, and by then the push had lost a tick of friction, or all of it against a wall behind the victim (measured with a
     * bow: 0.546 for 1.0). What arrives is what was worked out.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onSent(PlayerVelocityEvent e) {
        State s = states.get(e.getPlayer().getUniqueId());
        if (s == null || s.push == null) return;
        e.setVelocity(s.push);
        s.push = null;
    }

    /** Health off, the red flash and the sound of a hit; or the end of this life. */
    private void lose(Player v, Hits147.Result r, Player by, Location from) {
        if (r.fresh()) {
            Location at = v.getLocation();
            float yaw = 0;
            if (from != null) yaw = (float) (Math.toDegrees(Math.atan2(from.getZ() - at.getZ(), from.getX() - at.getX())) - at.getYaw());
            v.playHurtAnimation(yaw);
            v.getWorld().playSound(at, Sound.ENTITY_PLAYER_HURT, SoundCategory.PLAYERS, 1, 1 + (rnd.nextFloat() - rnd.nextFloat()) * 0.2f);
        }
        v.setExhaustion(v.getExhaustion() + 0.3f);
        double left = v.getHealth() - r.lost();
        if (left <= 0) host.fell(v, by);
        else if (r.lost() > 0) v.setHealth(left);
    }

    // ------------------------------------------------------------------ everything else that hurts

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player v)) return;
        if (!host.fighting(v)) {
            e.setCancelled(true);
            return;
        }
        if (!original()) {
            if (e.getFinalDamage() < v.getHealth()) {
                Player by = player(e instanceof EntityDamageByEntityEvent b ? b.getDamager() : null);
                if (by != null && !by.equals(v)) credit(state(v), by);
                return;
            }
            e.setCancelled(true);
            Player by = player(e instanceof EntityDamageByEntityEvent b ? b.getDamager() : null);
            host.fell(v, by != null && !by.equals(v) ? by : credit(v));
            return;
        }
        e.setCancelled(true);
        Entity by = e instanceof EntityDamageByEntityEvent b ? b.getDamager() : null;
        if (by instanceof AbstractArrow || by instanceof Player) return;     // onArrow, melee
        take(v, amount(e, v, by), source(e), by);
    }

    /** A hit by something that isn't a player's blow or an arrow. */
    private void take(Player v, int damage, Source src, Entity by) {
        if (damage <= 0) return;
        State s = state(v);
        Hits147.Result r = s.body.hit(damage, src, gear(v), level(v, PotionEffectType.RESISTANCE), blocking(v), rnd);
        if (!r.counts()) return;
        if (r.fresh() && by instanceof LivingEntity && src != Source.BLAST) {        // a blast pushes by itself: onKnockback
            Location al = by.getLocation(), vl = v.getLocation();
            s.motion.hurt(al.getX() - vl.getX(), al.getZ() - vl.getZ());
            shove(v, s, false);
        }
        log(src.name().toLowerCase(java.util.Locale.ROOT), by, v, damage, r, 0);
        lose(v, r, credit(v), by == null ? null : by.getLocation());
    }

    private static Source source(EntityDamageEvent e) {
        return switch (e.getCause()) {
            case FIRE, LAVA, HOT_FLOOR, CAMPFIRE -> Source.LAVA;
            case FIRE_TICK -> Source.BURNING;
            case FALL -> Source.FALL;
            case MAGIC, POISON -> Source.MAGIC;
            case WITHER -> Source.WITHER;
            case VOID, KILL, SUFFOCATION, DROWNING, STARVATION, WORLD_BORDER -> Source.VOID;
            case BLOCK_EXPLOSION, ENTITY_EXPLOSION -> Source.BLAST;
            default -> Source.MELEE;
        };
    }

    private int amount(EntityDamageEvent e, Player v, Entity by) {
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL) {
            return e.getDamageSource().getDamageType() == DamageType.ENDER_PEARL ? 5 : Hits147.fall(v.getFallDistance());
        }
        if (by instanceof Zombie z) return Monsters.zombie(z.getEquipment().getItemInMainHand().getType().getKey().getKey());   // 4 measured on the original
        if (by instanceof Slime s) return Monsters.slimeTouches(s.getSize(), s.getLocation().distanceSquared(v.getLocation())) ? s.getSize() : 0;
        if (e.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) return Hits147.blast(e.getDamage());
        return (int) Math.ceil(e.getDamage());
    }

    private static Player player(Entity e) {
        return e instanceof Player p ? p : e instanceof Projectile pr && pr.getShooter() instanceof Player p ? p : null;
    }

    /** Arrows: ours from the moment they touch. Your own arrow hits you too, as it always did. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onArrow(ProjectileHitEvent e) {
        if (!(e.getHitEntity() instanceof Player v)) return;
        if (!host.fighting(v)) {
            e.setCancelled(true);
            return;
        }
        if (!original() || !(e.getEntity() instanceof AbstractArrow arrow)) return;
        e.setCancelled(true);
        Player by = player(arrow);
        Vector fly = arrow.getVelocity();
        ItemStack bow = arrow.getWeapon();
        int punch = bow == null ? 0 : bow.getEnchantmentLevel(Enchantment.PUNCH);
        int damage = Hits147.arrow(fly.length(), arrow.isCritical(), rnd);
        State s = state(v);
        Hits147.Result r = s.body.hit(damage, Source.ARROW, gear(v), level(v, PotionEffectType.RESISTANCE), blocking(v), rnd);
        if (!r.counts()) return;                                  // bounces off somebody just hit; it flies on
        if (by != null && !by.equals(v)) credit(s, by);
        if (r.fresh()) {
            // away from whoever shot it, not from the arrow
            Entity from = arrow.getShooter() instanceof Entity sh ? sh : arrow;
            Location al = from.getLocation(), vl = v.getLocation();
            s.motion.hurt(al.getX() - vl.getX(), al.getZ() - vl.getZ());
        }
        s.motion.punch(fly.getX(), fly.getZ(), punch);
        if (r.fresh() || punch > 0) shove(v, s, false);
        if (arrow.getFireTicks() > 0) v.setFireTicks(Math.max(v.getFireTicks(), 100));
        v.getWorld().playSound(v.getLocation(), Sound.ENTITY_ARROW_HIT, SoundCategory.PLAYERS, 1, 1.2f / (rnd.nextFloat() * 0.2f + 0.9f));
        if (by != null) by.playSound(by, Sound.ENTITY_ARROW_HIT_PLAYER, SoundCategory.PLAYERS, 0.3f, 0.5f);
        arrow.remove();
        log("arrow", by, v, damage, r, punch);
        lose(v, r, by, arrow.getLocation());
        if (by != null && !by.equals(v)) thorns(v, by);
    }

    /** The push of a hit is ours alone. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onKnockback(EntityKnockbackByEntityEvent e) {
        if (!original() || !(e.getEntity() instanceof Player v)) return;
        e.setCancelled(true);
        if (!e.getCause().name().equals("EXPLOSION") || !host.fighting(v)) return;
        State s = state(v);
        Vector k = e.getKnockback();
        s.motion.x += k.getX();
        s.motion.y += k.getY();
        s.motion.z += k.getZ();
        shove(v, s, false);
    }

    // ------------------------------------------------------------------ potions

    /** Splash potions with the strength of 1.4.7: Harming and Healing by 6s, everything by distance. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onSplash(PotionSplashEvent e) {
        if (!original()) return;
        List<PotionEffect> effects = List.copyOf(e.getPotion().getEffects());
        Player by = player(e.getPotion());
        for (LivingEntity t : List.copyOf(e.getAffectedEntities())) {
            if (t instanceof Player v && !host.fighting(v)) {
                e.setIntensity(t, 0);
                continue;
            }
            if (!(t instanceof Player v)) continue;                // monsters: today's
            e.setIntensity(t, 0);
            double close = Hits147.closeness(v.getLocation().distance(e.getPotion().getLocation()), v.equals(e.getHitEntity()));
            if (close <= 0) continue;
            double time = e.getPotion().getShooter() instanceof org.bukkit.entity.Witch ? Monsters.WITCH_TIME : 1;
            for (PotionEffect f : effects) splash(v, f, close, time, by);
        }
    }

    private void splash(Player v, PotionEffect f, double close, double time, Player by) {
        if (f.getType() == PotionEffectType.INSTANT_HEALTH) {
            heal(v, Hits147.instant(f.getAmplifier() + 1, close));
        } else if (f.getType() == PotionEffectType.INSTANT_DAMAGE) {
            if (by != null && !by.equals(v)) credit(state(v), by);
            take(v, Hits147.instant(f.getAmplifier() + 1, close), Source.MAGIC, by != null && !by.equals(v) ? by : null);
        } else {
            int ticks = (int) (close * time * f.getDuration() + 0.5);
            if (ticks > 20) v.addPotionEffect(new PotionEffect(f.getType(), ticks, f.getAmplifier(), false, true, true));
        }
    }

    /** Points back, as in 1.4.7: that ends the protection after a hit too. */
    void heal(Player v, int points) {
        AttributeInstance max = v.getAttribute(Attribute.MAX_HEALTH);
        v.setHealth(Math.min(max == null ? 20 : max.getValue(), v.getHealth() + points));
        state(v).body.healed();
    }

    /** The game's own healing: regeneration. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onRegain(EntityRegainHealthEvent e) {
        if (original() && e.getEntity() instanceof Player v && host.fighting(v)) state(v).body.healed();
    }

    private void log(String what, Entity by, Player v, int damage, Hits147.Result r, int push) {
        if (!plugin.testHooks().active()) return;
        plugin.testHooks().log("SMPBRAWL", Map.of("event", what, "by", by == null ? "" : by.getName(), "victim", v.getName(),
                "damage", damage, "lost", r.lost(), "fresh", r.fresh(), "push", push, "air", state(v).air));
    }
}
