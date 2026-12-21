package fun.cuzzilla.smp.polish;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.CarRegistry;
import java.io.File;
import java.nio.file.Files;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** cars.yml (docs/CARS-PLAN.md § No dupes): what the registry knows survives a save + load, and a bad file stops cars. */
class CarStoreTest {
    private final Logger log = Logger.getLogger("test");

    @Test void everythingOfACarSurvivesARestart(@TempDir File dir) {
        CarRegistry r = new CarRegistry();
        UUID a = UUID.randomUUID();
        CarRegistry.Entry item = r.create(a, "alex", "quad", 4, 9, 30, 2);
        item.owed = true;
        item.trunk[3] = new byte[] {1, 2, 3};
        CarRegistry.Entry placed = r.create(a, "alex", "cagouille", 4, 9, 40, 5);
        assertEquals(CarRegistry.Verdict.OK, r.place(placed.id, placed.gen, 3, w -> true));
        placed.world = "my.world";
        placed.x = 1.5;
        placed.y = 64.25;
        placed.z = -3;
        placed.yaw = 90;
        placed.exact = new byte[] {9, 8, 7};
        placed.wear[2] = 0.4;
        placed.paint = 3;
        placed.radio = 42;
        placed.health = 12.5;
        placed.odometer = 1234.5;
        CarStore s = new CarStore(new File(dir, "cars.yml"), log);
        assertTrue(s.save(r));
        CarStore t = new CarStore(new File(dir, "cars.yml"), log);
        CarRegistry back = t.load();
        assertFalse(t.broken);
        CarRegistry.Entry i = back.get(item.id), p = back.get(placed.id);
        assertEquals(CarRegistry.State.ITEM, i.state);
        assertTrue(i.owed);
        assertArrayEquals(new byte[] {1, 2, 3}, i.trunk[3]);
        assertNull(i.trunk[0]);
        assertEquals(CarRegistry.State.PLACED, p.state);
        assertEquals(placed.gen, p.gen);
        assertEquals("my.world", p.world);
        assertEquals(64.25, p.y);
        assertEquals(90f, p.yaw);
        assertArrayEquals(new byte[] {9, 8, 7}, p.exact);
        assertEquals(0.4, p.wear[2]);
        assertEquals(3, p.paint);
        assertEquals(42, p.radio);
        assertEquals(12.5, p.health);
        assertEquals(1234.5, p.odometer);
        assertEquals("alex", p.ownerName);
        assertEquals(r.next(), back.next(), "new ids never reuse an old one");
    }

    @Test void aFileThatIsNotOursStopsCarsAndIsLeftAlone(@TempDir File dir) throws Exception {
        File f = new File(dir, "cars.yml");
        Files.writeString(f.toPath(), "next: 3\ncars:\n  1:\n    owner: not-a-uuid\n");
        CarStore s = new CarStore(f, log);
        s.load();
        assertTrue(s.broken);
        assertFalse(s.save(new CarRegistry()), "never written over");
        assertTrue(Files.readString(f.toPath()).contains("not-a-uuid"));
    }

    @Test void unreadableYamlStopsCarsToo(@TempDir File dir) throws Exception {
        File f = new File(dir, "cars.yml");
        Files.writeString(f.toPath(), "cars: [\n");
        CarStore s = new CarStore(f, log);
        s.load();
        assertTrue(s.broken);
    }

    @Test void anOlderBackgroundSaveNeverLandsOnANewerOne(@TempDir File dir) {
        File f = new File(dir, "cars.yml");
        CarStore s = new CarStore(f, log);
        CarRegistry r = new CarRegistry();
        r.create(UUID.randomUUID(), "a", "quad", 4, 9, 30, 0);
        s.saveSoon(r);                                            // queued with one car
        r.create(UUID.randomUUID(), "b", "quad", 4, 9, 30, 0);
        assertTrue(s.save(r));                                    // two cars, now
        s.close();
        CarStore t = new CarStore(f, log);
        assertEquals(2, t.load().all().size());
    }

    @Test void noFileIsNoCars(@TempDir File dir) {
        CarStore s = new CarStore(new File(dir, "cars.yml"), log);
        assertTrue(s.load().all().isEmpty());
        assertFalse(s.broken);
    }
}
