package fun.cuzzilla.smp.polish.core.brawl;

/** The eight fighters, in the order of their portraits. Gear: {@link Kits}. */
public enum Fighter {
    SKELETON, ZOMBIE, SPIDER, CREEPER, ENDERMAN, BLAZE, CACTUS, WITHER;

    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** "blaze" → BLAZE, null if there is no such fighter. */
    public static Fighter of(String id) {
        for (Fighter f : values()) if (f.id().equalsIgnoreCase(id)) return f;
        return null;
    }
}
