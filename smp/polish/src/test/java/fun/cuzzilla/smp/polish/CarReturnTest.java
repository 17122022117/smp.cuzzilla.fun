package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.CarRegistry;
import fun.cuzzilla.smp.polish.core.CarRegistry.Entry;
import fun.cuzzilla.smp.polish.core.CarRegistry.State;
import fun.cuzzilla.smp.polish.core.CarRegistry.Verdict;
import fun.cuzzilla.smp.polish.core.CarReturn;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * A car going back to its owner (void, walled in, border, /smppolish cars restore) while writes fail and the server dies:
 * the real order ({@link CarReturn}), registry and cars.yml encoding; every pattern of failed writes x a crash after
 * every step (and none) x with and without a mailbox x owner online or not x the car standing or its item gone. Whatever
 * happened: never two valid copies, not even once every car the registry shows as standing has been picked up again (the
 * generation a failed write rolled back to is given out a second time then), and never no copy with none owed.
 */
class CarReturnTest {
    private static final UUID A = UUID.randomUUID();
    private static final int WRITES = 5;

    private record Item(int id, int gen) {
    }

    private static final class Died extends RuntimeException {
    }

    private static final class Server implements CarReturn.Steps {
        CarRegistry reg = new CarRegistry();
        String regDisk;
        final List<Item> inv = new ArrayList<>(), mail = new ArrayList<>();
        List<Item> invDisk = new ArrayList<>(), mailDisk = new ArrayList<>();
        final boolean mailbox, online;
        final int fails, dieAfter;                                   // bit n: the n-th write fails
        int writes, steps, id;
        boolean stands;

        Server(boolean mailbox, boolean online, int fails, int dieAfter) {
            this.mailbox = mailbox;
            this.online = online;
            this.fails = fails;
            this.dieAfter = dieAfter;
        }

        private void step() {
            if (++steps == dieAfter) throw new Died();
        }

        private boolean write() {
            return (fails >> writes++ & 1) == 0;
        }

        @Override
        public boolean save() {
            boolean ok = write();
            if (ok) regDisk = CarStore.write(reg).saveToString();
            step();
            return ok;
        }

        @Override
        public void takeOut() {
            stands = false;
            step();
        }

        @Override
        public boolean mail() {
            if (!mailbox || !write()) return false;                  // (Mailboxes.deliver takes its copy back then)
            mail.add(new Item(id, reg.get(id).gen));
            mailDisk = new ArrayList<>(mail);
            step();
            return true;
        }

        /** SurvivalCars.giveOwed + hand. */
        @Override
        public void owed() {
            if (!online || !CarReturn.renew(reg, reg.get(id), this)) return;
            inv.add(new Item(id, reg.get(id).gen));
            step();
            invDisk = new ArrayList<>(inv);
            step();
            reg.get(id).owed = false;
            save();
        }

        void crash() {
            YamlConfiguration y = new YamlConfiguration();
            assertDoesNotThrow(() -> y.loadFromString(regDisk));
            reg = new CarRegistry();
            CarStore.read(y, reg);
            inv.clear();
            inv.addAll(invDisk);
            mail.clear();
            mail.addAll(mailDisk);
            stands = reg.get(id).state == State.PLACED;
        }

        int copies() {
            int n = stands && reg.get(id).state == State.PLACED ? 1 : 0;
            for (List<Item> l : List.of(inv, mail))
                for (Item i : l) if (reg.check(i.id, i.gen, State.ITEM) == Verdict.OK) n++;
            return n;
        }
    }

    private static List<String> run(boolean placed, boolean mailbox, boolean online) {
        List<String> bad = new ArrayList<>();
        for (int fails = 0; fails < 1 << WRITES; fails++) {
            for (int die = 0; die <= 12; die++) {
                Server s = new Server(mailbox, online, fails, die);
                Entry e = s.reg.create(A, "a", "quad", 4, 9, 30, 2);
                s.id = e.id;
                if (placed) {
                    s.reg.place(e.id, e.gen, A, "a", 3, w -> true);
                    e.world = "season";
                    s.stands = true;
                }
                s.regDisk = CarStore.write(s.reg).saveToString();
                String at = (placed ? "standing" : "item") + (mailbox ? ", mailbox" : "") + (online ? ", online" : "")
                        + ", failed writes " + Integer.toBinaryString(fails) + ", dead after step " + die + ": ";
                boolean died = false;
                try {
                    CarReturn.giveBack(s.reg, e, true, !placed, s);
                } catch (Died d) {
                    died = true;
                }
                if (!died && die > 0) continue;                      // (it had fewer steps: the die = 0 case)
                for (int round = 0; round < 2; round++) {            // as it is, then after a crash right there
                    if (round == 1 || died) s.crash();
                    Entry x = s.reg.get(s.id);
                    int n = s.copies();
                    if (n > 1) bad.add(at + n + " copies, round " + round);
                    // (an item that fell out of the world and is still "an item" on disk: its chunk or its holder's data
                    // on disk is as old as the registry and brings that copy back, so only the living server must owe it)
                    if (n == 0 && !x.owed && (placed || round == 0 && !died)) bad.add(at + "no car and none owed, round " + round);
                    if (x.state == State.PLACED && !s.stands) bad.add(at + "the registry says it stands, it doesn't, round " + round);
                    if (x.state == State.PLACED && x.health == 0) bad.add(at + "rolled back but wrecked, round " + round);
                }
                Entry x = s.reg.get(s.id);
                if (x.state == State.PLACED) {                       // the owner picks it up: that generation exists now
                    s.reg.pickup(x.id, x.gen);
                    s.stands = false;
                    s.inv.add(new Item(x.id, x.gen));
                } else if (x.owed) {                                 // or logs in
                    s.reg.restore(x.id);
                    s.inv.add(new Item(x.id, x.gen));
                }
                if (s.copies() > 1) bad.add(at + s.copies() + " copies once the owner has it again");
            }
        }
        return bad;
    }

    @Test
    void neverTwoCopiesAndNeverNone() {
        List<String> bad = new ArrayList<>();
        for (int k = 0; k < 8; k++) bad.addAll(run((k & 1) != 0, (k & 2) != 0, (k & 4) != 0));
        assertTrue(bad.isEmpty(), bad.size() + " bad outcomes, e.g.\n" + String.join("\n", bad.subList(0, Math.min(12, bad.size()))));
    }
}
