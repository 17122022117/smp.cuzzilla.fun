package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarNames;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Racing's part of the stats page (gateway /stats?s=race): per track and kind of best (time trial, race lap, race time:
 * {@link Records.Board}, named in the board's label), one board per class with the fastest drivers
 * (each driver once, with their fastest car of that class), then the per-player counts. Pure: the records in, plain
 * maps out (StatsExport turns them into JSON).
 */
public final class RaceBoards {
    /** Rows per board. */
    public static final int ROWS = 10;

    private RaceBoards() {
    }

    /**
     * @param tracks  track id → display name, in the order the page shows them (tracks without a lap are left out)
     * @param classes class id → its cars, in the order the boards are shown (a class nobody drove shows no board)
     */
    public static List<Map<String, Object>> tracks(Records r, Map<String, String> tracks, Map<String, List<String>> classes) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (var t : tracks.entrySet()) {
            List<Map<String, Object>> boards = new ArrayList<>();
            for (Records.Board kind : Records.Board.values()) for (var c : classes.entrySet()) {
                Map<String, Records.Best> fastest = new LinkedHashMap<>();
                Map<String, String> carOf = new LinkedHashMap<>();
                for (String car : c.getValue())
                    for (Records.Best b : r.board(kind, t.getKey(), car)) {
                        Records.Best had = fastest.get(b.uuid());
                        if (had == null || kind.bestFirst().compare(b, had) < 0) {
                            fastest.put(b.uuid(), b);
                            carOf.put(b.uuid(), car);
                        }
                    }
                if (fastest.isEmpty()) continue;
                List<Records.Best> rows = new ArrayList<>(fastest.values());
                rows.sort(kind.bestFirst());
                List<Map<String, Object>> list = new ArrayList<>();
                for (Records.Best b : rows.subList(0, Math.min(ROWS, rows.size())))
                    list.add(Map.of("name", b.name(), "car", CarNames.name(carOf.get(b.uuid())), "lap", b.lap(), "manual", b.manual()));
                boards.add(Map.of("label", kind.label + " · " + c.getKey(), "rows", list));
            }
            if (!boards.isEmpty()) out.add(Map.of("name", t.getValue(), "boards", boards));
        }
        return out;
    }

    /** Per player: name, wins, podiums, races, km raced (rounded to 0.01); load-test bots left out. */
    public static List<Map<String, Object>> players(Records r) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Records.Tally t : r.tallies().values()) {
            if (t.name == null || t.name.isEmpty() || t.name.startsWith("loadbot")) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", t.name);
            m.put("wins", t.wins);
            m.put("podiums", t.podiums);
            m.put("races", t.races);
            m.put("raceKm", Math.round(t.km * 100) / 100.0);
            out.add(m);
        }
        return out;
    }
}
