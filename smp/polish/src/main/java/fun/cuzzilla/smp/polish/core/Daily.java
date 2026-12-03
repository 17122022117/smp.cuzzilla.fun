package fun.cuzzilla.smp.polish.core;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The daily title: who gained the most of a stat since the last snapshot. */
public final class Daily {
    private Daily() {}

    public record Leader<K>(List<K> keys, long delta) {}

    /** Biggest positive gain from {@code base} to {@code now}; ties share the title. Players missing from base start at 0. */
    public static <K> Optional<Leader<K>> top(Map<K, Long> base, Map<K, Long> now) {
        long best = 0;
        List<K> keys = new ArrayList<>();
        for (var e : now.entrySet()) {
            long d = e.getValue() - base.getOrDefault(e.getKey(), 0L);
            if (d <= 0 || d < best) continue;
            if (d > best) { best = d; keys.clear(); }
            keys.add(e.getKey());
        }
        return keys.isEmpty() ? Optional.empty() : Optional.of(new Leader<>(List.copyOf(keys), best));
    }

    /** The next moment strictly after {@code now} that is {@code at} o'clock in {@code zone}. */
    public static Instant nextAt(Instant now, LocalTime at, ZoneId zone) {
        ZonedDateTime z = now.atZone(zone).with(at).withNano(0);
        if (!z.toInstant().isAfter(now)) z = z.plusDays(1);
        return z.toInstant();
    }
}
