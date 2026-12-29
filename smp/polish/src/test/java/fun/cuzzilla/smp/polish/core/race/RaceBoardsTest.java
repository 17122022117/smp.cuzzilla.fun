package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RaceBoardsTest {
    @SuppressWarnings("unchecked")
    @Test void oneBoardPerClassEachDriverOnceWithTheirFastestCar() {
        Records r = Records.memory();
        Map<String, String> cls = Map.of("vandal", "sport", "thunderclap", "sport", "diplomat_estate", "road");
        double[] s = {0, 1, 2, 3};
        r.submit("harbour", "vandal", cls, "u1", "amy", 62, s, 1);
        r.submit("harbour", "thunderclap", cls, "u1", "amy", 61, s, 2, null, true);
        r.submit("harbour", "vandal", cls, "u2", "bob", 61, s, 0);          // same time as amy's, set earlier
        r.submit("harbour", "diplomat_estate", cls, "u2", "bob", 70, s, 3);
        for (int i = 0; i < 12; i++) r.submit("harbour", "vandal", cls, "x" + i, "p" + i, 80 + i, s, 10);
        Map<String, String> tracks = new LinkedHashMap<>();
        tracks.put("harbour", "Harbour Loop");
        tracks.put("dunes", "Dune Run");
        Map<String, List<String>> classes = new LinkedHashMap<>();
        classes.put("sport", List.of("thunderclap", "vandal"));
        classes.put("road", List.of("diplomat_estate"));
        classes.put("heavy", List.of("hippo"));
        var out = RaceBoards.tracks(r, tracks, classes);
        assertEquals(1, out.size(), "a track nobody drove has no boards");
        assertEquals("Harbour Loop", out.get(0).get("name"));
        var boards = (List<Map<String, Object>>) out.get(0).get("boards");
        assertEquals(List.of("time trial · sport", "time trial · road"), boards.stream().map(b -> b.get("label")).toList(), "an empty class shows no board");
        var sport = (List<Map<String, Object>>) boards.get(0).get("rows");
        assertEquals(RaceBoards.ROWS, sport.size());
        assertEquals("bob", sport.get(0).get("name"), "the earlier of two equal laps first");
        assertEquals("amy", sport.get(1).get("name"));
        assertEquals("Thunderclap", sport.get(1).get("car"), "each driver once, with their faster car");
        assertEquals(61.0, sport.get(1).get("lap"));
        assertEquals(List.of(false, true), List.of(sport.get(0).get("manual"), sport.get(1).get("manual")), "amy drove hers by hand");
        var road = (List<Map<String, Object>>) boards.get(1).get("rows");
        assertEquals("Diplomat Estate", road.get(0).get("car"), "the car's name, as in the game");
    }

    @SuppressWarnings("unchecked")
    @Test void raceAndTimeTrialAreBoardsOfTheirOwnEachNamed() {
        Records r = Records.memory();
        Map<String, String> cls = Map.of("vandal", "sport");
        double[] s = {0, 1, 2, 3};
        r.submit("harbour", "vandal", cls, "u1", "amy", 62, s, 1);
        r.submit(Records.Board.RACE, "harbour", "vandal", cls, "u2", "bob", 60, s, 2, null, true);
        r.submit(Records.Board.DISTANCE, "harbour", "vandal", cls, "u2", "bob", 190, new double[0], 3, null, false);
        var boards = (List<Map<String, Object>>) RaceBoards.tracks(r, Map.of("harbour", "Harbour Loop"), Map.of("sport", List.of("vandal"))).get(0).get("boards");
        assertEquals(List.of("time trial · sport", "race lap · sport", "race time · sport"), boards.stream().map(b -> b.get("label")).toList());
        assertEquals(List.of("amy", "bob", "bob"), boards.stream().map(b -> ((List<Map<String, Object>>) b.get("rows")).get(0).get("name")).toList());
    }

    @Test void playersCountsLeaveOutLoadBots() {
        Records r = Records.memory();
        r.raced("u1", "amy", 1);
        r.drove("u1", "amy", 1234.5678);
        r.raced("b", "loadbot7", 2);
        var p = RaceBoards.players(r);
        assertEquals(1, p.size());
        assertEquals(Map.of("name", "amy", "wins", 1, "podiums", 1, "races", 1, "raceKm", 1.23), p.get(0));
        assertTrue(RaceBoards.tracks(Records.memory(), Map.of("t", "T"), Map.of("sport", List.of("vandal"))).isEmpty());
    }
}
