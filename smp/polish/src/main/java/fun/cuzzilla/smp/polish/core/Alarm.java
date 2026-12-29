package fun.cuzzilla.smp.polish.core;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The base alarm as it is kept with its base's owner (docs/BASE-PROTECTION.md § 3b): where it stands, how it tells them, which
 * friends asked to be told too, and who came by without them hearing of it. The settings outlive the block: whoever
 * switched the Discord messages off doesn't get them back by moving it.
 *
 * @param up       it stands (then world, x, y, z say where)
 * @param on       it watches
 * @param dm       when the owner gets a private Discord message
 * @param friends  friends who want to be told too
 * @param missed   how many people came by that the owner wasn't told of, {@code missedAt} the last time
 * @param closed   the last Discord message couldn't be delivered: their messages are closed
 */
public record Alarm(boolean up, String world, int x, int y, int z, boolean on, Dm dm, Set<UUID> friends, int missed, long missedAt, boolean closed) {
    public enum Dm {
        ALWAYS, AWAY, OFF;

        /** The next one, for a button. */
        public Dm next() { return values()[(ordinal() + 1) % values().length]; }

        /** @param away the owner is offline or AFK */
        public boolean sends(boolean away) { return this == ALWAYS || this == AWAY && away; }
    }

    public static final Alarm NONE = new Alarm(false, "", 0, 0, 0, true, Dm.ALWAYS, Set.of(), 0, 0, false);

    public Alarm { friends = Set.copyOf(friends); }

    public String key() { return world + ":" + x + ":" + y + ":" + z; }

    public boolean watches() { return up && on; }

    public Alarm at(String w, int bx, int by, int bz) { return new Alarm(true, w, bx, by, bz, true, dm, friends, 0, 0, closed); }

    /** Not standing any more. What it hadn't told yet is about a base that isn't there now. */
    public Alarm down() { return new Alarm(false, "", 0, 0, 0, true, dm, friends, 0, 0, closed); }

    public Alarm withOn(boolean o) { return new Alarm(up, world, x, y, z, o, dm, friends, missed, missedAt, closed); }
    public Alarm withDm(Dm d) { return new Alarm(up, world, x, y, z, on, d, friends, missed, missedAt, closed); }
    public Alarm withClosed(boolean c) { return new Alarm(up, world, x, y, z, on, dm, friends, missed, missedAt, c); }

    public Alarm withFriend(UUID u, boolean in) {
        Set<UUID> s = new HashSet<>(friends);
        if (in) s.add(u); else s.remove(u);
        return new Alarm(up, world, x, y, z, on, dm, s, missed, missedAt, closed);
    }

    public Alarm miss(int people, long now) { return new Alarm(up, world, x, y, z, on, dm, friends, missed + people, now, closed); }
    public Alarm heard() { return new Alarm(up, world, x, y, z, on, dm, friends, 0, 0, closed); }
}
