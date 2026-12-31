package fun.cuzzilla.smp.polish.core;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What somebody pasted into a TV (docs/TV-PLAN.md): out comes a YouTube video id and nothing else. The pasted text is never kept, sent on or opened; players' clients build the player's address from their own
 * template, and check the id again. A further site is a further {@link Kind}. No Bukkit.
 */
public final class TvLink {
    public enum Kind { YOUTUBE }

    /** Why a link was refused: the message key's last part. */
    public enum Problem { EMPTY, NOT_A_LINK, OTHER_SITE, NO_VIDEO }

    /** @param start seconds into the video (a link's t=), 0 = from the beginning */
    public record Source(Kind kind, String id, int start) {
        public Source {
            if (!valid(kind, id)) throw new IllegalArgumentException("not a " + kind + " id");
            if (start < 0 || start > MAX_START) start = 0;
        }
    }

    public record Parsed(Source source, Problem problem) {
        static Parsed no(Problem p) { return new Parsed(null, p); }
    }

    public static final int MAX_LENGTH = 300, MAX_START = 24 * 3600;
    private static final Pattern YT_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern URL = Pattern.compile("(?:https?://)?([a-z0-9.-]{1,60})(/[^?#]*)?(?:\\?([^#]*))?(?:#.*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern HMS = Pattern.compile("(?:(\\d{1,2})h)?(?:(\\d{1,4})m)?(?:(\\d{1,6})s?)?");
    private static final Set<String> YT_HOSTS = Set.of("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
            "youtube-nocookie.com", "www.youtube-nocookie.com");

    private TvLink() {}

    public static boolean valid(Kind kind, String id) {
        return kind == Kind.YOUTUBE && id != null && YT_ID.matcher(id).matches();
    }

    public static Parsed parse(String text) {
        String s = text == null ? "" : text.strip();
        if (s.isEmpty()) return Parsed.no(Problem.EMPTY);
        if (s.length() > MAX_LENGTH) return Parsed.no(Problem.NOT_A_LINK);
        Matcher m = URL.matcher(s);
        if (!m.matches() || !m.group(1).contains(".")) return Parsed.no(Problem.NOT_A_LINK);
        String host = m.group(1).toLowerCase(Locale.ROOT);
        String[] path = (m.group(2) == null ? "" : m.group(2).substring(1)).split("/");
        String query = m.group(3);
        if (host.equals("youtu.be")) return youtube(path[0], query);
        if (YT_HOSTS.contains(host)) {
            if (path[0].equals("watch")) return youtube(param(query, "v"), query);
            if (path.length > 1 && Set.of("shorts", "live", "embed", "v").contains(path[0])) return youtube(path[1], query);
            return Parsed.no(Problem.NO_VIDEO);
        }
        return Parsed.no(Problem.OTHER_SITE);
    }

    private static Parsed youtube(String id, String query) {
        if (!valid(Kind.YOUTUBE, id)) return Parsed.no(Problem.NO_VIDEO);
        String t = param(query, "t");
        return new Parsed(new Source(Kind.YOUTUBE, id, seconds(t != null ? t : param(query, "start"))), null);
    }

    private static String param(String query, String name) {
        if (query == null) return null;
        for (String p : query.split("&")) if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        return null;
    }

    /** "90", "90s", "1h2m3s"; anything else, or too far in, is the beginning. */
    static int seconds(String t) {
        if (t == null || t.isEmpty()) return 0;
        Matcher m = HMS.matcher(t);
        if (!m.matches()) return 0;
        long n = num(m.group(1)) * 3600 + num(m.group(2)) * 60 + num(m.group(3));
        return n > MAX_START ? 0 : (int) n;
    }

    private static long num(String s) {
        return s == null ? 0 : Long.parseLong(s);
    }
}
