package fun.cuzzilla.smp.cars.physics;

/**
 * What the cars are called: THE table, for the server, the client and (sent by the server) the Discord bot and the stats page (owner
 * 2026-12-29: one name per car everywhere, always ours). The private pack has names of its own ({@code display} in its geometry); nobody
 * ever sees those, whatever a newly built pack says. Ids stay ids: configs, records, ghosts, medals and logs are kept under them.
 */
public final class CarNames {
    private CarNames() {}

    /** id, name, kind. The names are {@code client/cars.json}'s (CarNamesTest holds them together). */
    private static final String[][] TABLE = {
        {"quad", "Quad", "quad"},
        {"cagouille", "Cagouille", "classic sedan"},
        {"crocodile", "Crocodile", "jeep"},
        {"prospector", "Prospector", "off-road pickup"},
        {"diplomat", "Diplomat", "sedan"},
        {"diplomat_estate", "Diplomat Estate", "station wagon"},
        {"hippo", "Hippo", "van"},
        {"highwayman", "Highwayman", "convertible"},
        {"thunderclap", "Thunderclap", "muscle car"},
        {"vandal", "Vandal", "sports car"},
        {"longhauler", "Longhauler", "heavy truck"},
    };

    private static String[] row(String id) {
        for (String[] r : TABLE) if (r[0].equals(id)) return r;
        return null;
    }

    /** "Diplomat Estate". An id that isn't in the table: its words, capitalised. */
    public static String name(String id) {
        String[] r = row(id);
        if (r != null) return r[1];
        StringBuilder b = new StringBuilder();
        for (String w : id.split("_")) if (!w.isEmpty()) b.append(b.length() == 0 ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w, 1, w.length());
        return b.toString();
    }

    /** "station wagon", or null when the name says it already (the quad) or the id isn't in the table. */
    public static String kind(String id) {
        String[] r = row(id);
        return r == null || r[1].equalsIgnoreCase(r[2]) ? null : r[2];
    }

    /** Where there is room for both: "Diplomat (sedan)". */
    public static String full(String id) {
        String k = kind(id);
        return k == null ? name(id) : name(id) + " (" + k + ")";
    }

    /** The id with this name, or null. */
    public static String idOf(String name) {
        for (String[] r : TABLE) if (r[1].equals(name)) return r[0];
        return null;
    }
}
