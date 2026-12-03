package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * Broadcast line templates. The most specific key wins:
 * {@code key-N@player} → {@code key@player} → {@code key-N} → {@code key}. Each key holds a list; one is picked at random.
 */
public final class Lines {
    private final Map<String, List<String>> lines;
    private final RandomGenerator rnd;

    public Lines(Map<String, List<String>> lines, RandomGenerator rnd) {
        this.lines = lines;
        this.rnd = rnd;
    }

    public Optional<String> pick(String key, Long step, String player) {
        List<String> order = new ArrayList<>();
        String p = player == null ? null : player.toLowerCase(Locale.ROOT);
        if (step != null && p != null) order.add(key + "-" + step + "@" + p);
        if (p != null) order.add(key + "@" + p);
        if (step != null) order.add(key + "-" + step);
        order.add(key);
        for (String k : order) {
            List<String> l = lines.get(k);
            if (l != null && !l.isEmpty()) return Optional.of(l.get(rnd.nextInt(l.size())));
        }
        return Optional.empty();
    }
}
