package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.BaseBook.Base;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * What stands between a base and a raid, kept with its owner (docs/BASE-PROTECTION.md § 2-3): their Signal Jammer, the rest after
 * a raid, who has to wait before raiding them again, and the land they just lost.
 *
 * @param jamUntil    their jammer runs until then
 * @param jamFrom     a new one works from then on
 * @param free        their next base starts with a free one
 * @param restUntil   no raid at all until then
 * @param raided      raider -> when they may raid this owner again
 * @param ruin        the base that fell: nobody builds one there as long as its owner can't
 */
public record BaseShield(long jamUntil, long jamFrom, boolean free, long restUntil, Map<UUID, Long> raided, Base ruin) {
    public static final BaseShield NONE = new BaseShield(0, 0, false, 0, Map.of(), null);

    /** Why no raid can start, or OK. */
    public enum Raid { OK, JAMMED, RESTING, AGAIN }

    public enum Jam { OK, RUNNING, BREAK }

    public BaseShield { raided = Map.copyOf(raided); }

    public Raid raid(UUID who, long now) {
        if (jamUntil > now) return Raid.JAMMED;
        if (raided.getOrDefault(who, 0L) > now) return Raid.AGAIN;
        return restUntil > now ? Raid.RESTING : Raid.OK;
    }

    public Jam jam(long now) { return jamUntil > now ? Jam.RUNNING : jamFrom > now ? Jam.BREAK : Jam.OK; }

    public BaseShield jammed(long now, long ms, long breakMs) {
        return new BaseShield(now + ms, now + ms + breakMs, free, restUntil, raided, ruin);
    }

    /** They raid somebody: theirs is over now. */
    public BaseShield unjammed(long now, long breakMs) {
        return jamUntil <= now ? this : new BaseShield(now, now + breakMs, free, restUntil, raided, ruin);
    }

    /** A raid that failed. */
    public BaseShield held(Iterable<UUID> raiders, long again, long rest, long now) {
        Map<UUID, Long> m = new HashMap<>(raided);
        m.values().removeIf(t -> t <= now);
        for (UUID u : raiders) m.put(u, again);
        return new BaseShield(jamUntil, jamFrom, free, rest, m, ruin);
    }

    /** It fell. */
    public BaseShield fell(Base b) { return new BaseShield(0, 0, true, 0, Map.of(), b); }

    /** A new base stands. The free one runs whatever the break says. */
    public BaseShield placed(long now, long freeMs, long breakMs) {
        BaseShield s = new BaseShield(jamUntil, jamFrom, false, restUntil, raided, null);
        return free && jamUntil < now + freeMs ? s.jammed(now, freeMs, breakMs) : s;
    }
}
