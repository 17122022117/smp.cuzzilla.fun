package fun.cuzzilla.smp.polish.core;

/** Text formatting shared by chat, /stats and the TAB placeholders. */
public final class Fmt {
    private Fmt() {}

    /** Minecraft ticks (20/s) to a compact playtime: "37m", "4h12m", "52h05m". */
    public static String playtime(long ticks) {
        long minutes = Math.max(0, ticks) / 20 / 60;
        long h = minutes / 60, m = minutes % 60;
        return h == 0 ? m + "m" : h + "h" + (m < 10 ? "0" : "") + m + "m";
    }

    public static long hours(long ticks) {
        return Math.max(0, ticks) / 20 / 3600;
    }

    /** "a", "a and b", "a, b and c". */
    public static String join(java.util.List<String> names) {
        if (names.isEmpty()) return "";
        if (names.size() == 1) return names.get(0);
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }
}
