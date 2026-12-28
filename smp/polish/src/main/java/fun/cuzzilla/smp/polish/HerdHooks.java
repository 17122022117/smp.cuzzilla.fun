package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Test hooks of the animal stacking e2e (qol/test_herds.py): count every animal, look now instead of in 5 s. */
final class HerdHooks {
    HerdHooks(SmpPolish plugin, Herds herds) {
        var t = plugin.testHooks();
        t.state("herds", a -> herds.dump());
        t.state("herd-look", a -> {
            herds.lookNow();
            return herds.dump();
        });
        // "<world> <x> <z> <radius>": every animal there, stacked or not: how many by kind, babies apart, entities, uuids
        t.state("herd-count", a -> {
            String[] p = a.strip().split("\\s+");
            World w = Bukkit.getWorld(p[0]);
            double x = Double.parseDouble(p[1]), z = Double.parseDouble(p[2]), r = Double.parseDouble(p[3]);
            Map<String, Integer> kinds = new TreeMap<>();
            int entities = 0, total = 0;
            List<String> ids = new ArrayList<>();
            for (Animals e : Herds.animals(w)) {
                Location l = e.getLocation();
                if (Math.abs(l.getX() - x) > r || Math.abs(l.getZ() - z) > r || e.isDead()) continue;
                entities++;
                total += herds.size(e);
                kinds.merge(Herds.kind(e) + (((Ageable) e).isAdult() ? "" : "/baby"), herds.size(e), Integer::sum);
                ids.add(Herds.self(e).toString());
            }
            for (Object h : (List<?>) herds.dump().get("herds")) {
                Map<?, ?> m = (Map<?, ?>) h;
                if (ids.contains(String.valueOf(m.get("self")))) for (Object id : (List<?>) m.get("rest")) ids.add(String.valueOf(id));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("total", total);
            out.put("entities", entities);
            out.put("kinds", kinds);
            out.put("ids", ids);
            Map<String, Integer> items = new TreeMap<>(), eids = new TreeMap<>();
            int xp = 0, resting = 0, hurt = 0;
            for (Entity e : w.getEntities()) {
                Location l = e.getLocation();
                if (Math.abs(l.getX() - x) > r || Math.abs(l.getZ() - z) > r) continue;
                if (e instanceof org.bukkit.entity.Item i) items.merge(i.getItemStack().getType().getKey().getKey(), i.getItemStack().getAmount(), Integer::sum);
                if (e instanceof org.bukkit.entity.ExperienceOrb o) xp += o.getExperience() * o.getCount();
                if (herds.one(e) == null || e.isDead()) continue;
                Animals an = herds.one(e);
                eids.put(e.getUniqueId().toString(), e.getEntityId());
                if (an.getAge() > 0) resting++;
                if (an.getHealth() < an.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue()) hurt++;
            }
            out.put("items", items);
            out.put("xp", xp);
            out.put("eids", eids);
            out.put("resting", resting);
            out.put("hurt", hurt);
            return out;
        });
        // monsters in all worlds, how many of them have a player within 48 blocks, and how many are active (they think)
        t.state("monsters", a -> {
            int all = 0, near = 0, surface = 0;
            for (World w : Bukkit.getWorlds())
                for (org.bukkit.entity.Monster m : w.getEntitiesByClass(org.bukkit.entity.Monster.class)) {
                    all++;
                    Location l = m.getLocation();
                    if (w.getPlayers().stream().anyMatch(p -> p.getLocation().distanceSquared(l) < 48 * 48)) near++;
                    if (l.getBlock().getLightFromSky() > 0) surface++;
                }
            return Map.of("all", all, "near", near, "under the sky", surface);
        });
        // "<uuid> <damage type> <amount>": hurt that animal like the game does
        t.state("herd-hurt", a -> {
            String[] p = a.strip().split("\\s+");
            Entity e = Bukkit.getEntity(java.util.UUID.fromString(p[0]));
            if (!(e instanceof Animals v)) return Map.of("error", "no such animal");
            DamageType type = io.papermc.paper.registry.RegistryAccess.registryAccess().getRegistry(io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE)
                    .get(org.bukkit.NamespacedKey.minecraft(p[1]));
            v.damage(Double.parseDouble(p[2]), DamageSource.builder(type).build());
            return Map.of("health", v.getHealth(), "dead", v.isDead());
        });
    }
}
