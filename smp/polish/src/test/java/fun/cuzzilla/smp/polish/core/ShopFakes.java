package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Fakes for the chest-shop engine tests: players with a "player file", a shop disk with fault injection. */
final class ShopFakes {
    private ShopFakes() {}

    static final Stack DIAMOND = st("diamond", 64);
    static final Stack NETHERITE = st("netherite", 64);
    static final Stack EMERALD = st("emerald", 64);
    static final Stack PEARL = st("pearl", 16);
    static final Stack SWORD = st("sword", 1);
    static final Stack SWORD_SHARP = st("sword+sharp5", 1);
    static final Stack SHULKER = st("shulker{27 books}", 1);
    static final Stack SIGN = st("shop-sign", 16);

    static Stack st(String kind, int max) {
        return new Stack(kind, kind.getBytes(java.nio.charset.StandardCharsets.UTF_8), 1, max);
    }

    /** A player: memory (inventory + stamp) and a durable file (what a join would load). */
    static final class Player implements ShopTxn.PlayerPort {
        final UUID id;
        final String name;
        Stack[] inv = new Stack[36];
        long pseq;
        Stack[] fileInv = new Stack[36];
        long filePseq = -1;
        boolean saveSilentlyFails;
        boolean readBackThrows;
        int throwOnSet = -1;          // the n-th set() call throws (step 4 fault)
        int sets;
        int held;

        Player(String name) {
            this.name = name;
            this.id = UUID.nameUUIDFromBytes(name.getBytes());
        }

        Player give(Stack s, int n) {
            ShopItems.put(inv, s, n);
            return this;
        }

        @Override public UUID id() { return id; }
        @Override public String name() { return name; }
        @Override public Stack[] storage() { return ShopItems.copy(inv); }
        @Override public int heldSlot() { return held; }
        @Override public void set(int slot, Stack s) {
            if (throwOnSet >= 0 && sets++ == throwOnSet) { throwOnSet = -1; throw new IllegalStateException("injected set failure"); }
            inv[slot] = s;
        }
        @Override public long pseq() { return pseq; }
        @Override public void setPseq(long v) { pseq = v; }
        @Override public void save() {
            if (saveSilentlyFails) return;
            fileInv = ShopItems.copy(inv);
            filePseq = pseq;
        }
        @Override public long savedPseq() {
            if (readBackThrows) throw new IllegalStateException("unreadable");
            return filePseq;
        }

        /** The server restarted: memory = the file. */
        void reload() {
            inv = ShopItems.copy(fileInv);
            pseq = Math.max(0, filePseq);
            sets = 0;
        }
    }

    /** The shop files: what survives a crash. */
    static final class Disk implements ShopTxn.Disk {
        final Map<String, ShopState> files = new HashMap<>();
        final Map<String, Long> counters = new HashMap<>();
        boolean failNext;             // throws before anything lands
        boolean landThenFail;         // the file lands, then the write reports an error
        int writes;

        @Override public void write(ShopState s, Runnable midWrite) throws IOException {
            if (failNext) { failNext = false; throw new IOException("injected write failure"); }
            Long last = counters.get(s.id);
            if (last != null && s.writeCounter <= last) throw new IOException("stale write " + s.writeCounter + " <= " + last);
            midWrite.run();
            files.put(s.id, s.copy());
            counters.put(s.id, s.writeCounter);
            writes++;
            if (landThenFail) { landThenFail = false; throw new IOException("injected failure after the rename"); }
        }

        @Override public void delete(String id) {
            files.remove(id);
        }
    }

    static Map<String, Long> tally(List<Player> players, boolean durable, Iterable<ShopState> shops) {
        Map<String, Long> m = new TreeMap<>();
        for (Player p : players) ShopItems.tally(durable ? p.fileInv : p.inv).forEach((k, v) -> m.merge(k, v, Long::sum));
        for (ShopState s : shops) s.tally().forEach((k, v) -> m.merge(k, v, Long::sum));
        return m;
    }

    static List<Player> list(Player... ps) {
        return new ArrayList<>(List.of(ps));
    }
}
