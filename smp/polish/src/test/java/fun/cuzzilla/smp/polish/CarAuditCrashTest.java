package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.CarRegistry;
import fun.cuzzilla.smp.polish.core.CarRegistry.Entry;
import fun.cuzzilla.smp.polish.core.CarRegistry.State;
import fun.cuzzilla.smp.polish.core.CarRegistry.Verdict;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Anti-dupe audit, the server killed at any step (docs/CARS-PLAN.md § No dupes, "A crash between the two steps leaves
 * exactly one valid copy"). The real {@link CarRegistry} and the real cars.yml encoding ({@link CarStore#write} /
 * {@link CarStore#read}) are driven in the order {@link SurvivalCars} takes its steps (place, pickup, hand, build,
 * giveBack, giveOwed: the order is copied here by hand, so a change of that order there needs the same change here).
 * After every step the server dies: what is on disk is all there is. Then: never two cars, and never none without the
 * registry owing one; and after the owner's next login exactly one.
 *
 * (In its own package and not core/, because CarStore is package-private.)
 */
class CarAuditCrashTest {
    private static final UUID A = UUID.randomUUID();

    private record Item(int id, int gen) {
    }

    /** Everything that outlives a crash, and what is only in memory. Car entities are never saved (stood up from the registry). */
    private static final class Server {
        CarRegistry reg = new CarRegistry();
        String regDisk;
        List<Item> inv = new ArrayList<>(), invDisk = new ArrayList<>();     // the player's inventory / their saved data
        List<Item> mail = new ArrayList<>(), mailDisk = new ArrayList<>();   // their mailbox / mail.yml

        void saveReg() {
            regDisk = CarStore.write(reg).saveToString();
        }

        void saveInv() {
            invDisk = new ArrayList<>(inv);
        }

        void saveMail() {
            mailDisk = new ArrayList<>(mail);
        }

        void saveAll() {
            saveReg();
            saveInv();
            saveMail();
        }

        void crash() {
            YamlConfiguration y = new YamlConfiguration();
            try {
                y.loadFromString(regDisk);
            } catch (org.bukkit.configuration.InvalidConfigurationException e) {
                throw new AssertionError(e);
            }
            reg = new CarRegistry();
            CarStore.read(y, reg);
            inv = new ArrayList<>(invDisk);
            mail = new ArrayList<>(mailDisk);
        }

        /** Cars that exist: every standing car (one per PLACED entry) and every item, anywhere, that is the car. */
        int cars(int id) {
            int n = reg.get(id).state == State.PLACED ? 1 : 0;
            for (Item i : inv) if (i.id == id && reg.check(i.id, i.gen, State.ITEM) == Verdict.OK) n++;
            for (Item i : mail) if (i.id == id && reg.check(i.id, i.gen, State.ITEM) == Verdict.OK) n++;
            return n;
        }

        // ---- SurvivalCars' steps, each list in its order

        /** SurvivalCars.hand: the item, their data, then "not owed". */
        List<Runnable> hand(int id) {
            return List.of(
                    () -> inv.add(new Item(id, reg.get(id).gen)),
                    this::saveInv,
                    () -> {
                        reg.get(id).owed = false;
                        saveReg();
                    });
        }

        /** SurvivalCars.build (the cost was taken by the caller in the same tick). */
        List<Runnable> build(int[] idOut) {
            List<Runnable> s = new ArrayList<>();
            s.add(() -> {
                Entry e = reg.create(A, "a", "quad", 4, 9, 30, 2);
                e.owed = true;
                idOut[0] = e.id;
                saveReg();
            });
            for (int k = 0; k < 3; k++) {
                int step = k;
                s.add(() -> hand(idOut[0]).get(step).run());
            }
            return s;
        }

        /** SurvivalCars.place: registry "placed, one on" on disk, (the car stands,) the item goes, their data. */
        List<Runnable> place(int id) {
            return List.of(
                    () -> {
                        Entry e = reg.get(id);
                        assertEquals(Verdict.OK, reg.place(id, e.gen, A, "a", 3, w -> true));
                        e.owed = false;
                        e.world = "season";
                        saveReg();
                    },
                    () -> inv.removeIf(i -> i.id == id),
                    this::saveInv);
        }

        /** SurvivalCars.pickup: registry "item, one on, owed" on disk, (the entity goes,) then hand(). */
        List<Runnable> pickup(int id) {
            List<Runnable> s = new ArrayList<>();
            s.add(() -> {
                Entry e = reg.get(id);
                assertEquals(Verdict.OK, reg.pickup(id, e.gen));
                e.owed = true;
                saveReg();
            });
            s.addAll(hand(id));
            return s;
        }

        /** SurvivalCars.giveBack with a mailbox: restore + owed on disk, the mail on disk, then "not owed". */
        List<Runnable> giveBackByMail(int id) {
            return List.of(
                    () -> {
                        reg.restore(id);
                        reg.get(id).owed = true;
                        saveReg();
                    },
                    () -> {
                        mail.add(new Item(id, reg.get(id).gen));
                        saveMail();                               // (Mailboxes.deliver returns true only once it is on disk)
                    },
                    () -> {
                        reg.get(id).owed = false;
                        saveReg();
                    });
        }

        /** SurvivalCars.giveOwed for one entry (the owner's login, or right away when they are online). */
        List<Runnable> giveOwed(int id) {
            List<Runnable> s = new ArrayList<>();
            s.add(() -> {
                reg.restore(id);
                saveReg();
            });
            s.addAll(hand(id));
            return s;
        }

        void login() {
            for (Entry e : reg.owed(A)) giveOwed(e.id).forEach(Runnable::run);
        }
    }

    /** Runs {@code steps} on a server made ready by {@code setup}, killing it after each prefix of them. */
    private static void killedAtEveryStep(String what, Consumer<Server> setup, java.util.function.BiFunction<Server, int[], List<Runnable>> steps) {
        int n = steps.apply(new Server(), new int[] {1}).size();
        for (int kill = 0; kill <= n; kill++) {
            Server s = new Server();
            setup.accept(s);
            s.saveAll();
            int[] id = {s.reg.all().isEmpty() ? -1 : s.reg.all().iterator().next().id};
            List<Runnable> run = steps.apply(s, id);
            for (int i = 0; i < kill; i++) run.get(i).run();
            s.crash();
            if (id[0] < 0 || s.reg.get(id[0]) == null) {
                assertEquals(0, kill, what + ": only before its first step is there no car at all");
                continue;
            }
            Entry e = s.reg.get(id[0]);
            String at = what + ", killed after step " + kill + " of " + n;
            int cars = s.cars(id[0]);
            assertTrue(cars <= 1, at + ": " + cars + " cars");
            if (cars == 0) assertTrue(e.owed && e.state == State.ITEM, at + ": no car anywhere and none owed");
            s.login();
            assertEquals(1, s.cars(id[0]), at + ", after the owner's next login");
            assertFalse(s.reg.get(id[0]).owed, at);
            // and a second crash right after that login's own steps is the same story (checked by the giveOwed case)
        }
    }

    private static void anItem(Server s) {
        Entry e = s.reg.create(A, "a", "quad", 4, 9, 30, 2);
        s.inv.add(new Item(e.id, e.gen));
    }

    private static void aParkedCar(Server s) {
        Entry e = s.reg.create(A, "a", "quad", 4, 9, 30, 2);
        s.reg.place(e.id, e.gen, A, "a", 3, w -> true);
        e.world = "season";
    }

    private static void anOwedCar(Server s) {
        Entry e = s.reg.create(A, "a", "quad", 4, 9, 30, 2);
        e.owed = true;
    }

    @Test
    void killedWhileBuilding() {
        killedAtEveryStep("build", s -> { }, Server::build);
    }

    @Test
    void killedWhileParking() {
        killedAtEveryStep("place", CarAuditCrashTest::anItem, (s, id) -> s.place(id[0]));
    }

    @Test
    void killedWhilePickingUp() {
        killedAtEveryStep("pickup", CarAuditCrashTest::aParkedCar, (s, id) -> s.pickup(id[0]));
    }

    @Test
    void killedWhileTheCarComesBackByMail() {
        killedAtEveryStep("giveBack by mail", CarAuditCrashTest::aParkedCar, (s, id) -> s.giveBackByMail(id[0]));
    }

    @Test
    void killedWhileAnOwedCarIsHandedOver() {
        killedAtEveryStep("giveOwed", CarAuditCrashTest::anOwedCar, (s, id) -> s.giveOwed(id[0]));
    }

    /**
     * Only one of the two stores is put back from a backup (docs/DEPLOY.md § 7): cars.yml from one moment, the players'
     * data from another, and the player kept every item they ever held (clones). Never two cars. With the registry the
     * newer one a car can be nowhere and not owed (its item is in the newer player data that was thrown away): that is
     * what `/smppolish cars restore <id>` is for, and it is pinned here so it stays the only such case.
     */
    @Test
    void oneStoreRolledBackNeverMakesTwoCars() {
        Server s = new Server();
        int[] id = {0};
        List<String> regAt = new ArrayList<>();
        List<List<Item>> invAt = new ArrayList<>();
        List<Item> kept = new ArrayList<>();                      // every item that ever was, as a hoarder of clones has it
        Runnable moment = () -> {
            for (Item i : s.inv) if (!kept.contains(i)) kept.add(i);
            s.saveReg();
            regAt.add(s.regDisk);
            invAt.add(new ArrayList<>(kept));
        };
        s.build(id).forEach(Runnable::run);
        moment.run();
        for (int round = 0; round < 3; round++) {
            s.place(id[0]).forEach(Runnable::run);
            moment.run();
            s.pickup(id[0]).forEach(Runnable::run);
            moment.run();
        }
        int orphans = 0;
        for (int r = 0; r < regAt.size(); r++) {
            for (int i = 0; i < invAt.size(); i++) {
                Server t = new Server();
                t.regDisk = regAt.get(r);
                t.invDisk = invAt.get(i);
                t.crash();
                int cars = t.cars(id[0]);
                assertTrue(cars <= 1, "registry of moment " + r + ", inventories of moment " + i + ": " + cars + " cars");
                if (r == i) assertEquals(1, cars, "nothing rolled back: moment " + r);
                if (cars == 0) {
                    orphans++;
                    assertTrue(r > i, "a car is nowhere only when the registry is the newer store (registry " + r + ", inventories " + i + ")");
                    assertEquals(State.ITEM, t.reg.get(id[0]).state);
                    t.reg.restore(id[0]);                         // /smppolish cars restore: owed, given at the next login
                    t.reg.get(id[0]).owed = true;
                    t.login();
                    assertEquals(1, t.cars(id[0]));
                }
            }
        }
        assertTrue(orphans > 0, "(the case exists: this test would be checking nothing otherwise)");
    }

    /** What lies in a trunk is in cars.yml byte for byte, whatever the item is (a full shulker box is ~100 kB of data). */
    @Test
    void trunkContentsSurviveEveryChangeOnDisk() {
        Random rnd = new Random(7);
        Server s = new Server();
        Entry e = s.reg.create(A, "a", "quad", 4, 9, 30, 2);
        byte[][] in = new byte[9][];
        for (int i = 0; i < 9; i++) {
            if (i == 4) continue;                                 // (an empty slot stays empty, and stays in its place)
            in[i] = new byte[i == 8 ? 200_000 : 1 + rnd.nextInt(300)];
            rnd.nextBytes(in[i]);
            if (i == 0) in[i] = new byte[] {0, -1, 0, 127, -128};
            e.trunk[i] = in[i].clone();
        }
        s.inv.add(new Item(e.id, e.gen));
        s.saveAll();
        Runnable same = () -> {
            s.crash();
            Entry x = s.reg.get(e.id);
            assertEquals(9, x.trunk.length);
            for (int i = 0; i < 9; i++) assertArrayEquals(in[i], x.trunk[i], "slot " + i);
        };
        same.run();
        s.place(e.id).forEach(Runnable::run);
        same.run();
        s.pickup(e.id).forEach(Runnable::run);
        same.run();
        s.place(e.id).forEach(Runnable::run);
        s.giveBackByMail(e.id).forEach(Runnable::run);
        same.run();
        assertEquals(1, s.cars(e.id));
    }

    /** A save that can't be written says so (the caller then hands nothing out), and nothing half-written is left. */
    @Test
    void aSaveThatFailsSaysSo(@TempDir File dir) throws Exception {
        Logger quiet = Logger.getLogger("car-audit-quiet");
        quiet.setLevel(Level.OFF);
        File gone = new File(new File(dir, "no-such-folder"), "cars.yml");
        CarStore s = new CarStore(gone, quiet);
        CarRegistry r = s.load();
        assertFalse(s.broken);
        r.create(A, "a", "quad", 4, 9, 30, 2);
        assertFalse(s.save(r));
        assertFalse(gone.exists());
        s.close();

        // and a file that could not be read is never written over, whatever is asked
        File bad = new File(dir, "cars.yml");
        java.nio.file.Files.writeString(bad.toPath(), "cars:\n  1: {owner: not-a-uuid, model: quad, state: ITEM, gen: 1}\n");
        CarStore t = new CarStore(bad, quiet);
        CarRegistry empty = t.load();
        assertTrue(t.broken);
        assertTrue(empty.all().isEmpty());
        empty.create(A, "a", "quad", 4, 9, 30, 2);
        assertFalse(t.save(empty));
        t.saveSoon(empty);
        t.close();
        assertTrue(java.nio.file.Files.readString(bad.toPath()).contains("not-a-uuid"));
    }
}
