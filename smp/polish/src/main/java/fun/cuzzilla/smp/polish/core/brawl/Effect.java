package fun.cuzzilla.smp.polish.core.brawl;

import java.util.UUID;

/** What the match wants done to the world. {@link Match} decides, the plugin carries it out, in this order. */
public sealed interface Effect {
    /** Rooms and spots. SPAWN and PODIUM come with a spot 0-3. */
    enum Place { LOBBY, FIGHTERS, ARENAS, PODIUM, SPAWN, ABOVE }

    /** A line for everybody. {@code who}: the player it is about (may be null), {@code n}: colour, seconds or count. */
    record Say(String key, UUID who, int n) implements Effect {}

    /** A line for one player. */
    record Tell(UUID to, String key, UUID who, int n) implements Effect {}

    record Move(UUID who, Place place, int spot) implements Effect {}

    /** Exactly this fighter's gear and effects, nothing from before. {@code again}: after losing a life. */
    record Dress(UUID who, Fighter fighter, boolean again) implements Effect {}

    /** Empty hands, no effects. */
    record Undress(UUID who) implements Effect {}

    /** Can't be hurt for this many ticks. */
    record Protect(UUID who, int ticks) implements Effect {}

    /** The lamps under a colour on the arena's big wall. */
    record Lamps(int colour, int lives) implements Effect {}

    /** A colour's door in the lobby. */
    record Door(int colour, boolean open) implements Effect {}

    /** Put the arena back the way it was, items and monsters gone, and get it ready. */
    record Prepare(int arena) implements Effect {}

    /** For the book (Book): one more of this for a player. */
    record Count(UUID who, What what) implements Effect {}

    enum What { FIGHT, WIN, FALL, KNOCKED_OFF }

    /** The fight is on (falling items start) or over. */
    record Live(int arena, boolean on) implements Effect {}
}
