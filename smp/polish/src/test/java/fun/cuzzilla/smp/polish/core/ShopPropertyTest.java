package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopFakes.Disk;
import fun.cuzzilla.smp.polish.core.ShopFakes.Player;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopTxn.Facts;
import fun.cuzzilla.smp.polish.core.ShopTxn.Op;
import fun.cuzzilla.smp.polish.core.ShopTxn.Outcome;
import fun.cuzzilla.smp.polish.core.ShopTxn.Point;
import fun.cuzzilla.smp.polish.core.ShopTxn.Req;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

import static fun.cuzzilla.smp.polish.core.ShopFakes.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Property tests (docs/CHEST-SHOPS-PLAN.md § 7.1): ≥ 10 000 seeded random interleavings of buyers, sellers, owners
 * stocking and taking, price changes, stale offers, replayed nonces, disconnects, creative switches, other screens,
 * closes and re-setups, hopper feed and world saves, player autosaves. The item-conservation invariant holds after
 * every single step. The crash variant kills the "process" at a random point of a random transaction (or injects a
 * fault: a silent player-save failure, a throwing or half-landing shop write, an exception in step 4, an unreadable
 * read-back), restarts from the durable state only, recovers (twice: idempotent) and checks the invariant again.
 * A failing seed is printed: rerun one with -Dshops.seed=N.
 */
class ShopPropertyTest {
    static final String REALM = "world:prop";
    static final Stack COPPER = st("copper", 64);        // only ever comes from the hopper (feed-in)
    static final Stack[] KINDS = {DIAMOND, NETHERITE, EMERALD, PEARL, SWORD, SWORD_SHARP, SHULKER};

    /** One simulated server: engine + players + a hopper (memory + what the last world save wrote). */
    static final class Sim {
        final Random r;
        final Disk disk = new Disk();
        long now = 5_000_000;
        ShopTxn txn;
        final List<Player> players = new ArrayList<>();
        Stack[] hopper = new Stack[5], hopperSaved;
        final List<String> shopIds = new ArrayList<>();
        final List<Req> spent = new ArrayList<>();       // requests that already ran (replays)
        final List<Req> unused = new ArrayList<>();      // issued, maybe made stale by a disconnect / price change
        Map<String, Long> start;
        int ok, refused, replaysRefused;
        boolean crashed;

        Sim(long seed) {
            r = new Random(seed);
            txn = engine(seed);
            String[] names = {"ann", "bob", "cat", "dan"};
            for (String n : names) {
                Player p = new Player(n);
                for (Stack k : KINDS) if (r.nextInt(3) > 0) p.give(k, 1 + r.nextInt(k.max() * 2));
                p.give(SIGN, 2);
                p.give(COPPER, r.nextInt(10));
                players.add(p);
            }
            ShopItems.put(hopper, COPPER, 100 + r.nextInt(200));
            hopperSaved = ShopItems.copy(hopper);
            players.forEach(Player::save);
            start = tally(false);
            // three shops of each kind, owned by different players
            setup(players.get(0), ShopState.Kind.SELL, NETHERITE, DIAMOND, 1 + r.nextInt(3), 1 + r.nextInt(12));
            setup(players.get(1), ShopState.Kind.BUY, PEARL, EMERALD, 1 + r.nextInt(4), 1 + r.nextInt(5));
            setup(players.get(2), ShopState.Kind.SHOWCASE, null, DIAMOND, 1, 1 + r.nextInt(8));
            setup(players.get(3), ShopState.Kind.SELL, COPPER, EMERALD, 1 + r.nextInt(4), 1);
        }

        ShopTxn engine(long seed) {
            return new ShopTxn(ShopTxn.Config.defaults(), disk, REALM, () -> now, new Random(seed * 31 + 1), new ShopTxn.Events() {});
        }

        Map<String, Long> tally(boolean withHopper) {
            Map<String, Long> m = new TreeMap<>(ShopFakes.tally(players, false, txn.shops()));
            ShopItems.tally(hopper).forEach((k, v) -> m.merge(k, v, Long::sum));
            return m;
        }

        Player any() { return players.get(r.nextInt(players.size())); }

        void setup(Player p, ShopState.Kind kind, Stack sell, Stack pay, long amount, long price) {
            Req q = new Req(Op.SETUP, null, txn.issueNonce(p.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                    new ShopTxn.Setup("world", r.nextInt(1000), 64, r.nextInt(1000), "CHEST", kind, sell, pay, amount, price,
                            true, SIGN.kind(), p.name), null);
            Outcome o = step(p, Facts.ok(), q);
            if (o.ok()) shopIds.add(o.after().id);
        }

        Outcome step(Player p, Facts f, Req q) {
            now += 50 + r.nextInt(300);
            txn.tick();
            boolean replay = spent.contains(q);
            Outcome o = txn.run(p, f, q);
            if (replay) {
                assertFalse(o.ok(), "a replayed request went through");
                replaysRefused++;
            }
            if (o.ok()) { ok++; spent.add(q); } else refused++;
            if (!f.modeOk()) assertFalse(o.ok(), "creative traded");
            if (!crashed) check();
            return o;
        }

        void check() {
            assertEquals(start, tally(true), "items appeared or vanished");
            assertEquals(0, txn.checkFailures);
        }

        String shop() {
            return shopIds.get(r.nextInt(shopIds.size()));
        }

        int slotWithItem(Player p) {
            for (int t = 0; t < 10; t++) {
                int i = r.nextInt(36);
                if (p.inv[i] != null) return i;
            }
            return r.nextInt(36);
        }

        Facts facts() {
            int x = r.nextInt(40);
            return switch (x) {
                case 0 -> new Facts(true, true, true, true, false, false, false, true, true);   // creative / spectator
                case 1 -> new Facts(true, true, true, true, true, true, false, true, true);    // another screen open
                case 2 -> new Facts(true, true, true, true, true, false, true, true, true);    // a pending vault write
                case 3 -> new Facts(true, true, true, false, true, false, false, true, true);  // walked away
                case 4 -> new Facts(true, false, true, true, true, false, false, true, true);  // dead
                default -> Facts.ok();
            };
        }

        /** One random action. */
        void act() {
            int a = r.nextInt(100);
            Player p = any();
            String id = shopIds.isEmpty() ? "none" : shop();
            ShopState s = txn.get(id);
            int rev = s == null ? 0 : s.termsRev + (r.nextInt(25) == 0 ? 1 : 0);
            if (a < 22) {                                        // buy / sell, 1 or max
                long want = r.nextBoolean() ? 1 : Long.MAX_VALUE;
                Op op = s != null && s.kind == ShopState.Kind.BUY ? Op.SELL_TO_SHOP : Op.BUY;
                String lid = null;
                int lrev = 0;
                long lprice = 0;
                if (s != null && s.kind == ShopState.Kind.SHOWCASE && !s.listings.isEmpty()) {
                    ShopState.Listing l = new ArrayList<>(s.listings.values()).get(r.nextInt(s.listings.size()));
                    lid = l.id();
                    lrev = l.rev() - (r.nextInt(10) == 0 ? 1 : 0);
                    lprice = l.price();
                }
                Req q = new Req(op, id, txn.issueNonce(p.id, id), rev, lid, lrev, lprice, want, -1, -1, false, null, null);
                if (r.nextInt(6) == 0) unused.add(q);
                else step(p, facts(), q);
            } else if (a < 30) {                                 // a stale offer from earlier
                if (!unused.isEmpty()) {
                    Req q = unused.remove(r.nextInt(unused.size()));
                    step(players.stream().filter(x -> r.nextInt(4) > 0).findFirst().orElse(p), facts(), q);
                }
            } else if (a < 36) {                                 // a replayed request
                if (!spent.isEmpty()) step(any(), Facts.ok(), spent.get(r.nextInt(spent.size())));
            } else if (a < 56) {                                 // the owner taps (or someone else tries to)
                Player who = s != null && r.nextInt(8) > 0 ? players.stream().filter(x -> x.id.equals(s.owner)).findFirst().orElse(p) : p;
                Op op = new Op[]{Op.STOCK_IN, Op.STOCK_OUT, Op.TILL_IN, Op.TILL_OUT}[r.nextInt(4)];
                int ps = op == Op.STOCK_IN || op == Op.TILL_IN ? slotWithItem(who) : -1;
                int ss = r.nextInt(8);
                step(who, facts(), new Req(op, id, txn.issueNonce(who.id, id), 0, null, 0, 0, 0, ps, ss, r.nextBoolean(), null, null));
            } else if (a < 62) {                                 // price / flags / a listing's price
                Player who = s == null ? p : players.stream().filter(x -> x.id.equals(s.owner)).findFirst().orElse(p);
                String lid = s != null && !s.listings.isEmpty() && r.nextBoolean() ? s.listings.values().iterator().next().id() : null;
                Long am = r.nextInt(3) == 0 ? (long) r.nextInt(5) : null;
                Long pr = r.nextInt(3) == 0 ? (long) r.nextInt(20) : null;
                step(who, Facts.ok(), new Req(Op.SETTINGS, id, txn.issueNonce(who.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                        new ShopTxn.Settings(am, pr, r.nextInt(5) == 0 ? r.nextBoolean() : null, r.nextInt(8) == 0 ? r.nextBoolean() : null,
                                null, lid, null, lid == null ? null : (long) (1 + r.nextInt(30)))));
            } else if (a < 66) {                                 // disconnect: the session's offers die
                txn.endSession(p.id);
            } else if (a < 72) {                                 // autosave (between ticks)
                p.save();
            } else if (a < 76) {                                 // close (the owner), sometimes set up again
                if (s != null && !s.ended) {
                    Player who = players.stream().filter(x -> x.id.equals(s.owner)).findFirst().orElse(p);
                    step(who, facts(), Req.of(r.nextInt(4) == 0 ? Op.BREAK_EMPTY : Op.CLOSE, id, txn.issueNonce(who.id, id)));
                } else {
                    setup(p, ShopState.Kind.values()[r.nextInt(3)], KINDS[r.nextInt(KINDS.length)], KINDS[r.nextInt(KINDS.length)],
                            1 + r.nextInt(5), 1 + r.nextInt(10));
                    // (a showcase with a sell item / a sell shop without one is refused by the engine: also a test)
                }
            } else if (a < 86) {                                 // hopper feed into the copper shop
                feed();
            } else if (a < 92) {                                 // a world save
                hopperSaved = ShopItems.copy(hopper);
                txn.worldSaved("world");
                if (!crashed) check();
            } else if (a < 95) {                                 // a lost shop, collected
                if (s != null && !s.ended && txn.markLost(id)) {
                    Player who = players.stream().filter(x -> x.id.equals(s.owner)).findFirst().orElse(p);
                    step(who, Facts.ok(), Req.of(Op.COLLECT_LOST, id, txn.issueNonce(who.id, id)));
                }
            } else {                                             // backup freeze / thaw
                if (r.nextBoolean()) txn.freeze("backup");
                else txn.thaw("backup");
            }
        }

        void feed() {
            String id = null;
            for (String x : shopIds) {
                ShopState s = txn.get(x);
                if (s != null && s.kind == ShopState.Kind.SELL && COPPER.same(s.sellTemplate)) id = x;
            }
            if (id == null) return;
            long room = txn.feedRoom(id, COPPER);
            long n = Math.min(room, 1 + r.nextInt(5));
            long have = ShopItems.count(hopper, COPPER.kind());
            n = Math.min(n, have);
            if (n <= 0) return;
            ShopItems.take(hopper, COPPER.kind(), n, ShopItems.natural(hopper.length));
            if (!txn.credit(id, COPPER, n, "world:0:64:0")) ShopItems.put(hopper, COPPER, n);   // refused: back in
            if (!crashed) check();
        }

        /** The process dies; the server comes back from the files only; recovery runs. */
        ShopTxn.Report restart() {
            txn = engine(r.nextLong());
            // a fault armed in the old process (a write that was going to fail) doesn't outlive it
            disk.failNext = false;
            disk.landThenFail = false;
            for (ShopState s : disk.files.values()) txn.load(s.copy());
            players.forEach(Player::reload);
            hopper = ShopItems.copy(hopperSaved);
            unused.clear();
            ShopTxn.Recovery env = new ShopTxn.Recovery() {
                @Override public long savedPseq(UUID player) {
                    for (Player p : players) if (p.id.equals(player)) return p.filePseq;
                    return -1;
                }
                @Override public boolean playerDataExists() { return true; }
                @Override public boolean worldLoaded(String world) { return true; }
            };
            ShopTxn.Report rep = txn.recover(env);
            int writes = disk.writes;
            Map<String, Long> once = tally(true);
            ShopTxn.Report again = txn.recover(env);
            assertEquals(0, again.restored() + again.confirmed() + again.arrivingDropped(), "recovery is idempotent");
            assertEquals(once, tally(true));
            assertEquals(writes, disk.writes);
            return rep;
        }
    }

    static long seeds() {
        return Long.getLong("shops.seed", -1L);
    }

    @Test
    void conservationHoldsOverTenThousandRandomInterleavings() {
        long only = seeds();
        int runs = only >= 0 ? 1 : 10_000;
        long ok = 0, refused = 0, replays = 0;
        for (int i = 0; i < runs; i++) {
            long seed = only >= 0 ? only : i;
            Sim sim = new Sim(seed);
            try {
                int steps = 30 + sim.r.nextInt(30);
                for (int s = 0; s < steps; s++) sim.act();
            } catch (AssertionError e) {
                throw new AssertionError("seed " + seed + ": " + e.getMessage(), e);
            }
            ok += sim.ok;
            refused += sim.refused;
            replays += sim.replaysRefused;
        }
        assertTrue(ok > runs * 3L, "the simulation must actually trade: " + ok);
        assertTrue(refused > runs, "and refuse: " + refused);
        assertTrue(replays > runs / 4, "and see replays: " + replays);
    }

    @Test
    void crashesAndFaultsAtRandomPointsRecoverExactly() {
        long only = seeds();
        int runs = only >= 0 ? 1 : 10_000;
        int[] restored = new int[1], confirmed = new int[1];
        for (int i = 0; i < runs; i++) {
            long seed = only >= 0 ? only : 1_000_000 + i;
            Sim sim = new Sim(seed);
            try {
                int before = 5 + sim.r.nextInt(25);
                for (int s = 0; s < before; s++) sim.act();
                // arm a crash point or a fault for the next transactions
                int fault = sim.r.nextInt(8);
                Player victim = sim.any();
                Point point = Point.values()[sim.r.nextInt(Point.values().length)];
                switch (fault) {
                    case 0, 1, 2 -> sim.txn.crashAt(point, () -> { throw new ShopTxn.Crash(point.name()); });
                    case 3 -> victim.saveSilentlyFails = true;
                    case 4 -> sim.disk.failNext = true;
                    case 5 -> sim.disk.landThenFail = true;
                    case 6 -> victim.throwOnSet = sim.r.nextInt(3);
                    default -> victim.readBackThrows = true;
                }
                long arrivingAtCrash = 0;
                int after = 3 + sim.r.nextInt(15);
                try {
                    for (int s = 0; s < after; s++) {
                        sim.act();
                        if (s == after - 1) throw new ShopTxn.Crash("end of the run");   // a crash at a random later moment too
                    }
                } catch (ShopTxn.Crash c) {
                    sim.crashed = true;
                    for (ShopState s : sim.txn.shops()) arrivingAtCrash += s.arrivingCount();
                    for (ShopState s : sim.disk.files.values()) arrivingAtCrash += s.arrivingCount();
                }
                victim.saveSilentlyFails = false;
                victim.readBackThrows = false;
                victim.throwOnSet = -1;
                ShopTxn.Report rep = sim.restart();
                restored[0] += rep.restored();
                confirmed[0] += rep.confirmed();
                sim.crashed = false;
                Map<String, Long> now = sim.tally(true);
                for (var e : sim.start.entrySet()) {
                    if (e.getKey().equals(COPPER.kind())) {
                        long got = now.getOrDefault(e.getKey(), 0L);
                        assertTrue(got <= e.getValue(), "copper doubled: " + got + " > " + e.getValue());
                        assertTrue(got >= e.getValue() - arrivingAtCrash, "copper lost beyond the arriving items");
                    } else {
                        assertEquals(e.getValue(), now.getOrDefault(e.getKey(), 0L), "after recovery: " + e.getKey());
                    }
                }
                for (String k : now.keySet()) assertTrue(sim.start.containsKey(k), "a new item kind appeared: " + k);
                // the server runs on: shops work again (unless frozen for an op) and the invariant holds from here
                sim.start = sim.tally(true);
                for (int s = 0; s < 10; s++) sim.act();
            } catch (AssertionError e) {
                throw new AssertionError("seed " + seed + ": " + e.getMessage(), e);
            }
        }
        if (runs > 1) {
            assertTrue(restored[0] > 100, "crashes must hit unconfirmed entries that get restored: " + restored[0]);
            assertTrue(confirmed[0] > 100, "and ones that get confirmed: " + confirmed[0]);
        }
    }
}
