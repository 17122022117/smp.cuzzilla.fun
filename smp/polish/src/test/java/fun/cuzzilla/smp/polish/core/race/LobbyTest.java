package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LobbyTest {
    @Test void floorIsWholeAndTheRailClosesEveryEdge() {
        List<Lobby.Block> b = Lobby.blocks();
        assertEquals(b, Lobby.blocks(), "the same blocks on every run");
        Set<String> floor = new HashSet<>(), rail = new HashSet<>(), seen = new HashSet<>();
        for (Lobby.Block x : b) {
            assertTrue(seen.add(x.x() + "," + x.y() + "," + x.z()), "one block per spot: " + x);
            assertNotNull(org.bukkit.Material.matchMaterial(x.type()), x.type());
            if (x.y() == -1) floor.add(x.x() + "," + x.z());
            if (x.type().equals("barrier")) rail.add(x.x() + "," + x.z() + "," + x.y());
        }
        int w = 2 * Lobby.HALF + 1;
        assertEquals(w * w, floor.size(), "no hole in the floor");
        for (int i = -Lobby.HALF; i <= Lobby.HALF; i++)
            for (int y = 0; y < Lobby.RAIL; y++)
                for (String edge : new String[] {i + "," + Lobby.HALF, i + "," + -Lobby.HALF, Lobby.HALF + "," + i, -Lobby.HALF + "," + i})
                    assertTrue(rail.contains(edge + "," + y), "rail at " + edge + " y " + y);
        assertFalse(rail.contains("0,0,0"), "the spawn spot is free");
        assertTrue(b.stream().anyMatch(x -> x.type().equals("sea_lantern")), "lit from below");
    }

    @Test void onlyFarBelowTheFloorCountsAsFallen() {
        assertFalse(Lobby.fell(0));
        assertFalse(Lobby.fell(-5), "a jump off a kerb is not the void");
        assertFalse(Lobby.fell(Lobby.VOID_BELOW));
        assertTrue(Lobby.fell(Lobby.VOID_BELOW - 0.1));
    }
}
