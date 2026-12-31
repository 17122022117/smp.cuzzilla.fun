package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class DriftTogetherTest {
    private final DriftTogether d = new DriftTogether(2, 180, 300);

    private List<String> names(String map) {
        return d.there(map).stream().map(DriftTogether.There::name).toList();
    }

    @Test void theyComeAndGoAnyTimeAndAFullMapSaysSo() {
        assertTrue(d.join("dockyard", "a", "Ann", 0).on());
        assertTrue(d.join("dockyard", "b", "Ben", 5).on());
        assertTrue(d.full("dockyard"));
        d.join("old_town", "c", "Cy", 6);
        assertFalse(d.join("dockyard", "c", "Cy", 7).on());
        assertEquals(List.of("Cy"), names("old_town"), "a full map leaves them where they are");
        assertTrue(d.join("dockyard", "a", "Ann", 8).on(), "on it already: still on it, also when it is full");
        assertEquals(2, d.count("dockyard"));
        d.leave("a");
        assertTrue(d.join("dockyard", "c", "Cy", 9).on());
        assertEquals(List.of(), names("old_town"), "one map at a time");
        d.leave("nobody");
    }

    @Test void theOthersHearOfAnOpenedMapButNotAgainAndAgain() {
        assertTrue(d.join("dockyard", "a", "Ann", 0).tell());
        assertFalse(d.join("dockyard", "b", "Ben", 1).tell(), "it is open already");
        d.leave("a");
        d.leave("b");
        assertFalse(d.join("dockyard", "a", "Ann", 299).tell(), "in and out: not again so soon");
        assertTrue(d.join("old_town", "b", "Ben", 299).tell(), "another map is news");
        d.leave("a");
        assertTrue(d.join("dockyard", "a", "Ann", 300).tell());
    }

    @Test void theListHasTheBestRunFirst() {
        d.join("dockyard", "a", "Ann", 0);
        d.join("dockyard", "b", "Ben", 0);
        assertEquals(List.of("Ann", "Ben"), names("dockyard"));
        d.finished("dockyard", "b", 900);
        d.finished("dockyard", "b", 400);
        assertEquals(List.of(new DriftTogether.There("b", "Ben", 900), new DriftTogether.There("a", "Ann", 0)), d.there("dockyard"));
        d.leave("b");
        d.join("old_town", "b", "Ben", 1);
        assertEquals(0, d.there("old_town").get(0).best(), "another map, another best");
        d.join("dockyard", "b", "Ben", 2);
        assertEquals(900, d.there("dockyard").get(0).best(), "back again: still theirs");
        d.quit("b");
        d.join("dockyard", "b", "Ben", 3);
        assertEquals(0, d.there("dockyard").get(1).best(), "a new session");
    }

    @Test void whoDoesNothingFreesTheirPlace() {
        d.join("dockyard", "a", "Ann", 0);
        d.join("dockyard", "b", "Ben", 0);
        d.active("a", 100);
        d.active("nobody", 100);
        assertEquals(List.of(), d.away(179));
        assertEquals(List.of("b"), d.away(180));
        assertEquals(List.of("a", "b"), d.away(280));
    }
}
