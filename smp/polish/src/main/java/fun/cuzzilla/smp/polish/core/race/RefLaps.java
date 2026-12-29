package fun.cuzzilla.smp.polish.core.race;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A track's reference laps ({@code race/tracks/<id>.ref.json}, written by TrackLapTest on the real geometry): the bot's
 * lap and sector times per car, and the bot's racing line ({@code "line": {car, step, lateral[]}}). They belong to one
 * exact layout: everything here is used only when the file's {@code hash} is the built track's ({@link #matches}), so a
 * changed track never times its laps or places its resets from an old file.
 *
 * <p>The same form holds the medals' laps ({@code <id>.keys.json}, see Medals). Uses of the ref.json: the track-limits reference (how long the
 * reference takes for a stretch it skipped: per-sector pace), the reset poses (the edge farthest from the line).
 */
public final class RefLaps {
    /** One car's reference: the lap and its sectors (seconds). */
    public record Car(double lap, double[] sectors) {
    }

    /** The racing line: sideways offset from the centreline (blocks, + = left) every {@code step} blocks from s = 0. */
    public record RacingLine(String car, double step, double[] lateral) {
    }

    public final String id, hash;
    public final Map<String, Car> cars;
    public final RacingLine line;     // null = none in the file
    /** Every car's numbers as the file has them (the proving ground's t100, trap, lateralG ... for the car bars). */
    public final Map<String, Map<String, Double>> numbers;

    private RefLaps(String id, String hash, Map<String, Car> cars, RacingLine line, Map<String, Map<String, Double>> numbers) {
        this.id = id;
        this.hash = hash;
        this.cars = Map.copyOf(cars);
        this.line = line;
        this.numbers = Map.copyOf(numbers);
    }

    /** No reference (no file, or an unreadable one): own-pace limits, the track's own reset poses. */
    public static RefLaps none(String id) {
        return new RefLaps(id, "", Map.of(), null, Map.of());
    }

    /**
     * Parses a ref.json. Cars without a positive lap (the proving ground's rows) are left out. A line is taken only
     * with a positive step, at least two offsets, and (when it carries its own hash) that hash equal to the file's.
     */
    public static RefLaps parse(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        String id = str(o, "id"), hash = str(o, "hash");
        Map<String, Car> cars = new LinkedHashMap<>();
        Map<String, Map<String, Double>> numbers = new LinkedHashMap<>();
        if (o.has("cars") && o.get("cars").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("cars").entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject c = e.getValue().getAsJsonObject();
                Map<String, Double> n = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> v : c.entrySet())
                    if (v.getValue().isJsonPrimitive() && v.getValue().getAsJsonPrimitive().isNumber()) n.put(v.getKey(), v.getValue().getAsDouble());
                numbers.put(e.getKey(), n);
                if (!c.has("lap") || !(c.get("lap").getAsDouble() > 0)) continue;
                double[] sec = c.has("sectors") ? nums(c.getAsJsonArray("sectors")) : new double[0];
                cars.put(e.getKey(), new Car(c.get("lap").getAsDouble(), sec));
            }
        }
        RacingLine line = null;
        if (o.has("line") && o.get("line").isJsonObject()) {
            JsonObject l = o.getAsJsonObject("line");
            double step = l.has("step") ? l.get("step").getAsDouble() : 0;
            double[] lat = l.has("lateral") ? nums(l.getAsJsonArray("lateral")) : new double[0];
            boolean sameHash = !l.has("hash") || str(l, "hash").equals(hash);
            if (step > 0 && lat.length >= 2 && sameHash) line = new RacingLine(str(l, "car"), step, lat);
        }
        return new RefLaps(id, hash, cars, line, numbers);
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    private static double[] nums(JsonArray a) {
        double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).getAsDouble();
        return out;
    }

    /** This file was written for exactly this layout. */
    public boolean matches(BuiltTrack t) {
        return !hash.isEmpty() && hash.equals(t.hash());
    }

    /** The car's reference for this layout (null: none, or the file is for another layout). */
    public Car car(BuiltTrack t, String car) {
        return matches(t) ? cars.get(car) : null;
    }

    /** The racing line for ResetPoses (null: none, or the file is for another layout). */
    public ResetPoses.Line line(BuiltTrack t) {
        if (line == null || !matches(t)) return null;
        return ResetPoses.sampled(line.step(), line.lateral(), t.spec.closed());
    }

    /**
     * How long the reference takes for a stretch of the course (Limits): the car's pace in each sector (sector length
     * over its reference time), so a skipped slow corner counts as slow and a skipped straight as fast. Null when the
     * car has no reference here (Limits then uses the car's own pace before it left).
     */
    public Limits.Reference reference(BuiltTrack t, String car) {
        Car c = car(t, car);
        if (c == null || t.length <= 0) return null;
        int n = t.spec.sectors.size() + 1;
        double[] ends = new double[n + 1];
        for (int i = 1; i < n; i++) ends[i] = t.spec.sectors.get(i - 1) * t.length;
        ends[n] = t.length;
        double[] pace = new double[n];
        boolean bySector = c.sectors().length == n;
        for (int i = 0; i < n; i++)
            pace[i] = bySector && c.sectors()[i] > 0 ? (ends[i + 1] - ends[i]) / c.sectors()[i] : t.length / c.lap();
        boolean circuit = t.spec.closed();
        double len = t.length;
        return (from, length) -> {
            if (!(length > 0)) return 0;
            double s = from, left = length, secs = 0;
            int guard = 0;
            while (left > 1e-9 && guard++ < 4 * n + 8) {
                double at = circuit ? ((s % len) + len) % len : Math.max(0, Math.min(len, s));
                int k = n - 1;
                for (int i = 0; i < n; i++) if (at < ends[i + 1]) { k = i; break; }
                double room = ends[k + 1] - at;
                if (!circuit && (at >= len || room <= 1e-9)) room = left;   // past a sprint's finish: the last sector's pace
                double d = Math.min(left, room <= 1e-9 ? left : room);
                secs += d / pace[k];
                left -= d;
                s = at + d;
            }
            return secs;
        };
    }

    /** Sector lengths are positive and the lap is their sum (tests, and a sanity line in the log). */
    public static List<String> problems(RefLaps r) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        r.cars.forEach((car, c) -> {
            double sum = 0;
            for (double s : c.sectors()) sum += s;
            if (c.sectors().length > 0 && Math.abs(sum - c.lap()) > 0.05 + 0.01 * c.lap())
                out.add(car + ": sectors add up to " + sum + ", lap " + c.lap());
        });
        return out;
    }
}
