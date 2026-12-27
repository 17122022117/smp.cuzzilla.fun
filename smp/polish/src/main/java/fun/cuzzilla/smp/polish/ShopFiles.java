package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.NbtLite;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopState;
import fun.cuzzilla.smp.polish.core.ShopTxn;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Chest shops on disk (docs/CHEST-SHOPS-PLAN.md § 6): one YAML file per shop in {@code plugins/SmpPolish/shops/},
 * written atomically (a unique temp name, fsync, rename, fsync the directory) by the one main-thread writer, refusing
 * any write whose counter isn't newer than the last; {@code index.yml} (every shop id + body), the realm id (beside the
 * player data) and the player-file read-back (the stamp, read the way a join reads it). Also the codec between core
 * stacks and ItemStacks: a stack's kind is the SHA-256 of its 1-count item serialized NOW (so a data-version upgrade
 * applies to stock and templates alike) and its bytes are kept re-serialized.
 */
final class ShopFiles implements ShopTxn.Disk {
    static final String REALM_FILE = "smp-shops-realm.id";
    /** Quantities are capped at this many stacks (owner/B 12-24: count slider + "+ stacks" slider, max 9). */
    static final int STACKS_CAP = 9;

    private final File dir;
    private final Logger log;
    private final Map<String, Long> counters = new HashMap<>();
    /** Shop ids whose file must never be written over (unreadable file, undecodable stack: kept for an op). */
    final java.util.Set<String> unwritable = new java.util.HashSet<>();
    /** Test hook: runs between the temp write and the rename (the e2e stops the main thread here). */
    Runnable testMidWrite;

    ShopFiles(File dir, Logger log) {
        this.dir = dir;
        this.log = log;
        dir.mkdirs();
    }

    File dir() { return dir; }

    File file(String id) { return new File(dir, id + ".yml"); }

    // ------------------------------------------------------------------ the codec
    /**
     * THE shop canonicalizer: every identity (sell/buy matching, payment, templates, stored stock, the fingerprint
     * ledger) goes through {@link #stack}, which applies this first. It strips only patches the server re-applies per
     * holder; real item state stays part of the identity (audit 12-24, every item writer in smp-polish):
     * <ul>
     *   <li>STRIPPED: 1.8 combat's attribute / blocks-attacks patch + its smppolish:combat tag (Combat.scan re-applies it
     *       every 10 ticks, and the sword-block variant follows the holder's off hand).</li>
     *   <li>KEPT (real state, a different item): gun magazine (PDC), gun wear (DAMAGE), attachments; armored-elytra wings
     *       (PDC bytes, wear, GLIDER, lore %); hang glider wear; radio channel; enchantments, names, repair cost.</li>
     *   <li>Not per-holder (made once, never rewritten by holding): gun / grenade / glider / radio / block items, the
     *       shop sign. TestGuard's sanitizer only acts in the test plot (a separate shop group) and is one-way.</li>
     * </ul>
     */
    static java.util.function.UnaryOperator<ItemStack> canonical = java.util.function.UnaryOperator.identity();

    /** A non-empty ItemStack as a core stack (kind from the canonical 1-count item serialized now). */
    static Stack stack(ItemStack it) {
        if (it == null || it.isEmpty()) return null;
        byte[] one = canonical.apply(it).asOne().serializeAsBytes();
        return new Stack(kind(one), one, it.getAmount(), Math.max(1, it.getMaxStackSize()));
    }

    /** An item's identity: the hash of its canonical NBT (key order doesn't matter; red team 12-24 #9). */
    static String kind(byte[] one) {
        return fun.cuzzilla.smp.polish.core.NbtCanon.hash(one);
    }

    /** A fresh ItemStack for a core stack (count included). */
    static ItemStack item(Stack s) {
        if (s == null) return null;
        ItemStack proto = PROTOS.get(s.kind());
        if (proto == null || !java.util.Arrays.equals(protoBytes.get(s.kind()), s.one())) {
            proto = ItemStack.deserializeBytes(s.one());
            PROTOS.put(s.kind(), proto);
            protoBytes.put(s.kind(), s.one());
        }
        return proto.asQuantity(s.count());                     // (a copy: the prototype never leaves)
    }

    /** Decoded items by kind (red team 12-24 #4: views decoded all 108 stacks on every call). Main thread only. */
    private static final Map<String, ItemStack> PROTOS = new java.util.LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, ItemStack> e) {
            if (size() > 2048) { protoBytes.remove(e.getKey()); return true; }
            return false;
        }
    };
    private static final Map<String, byte[]> protoBytes = new java.util.HashMap<>();

    /** Decodes stored bytes (any data version) into a core stack re-serialized now. Throws if it won't decode. */
    static Stack decode(String b64, int count) {
        ItemStack it = ItemStack.deserializeBytes(Base64.getDecoder().decode(b64));
        if (it.isEmpty()) throw new IllegalArgumentException("empty item");
        Stack s = stack(it.asOne());
        return s.withCount(count);
    }

    private static Map<String, Object> enc(Stack s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", s.count());
        m.put("b", Base64.getEncoder().encodeToString(s.one()));
        return m;
    }

    private static Stack dec(Object o) {
        if (o == null) return null;
        if (!(o instanceof Map<?, ?> m) && !(o instanceof ConfigurationSection)) throw new IllegalArgumentException("bad stack " + o);
        Object n, b;
        if (o instanceof ConfigurationSection cs) { n = cs.get("n"); b = cs.get("b"); }
        else { Map<?, ?> mm = (Map<?, ?>) o; n = mm.get("n"); b = mm.get("b"); }
        if (!(n instanceof Number num) || b == null) throw new IllegalArgumentException("bad stack " + o);
        int c = num.intValue();
        if (c < 1 || c > 99) throw new IllegalArgumentException("bad count " + c);
        return decode(String.valueOf(b), c);
    }

    private static List<Object> slots(Stack[] a) {
        List<Object> l = new ArrayList<>();
        for (Stack s : a) l.add(s == null ? "" : enc(s));
        return l;
    }

    private static Stack[] slots(List<?> l) {
        Stack[] a = new Stack[ShopState.SLOTS];
        if (l == null) return a;
        if (l.size() > ShopState.SLOTS) throw new IllegalArgumentException("too many slots");
        for (int i = 0; i < l.size(); i++) {
            Object o = l.get(i);
            a[i] = o == null || "".equals(o) ? null : dec(o);
        }
        return a;
    }

    private static Map<String, Object> snap(ShopState.Snapshot s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ended", s.ended());
        m.put("stock", slots(s.stock()));
        m.put("till", slots(s.till()));
        m.put("sign", s.sign() == null ? "" : enc(s.sign()));
        m.put("listings", listings(s.listings()));
        return m;
    }

    private static List<Object> listings(Map<Integer, ShopState.Listing> ls) {
        List<Object> l = new ArrayList<>();
        for (ShopState.Listing x : ls.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", x.id());
            m.put("slot", x.slot());
            m.put("pay", enc(x.pay()));
            m.put("price", x.price());
            m.put("rev", x.rev());
            l.add(m);
        }
        return l;
    }

    private static Map<Integer, ShopState.Listing> listings(List<?> l) {
        Map<Integer, ShopState.Listing> out = new LinkedHashMap<>();
        if (l == null) return out;
        for (Object o : l) {
            Map<?, ?> m = (Map<?, ?>) o;
            int slot = ((Number) m.get("slot")).intValue();
            if (slot < 0 || slot >= ShopState.SLOTS) throw new IllegalArgumentException("bad listing slot");
            long price = whole(m.get("price"));
            if (price < 1) throw new IllegalArgumentException("bad listing price");
            out.put(slot, new ShopState.Listing(String.valueOf(m.get("id")), slot, dec(m.get("pay")).withCount(1), price,
                    ((Number) m.get("rev")).intValue()));
        }
        return out;
    }

    private static ShopState.Snapshot snap(Object o) {
        if (o == null || "".equals(o)) return null;
        Map<?, ?> m = o instanceof ConfigurationSection cs ? cs.getValues(false) : (Map<?, ?>) o;
        Object sign = m.get("sign");
        return new ShopState.Snapshot(Boolean.TRUE.equals(m.get("ended")), slots((List<?>) m.get("stock")),
                slots((List<?>) m.get("till")), sign == null || "".equals(sign) ? null : dec(sign), listings((List<?>) m.get("listings")));
    }

    static YamlConfiguration encode(ShopState s) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("format", 1);
        y.set("id", s.id);
        y.set("owner", s.owner == null ? "" : s.owner.toString());
        y.set("owner-name", s.ownerName);
        y.set("kind", s.kind == null ? "" : s.kind.name());
        y.set("world", s.world);
        y.set("x", s.x);
        y.set("y", s.y);
        y.set("z", s.z);
        y.set("body", s.bodyType);
        y.set("sell", s.sellTemplate == null ? "" : enc(s.sellTemplate));
        y.set("pay", s.payTemplate == null ? "" : enc(s.payTemplate));
        y.set("amount", s.amount);
        y.set("price", s.price);
        y.set("terms-rev", s.termsRev);
        y.set("stock", slots(s.stock));
        y.set("till", slots(s.till));
        y.set("sign", s.sign == null ? "" : enc(s.sign));
        y.set("listings", listings(s.listings));
        y.set("listed", s.listed);
        y.set("paused", s.paused);
        y.set("show-location", s.showLocation);
        List<Object> arr = new ArrayList<>();
        for (ShopState.Arriving a : s.arriving) {
            Map<String, Object> m = enc(a.item());
            m.put("mark", a.saveMark());
            m.put("from", a.source());
            m.put("at", a.at());
            arr.add(m);
        }
        y.set("arriving", arr);
        y.set("write-counter", s.writeCounter);
        List<Object> j = new ArrayList<>();
        for (ShopState.Entry e : s.journal) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("realm", e.realm());
            m.put("player", e.player().toString());
            m.put("pseq", e.pseq());
            m.put("confirmed", e.confirmed());
            m.put("op", e.op());
            m.put("at", e.at());
            m.put("before", e.before() == null ? "" : snap(e.before()));
            j.add(m);
        }
        y.set("journal", j);
        y.set("ended", s.ended);
        y.set("lost", s.lost);
        if (s.evicted) y.set("evicted", true);
        if (s.tellOwner) y.set("tell-owner", true);
        y.set("tombstone-seen", s.tombstoneSeen);
        y.set("sales", s.sales);
        y.set("items-sold", s.itemsSold);
        y.set("items-bought", s.itemsBought);
        y.set("created", s.createdAt);
        return y;
    }

    /** Reads a shop file. Throws on anything it can't trust (the caller freezes that shop and never writes it). */
    static ShopState decode(YamlConfiguration y) {
        ShopState s = new ShopState();
        s.id = req(y.getString("id"));
        String owner = y.getString("owner", "");
        s.owner = owner.isEmpty() ? null : UUID.fromString(owner);
        s.ownerName = y.getString("owner-name", "?");
        String kind = y.getString("kind", "");
        s.kind = kind.isEmpty() ? null : ShopState.Kind.valueOf(kind);
        s.world = req(y.getString("world"));
        s.x = y.getInt("x");
        s.y = y.getInt("y");
        s.z = y.getInt("z");
        s.bodyType = y.getString("body", "CHEST");
        Object sell = y.get("sell");
        s.sellTemplate = sell == null || "".equals(sell) ? null : dec(sell).withCount(1);
        Object pay = y.get("pay");
        s.payTemplate = pay == null || "".equals(pay) ? null : dec(pay).withCount(1);
        s.amount = whole(y.get("amount"));
        s.price = whole(y.get("price"));
        s.termsRev = y.getInt("terms-rev", 1);
        s.stock = slots(y.getList("stock"));
        s.till = slots(y.getList("till"));
        Object sign = y.get("sign");
        s.sign = sign == null || "".equals(sign) ? null : dec(sign);
        s.listings = listings(y.getList("listings"));
        s.listed = y.getBoolean("listed", true);
        s.paused = y.getBoolean("paused");
        s.showLocation = y.getBoolean("show-location", true);
        List<?> arr = y.getList("arriving");
        if (arr != null) for (Object o : arr) {
            Map<?, ?> m = (Map<?, ?>) o;
            Object at = m.get("at");
            s.arriving.add(new ShopState.Arriving(dec(m), ((Number) m.get("mark")).longValue(), String.valueOf(m.get("from")),
                    at instanceof Number n ? n.longValue() : 0));
        }
        s.writeCounter = y.getLong("write-counter");
        List<?> j = y.getList("journal");
        if (j != null) for (Object o : j) {
            Map<?, ?> m = (Map<?, ?>) o;
            s.journal.add(new ShopState.Entry(String.valueOf(m.get("realm")), UUID.fromString(String.valueOf(m.get("player"))),
                    ((Number) m.get("pseq")).longValue(), snap(m.get("before")), Boolean.TRUE.equals(m.get("confirmed")),
                    String.valueOf(m.get("op")), ((Number) m.get("at")).longValue()));
        }
        s.ended = y.getBoolean("ended");
        s.lost = y.getBoolean("lost");
        s.evicted = y.getBoolean("evicted");
        s.tellOwner = y.getBoolean("tell-owner");
        s.tombstoneSeen = y.getBoolean("tombstone-seen");
        s.sales = y.getLong("sales");
        s.itemsSold = y.getLong("items-sold");
        s.itemsBought = y.getLong("items-bought");
        s.createdAt = y.getLong("created");
        checkLoaded(s);
        return s;
    }

    /** What a loaded shop must satisfy, or it stays frozen (closed for repairs): the same terms and caps as at commit
     *  (amount ≤ 9 × the sell item's stack, price ≤ 9 × the pay item's, every listing price too; H-21), and a newest
     *  unconfirmed journal entry always carries its before-state. */
    static void checkLoaded(ShopState s) {
        if (!s.ended && (s.kind == null || s.owner == null || s.payTemplate == null || s.amount < 1 || s.price < 1
                || (s.kind != ShopState.Kind.SHOWCASE) == (s.sellTemplate == null)))
            throw new IllegalArgumentException("bad terms");
        if (!s.ended && !fun.cuzzilla.smp.polish.core.ShopRules.termsOk(s.amount, s.price, s.sellTemplate, s.payTemplate, STACKS_CAP))
            throw new IllegalArgumentException("terms over the caps");
        for (ShopState.Listing l : s.listings.values())
            if (!fun.cuzzilla.smp.polish.core.ShopRules.termsOk(1, l.price(), null, l.pay(), STACKS_CAP))
                throw new IllegalArgumentException("listing price over the cap");
        ShopState.Entry e = s.newest();
        if (e != null && !e.confirmed() && e.before() == null) throw new IllegalArgumentException("newest entry has no before");
    }

    /** A whole number as written by encode: never a fraction, a string, NaN or an infinity (getLong would quietly
     *  round "2.5" or read "x" as 0). Missing = 0, which the terms check refuses for a live shop. */
    static long whole(Object o) {
        if (o == null) return 0;
        if (o instanceof Integer || o instanceof Long || o instanceof Short || o instanceof Byte) return ((Number) o).longValue();
        throw new IllegalArgumentException("not a whole number: " + o);
    }

    private static String req(String v) {
        if (v == null || v.isEmpty()) throw new IllegalArgumentException("missing field");
        return v;
    }

    // ------------------------------------------------------------------ files
    /** What loading the folder found. */
    record Loaded(List<ShopState> shops, Map<String, String> broken, Map<String, String> index, java.util.Set<String> retired) {}

    Loaded loadAll() {
        List<ShopState> out = new ArrayList<>();
        Map<String, String> broken = new LinkedHashMap<>();
        Map<String, String> index = readIndex();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".yml") && !n.equals("index.yml"));
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (files != null) for (File f : files) {
            String id = f.getName().substring(0, f.getName().length() - 4);
            seen.add(id);
            try {
                YamlConfiguration y = new YamlConfiguration();
                y.load(f);
                ShopState s = decode(y);
                if (!s.id.equals(id)) throw new IllegalArgumentException("id " + s.id + " in " + f.getName());
                counters.put(id, s.writeCounter);
                out.add(s);
            } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
                unwritable.add(id);
                File copy = new File(dir, f.getName() + ".corrupt-" + System.currentTimeMillis());
                try { Files.copy(f.toPath(), copy.toPath()); } catch (IOException ignored) { /* the original stays */ }
                log.log(Level.SEVERE, "shop file " + f.getName() + " can't be read (copy: " + copy.getName() + "): frozen, never written over", ex);
                broken.put(id, String.valueOf(ex.getMessage()));
            }
        }
        for (String id : index.keySet()) {
            if (!seen.contains(id)) {
                unwritable.add(id);
                broken.put(id, "listed in index.yml but its file is missing");
                log.severe("shop " + id + " is in index.yml but " + id + ".yml is missing: frozen (closed for repairs)");
            }
        }
        return new Loaded(out, broken, index, readRetired());
    }

    private Map<String, String> readIndex() {
        Map<String, String> m = new LinkedHashMap<>();
        File f = new File(dir, "index.yml");
        if (!f.isFile()) return m;
        YamlConfiguration y = new YamlConfiguration();
        try {
            y.load(f);
        } catch (IOException | InvalidConfigurationException e) {
            log.log(Level.SEVERE, "shops/index.yml can't be read: the shop files are the truth (re-written on the next change)", e);
            return m;
        }
        ConfigurationSection s = y.getConfigurationSection("shops");
        if (s != null) for (String k : s.getKeys(false)) m.put(k, s.getString(k));
        return m;
    }

    /** Ids of deleted tombstones (a body still carrying one is stripped, never treated as an orphan). */
    private java.util.Set<String> readRetired() {
        java.util.Set<String> r = new java.util.HashSet<>();
        File f = new File(dir, "index.yml");
        if (!f.isFile()) return r;
        YamlConfiguration y = new YamlConfiguration();
        try {
            y.load(f);
        } catch (IOException | InvalidConfigurationException e) {
            return r;
        }
        r.addAll(y.getStringList("retired"));
        return r;
    }

    void writeIndex(Map<String, String> idToBody) throws IOException {
        writeIndex(idToBody, java.util.Set.of());
    }

    void writeIndex(Map<String, String> idToBody, java.util.Collection<String> retired) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        idToBody.forEach((k, v) -> y.set("shops." + k, v));
        if (!retired.isEmpty()) y.set("retired", List.copyOf(retired));
        durable(y.saveToString().getBytes(StandardCharsets.UTF_8), new File(dir, "index.yml"), () -> {});
    }

    @Override
    public void write(ShopState s, Runnable midWrite) throws IOException {
        if (unwritable.contains(s.id)) throw new IOException("shop " + s.id + " is frozen for repairs: never written over");
        Long last = counters.get(s.id);
        if (last != null && s.writeCounter <= last) throw new IOException("stale write of " + s.id + ": " + s.writeCounter + " <= " + last);
        byte[] data = encode(s).saveToString().getBytes(StandardCharsets.UTF_8);
        durable(data, file(s.id), () -> {
            midWrite.run();
            if (testMidWrite != null) testMidWrite.run();
        });
        counters.put(s.id, s.writeCounter);
    }

    @Override
    public void delete(String id) throws IOException {
        Files.deleteIfExists(file(id).toPath());
        fsyncDir();
        counters.remove(id);
    }

    /** temp (unique name) → fsync → [mid] → atomic rename → fsync the directory. */
    private void durable(byte[] data, File target, Runnable mid) throws IOException {
        Path tmp = new File(dir, target.getName() + "." + System.nanoTime() + ".tmp").toPath();
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer b = ByteBuffer.wrap(data);
                while (b.hasRemaining()) ch.write(b);
                ch.force(true);
            }
            mid.run();
            Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        fsyncDir();
    }

    private void fsyncDir() throws IOException {
        try (FileChannel ch = FileChannel.open(dir.toPath(), StandardOpenOption.READ)) {
            ch.force(true);
        }
    }

    /** Leftover temp files of a crash mid-write: never read, deleted at start. */
    int sweepTemps() {
        File[] t = dir.listFiles((d, n) -> n.endsWith(".tmp"));
        int n = 0;
        if (t != null) for (File f : t) if (f.delete()) n++;
        return n;
    }

    // ------------------------------------------------------------------ realm + the player files
    /** "<level name>:<random id beside the player data>"; created with the player data folder's world. */
    static String realm(File levelFolder) throws IOException {
        File f = new File(levelFolder, REALM_FILE);
        if (!f.isFile()) {
            Files.writeString(f.toPath(), UUID.randomUUID().toString(), StandardCharsets.UTF_8);
        }
        return levelFolder.getName() + ":" + Files.readString(f.toPath(), StandardCharsets.UTF_8).strip();
    }

    static File playerData(File levelFolder) {
        return new File(levelFolder, "players/data");
    }

    /**
     * A player's saved stamp the way a join loads the file: {@code <uuid>.dat}, falling back to {@code .dat_old} when
     * it is missing or unreadable. -1 = no file at all; throws when the files exist but neither can be read.
     */
    static long savedPseq(File playerDir, UUID player) {
        return savedPseq(playerDir, player, Shops.PSEQ.toString());
    }

    /** The same for another counter in the player's data (bases keep their own). */
    static long savedPseq(File playerDir, UUID player, String counter) {
        File dat = new File(playerDir, player + ".dat"), old = new File(playerDir, player + ".dat_old");
        IOException first = null;
        for (File f : new File[]{dat, old}) {
            if (!f.isFile()) continue;
            try (InputStream in = Files.newInputStream(f.toPath())) {
                return NbtLite.readLong(in, "BukkitValues", counter, 0);
            } catch (IOException e) {
                if (first == null) first = e;
            }
        }
        if (first != null) throw new IllegalStateException("player file unreadable: " + first.getMessage(), first);
        return -1;
    }
}
