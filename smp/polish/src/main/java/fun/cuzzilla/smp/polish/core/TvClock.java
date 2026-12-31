package fun.cuzzilla.smp.polish.core;

/**
 * Where a TV's video is, for everybody at once (docs/TV-PLAN.md § Keeping everyone in step): the second it was at when
 * it last changed, and when that was. Immutable; every change gives a new one. A live channel has no position.
 *
 * @param input what the screen shows: {@link #VIDEO}, later an HDMI socket (docs/CONSOLE-PLAN.md); switching keeps the video
 */
public record TvClock(int input, boolean playing, long atMs, long sinceMs) {
    public static final int VIDEO = 0;
    /** A client this far off seeks; closer than that it leaves the picture alone (a seek is a visible hiccup). */
    public static final long SLACK_MS = 1500;

    public static TvClock start(long positionMs, long now) {
        return new TvClock(VIDEO, true, Math.max(0, positionMs), now);
    }

    public long position(long now) {
        return playing ? atMs + Math.max(0, now - sinceMs) : atMs;
    }

    public TvClock pause(long now) { return playing ? new TvClock(input, false, position(now), now) : this; }

    public TvClock play(long now) { return playing ? this : new TvClock(input, true, atMs, now); }

    public TvClock seek(long toMs, long now) { return new TvClock(input, playing, Math.max(0, toMs), now); }

    public TvClock input(int to) { return new TvClock(to, playing, atMs, sinceMs); }

    public static boolean off(long shouldBe, long is) { return Math.abs(shouldBe - is) > SLACK_MS; }
}
