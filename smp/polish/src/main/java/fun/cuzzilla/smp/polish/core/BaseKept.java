package fun.cuzzilla.smp.polish.core;

import java.util.List;
import java.util.Map;

/**
 * What a newer version wrote into a player's record of bases.yml and this one doesn't know (its jar was rolled back to this
 * one): carried along through every change and written back as it was. Nothing in here is handed out, counted or shown; it
 * waits for the version that knows it.
 *
 * @param record what stands beside "base", "owed"... (a section "turrets")
 * @param base   details of the base block that stands; they go with it
 * @param shield the same of "shield"
 * @param alarm  the same of "alarm"
 * @param owed   things owed that this version couldn't hand out whole: a kind it doesn't know, or more about it than it knows
 */
public record BaseKept(Map<String, Object> record, Map<String, Object> base, Map<String, Object> shield, Map<String, Object> alarm, List<Map<String, Object>> owed) {
    public static final BaseKept NONE = new BaseKept(Map.of(), Map.of(), Map.of(), Map.of(), List.of());

    /** Another base, or none: what was known about the old one goes. */
    BaseKept withoutBase() { return base.isEmpty() ? this : new BaseKept(record, Map.of(), shield, alarm, owed); }

    /** How many entries. */
    public int size() { return record.size() + base.size() + shield.size() + alarm.size() + owed.size(); }
}
