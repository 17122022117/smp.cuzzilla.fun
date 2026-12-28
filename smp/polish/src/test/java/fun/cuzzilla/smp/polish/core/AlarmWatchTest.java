package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.AlarmWatch.Alert;
import fun.cuzzilla.smp.polish.core.AlarmWatch.Config;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** When a base alarm goes off, played tick by tick (twice a second, like the server does). */
class AlarmWatchTest {
    static final long S = 1000, MIN = 60 * S;
    static final Config C = new Config(3 * S, 15 * S, 60 * S, 10 * MIN, 2 * MIN, 8);
    static final UUID BASE = new UUID(0, 1), ANN = new UUID(0, 2), BOB = new UUID(0, 3);

    final AlarmWatch w = new AlarmWatch();
    long now = 1_000_000_000L;
    final List<Alert> alerts = new ArrayList<>();
    final List<Long> at = new ArrayList<>();

    private void due() {
        Alert a = w.due(BASE, now, C);
        if (a != null) { alerts.add(a); at.add(now); }
    }

    void on(UUID who, long ms, boolean atShop, boolean shops, boolean rides) {
        for (long end = now + ms; now < end; now += 500) { w.seen(BASE, who, now, atShop, shops, rides, C); due(); }
    }

    void walks(UUID who, long ms) { on(who, ms, false, false, false); }

    void out(UUID who, long ms) {
        w.left(BASE, who, now);
        for (long end = now + ms; now < end; now += 500) due();
    }

    @Test void aStrangerIsReportedOnceHoweverLongTheyStay() {
        walks(ANN, 2 * S);
        assertEquals(0, alerts.size(), "not at the first step");
        walks(ANN, 2 * S);
        assertEquals(List.of(new Alert(1, true)), alerts);
        walks(ANN, 3 * 60 * MIN);
        assertEquals(1, alerts.size(), "once per visit");
    }

    /** Shown through walls: exactly who is reported, only while they are there, and no customer. */
    @Test void whoIsShown() {
        assertFalse(w.shows(BASE, ANN));
        walks(ANN, 2 * S);
        assertFalse(w.shows(BASE, ANN), "not at the first step either");
        walks(ANN, 2 * S);
        assertTrue(w.shows(BASE, ANN));
        out(ANN, 500);
        assertFalse(w.shows(BASE, ANN), "off the land");
        walks(ANN, 500);
        assertTrue(w.shows(BASE, ANN), "back within the same visit: known");
        on(BOB, 5 * MIN, true, true, false);
        on(BOB, 50 * S, false, true, false);
        assertFalse(w.shows(BASE, BOB), "a customer");
        on(BOB, 20 * S, false, true, false);
        assertTrue(w.shows(BASE, BOB), "looking around");
        on(BOB, S, true, true, false);
        assertFalse(w.shows(BASE, BOB), "back at the shop");
        w.raid(BASE, BOB, now, C);
        assertTrue(w.shows(BASE, BOB), "a raider next to a shop is a raider");
    }

    @Test void hoppingOverTheBorderIsOneVisit() {
        for (int i = 0; i < 200; i++) { walks(ANN, 1 * S); out(ANN, 1 * S); }
        assertEquals(1, alerts.size());
        out(ANN, 9 * MIN);
        walks(ANN, MIN);
        assertEquals(1, alerts.size(), "nine minutes away is the same visit");
        out(ANN, 10 * MIN);
        walks(ANN, MIN);
        assertEquals(2, alerts.size(), "ten is a new one");
    }

    /** Short steps in and out don't stay under the limit for ever. */
    @Test void theTimeOnTheLandAddsUpOverHops() {
        for (int i = 0; i < 4; i++) { walks(ANN, 1500); out(ANN, 5 * S); }
        assertEquals(1, alerts.size());
    }

    @Test void nobodyIsReportedTwiceWithinTenMinutes() {
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 3000; i++) { walks(ANN, 500 + r.nextInt(20_000)); out(ANN, 500 + r.nextInt(900_000)); }
        assertTrue(alerts.size() > 100, "some of those were new visits: " + alerts.size());
        for (int i = 1; i < at.size(); i++) assertTrue(at.get(i) - at.get(i - 1) >= 10 * MIN, "alert " + i);
    }

    @Test void aCarDrivesThroughQuietlyAndCountsWhenItStopsThere() {
        on(ANN, 14 * S, false, false, true);
        out(ANN, 11 * MIN);
        assertEquals(0, alerts.size(), "193 blocks at 13 m/s");
        on(ANN, 6 * S, false, false, true);
        assertEquals(0, alerts.size());
        walks(ANN, S);
        assertEquals(1, alerts.size(), "drove in and got out");
        out(ANN, 11 * MIN);
        on(ANN, 16 * S, false, false, true);
        assertEquals(2, alerts.size(), "or circles around in it");
    }

    @Test void whoShopsThereEveryDayIsNeverReported() {
        for (int day = 0; day < 30; day++) {
            on(ANN, 20 * S, false, true, false);
            on(ANN, 10 * MIN, true, true, false);
            on(ANN, 20 * S, false, true, false);
            out(ANN, 24 * 60 * MIN);
        }
        assertEquals(0, alerts.size());
    }

    @Test void whoLooksAroundInsteadIsAlsoWhenTheyTouchTheShopNowAndThen() {
        for (int i = 0; i < 4; i++) { on(ANN, 20 * S, false, true, false); on(ANN, 20 * S, true, true, false); }
        assertEquals(1, alerts.size());
        assertTrue(at.get(0) >= 1_000_000_000L + 60 * S + 40 * S, "a minute away from the shop, whatever is in between");
    }

    @Test void aGroupIsOneMessageThenANumber() {
        for (int t = 0; t < 20; t++, now += 500) {
            for (int i = 0; i < 5; i++) if (t > i) w.seen(BASE, new UUID(9, i), now, false, false, false, C);
            due();
        }
        assertEquals(List.of(new Alert(1, true)), alerts);
        for (int t = 0; t < 240; t++, now += 500) due();
        assertEquals(List.of(new Alert(1, true), new Alert(4, true)), alerts, "the others two minutes later, together");
        assertEquals(2 * MIN, at.get(1) - at.get(0));
    }

    @Test void aCrowdStopsAtSoManyMessagesAnHour() {
        for (int i = 0; i < 300; i++) { walks(new UUID(8, i), 5 * S); out(new UUID(8, i), 15 * S); }
        assertTrue(alerts.size() > 30, "the game still hears of all: " + alerts.size());
        for (int i = 0; i < at.size(); i++) {
            int n = 0;
            for (int k = i; k < at.size() && at.get(k) - at.get(i) < 60 * MIN; k++) if (alerts.get(k).dm()) n++;
            assertTrue(n <= 8, n + " messages in one hour");
        }
        assertEquals(300, alerts.stream().mapToInt(Alert::people).sum() + w.waiting(BASE), "nobody is counted twice or left out");
    }

    @Test void aRaidSaysItItselfAndTheSamePeopleAreNotReportedAfterIt() {
        walks(ANN, 2 * S);
        for (int t = 0; t < 1200; t++, now += 500) { w.raid(BASE, ANN, now, C); w.raid(BASE, BOB, now, C); due(); }
        assertEquals(0, alerts.size());
        out(ANN, 9 * MIN);                                   // (a failed raid puts them outside)
        walks(ANN, MIN);
        walks(BOB, MIN);
        assertEquals(0, alerts.size(), "known already");
        out(ANN, 10 * MIN);
        walks(ANN, MIN);
        assertEquals(1, alerts.size(), "the next time is a new visit");
    }

    @Test void whatWaitedWhenTheRaidBeganIsNotSaidAfterwards() {
        walks(ANN, 5 * S);
        walks(BOB, 5 * S);
        assertEquals(1, w.waiting(BASE));
        w.raid(BASE, ANN, now, C);
        out(ANN, 10 * MIN);
        assertEquals(1, alerts.size());
    }

    @Test void switchingItOffAndOnReportsNobodyTwice() {
        walks(ANN, 5 * S);
        w.hush(BASE);
        now += MIN;
        walks(ANN, MIN);
        assertEquals(1, alerts.size());
        walks(BOB, 4 * S);
        assertEquals(2, alerts.size(), "a new face counts");
    }

    @Test void twoBasesDoNotShareAnything() {
        UUID other = new UUID(0, 77);
        for (int t = 0; t < 10; t++, now += 500) { w.seen(BASE, ANN, now, false, false, false, C); w.seen(other, ANN, now, false, false, false, C); }
        assertEquals(new Alert(1, true), w.due(BASE, now, C));
        assertEquals(new Alert(1, true), w.due(other, now, C));
        assertNull(w.due(BASE, now, C));
    }

    /** A server that stood still for a minute hasn't seen anybody walk around for a minute. */
    @Test void aStalledServerCountsForNothing() {
        w.seen(BASE, ANN, now, false, true, false, C);
        now += 59 * S;
        assertFalse(w.seen(BASE, ANN, now, false, true, false, C));
        now += 59 * S;
        assertFalse(w.seen(BASE, ANN, now, false, true, false, C));
    }

    @Test void theSettingsOutliveTheBlock() {
        Alarm a = Alarm.NONE.at("world", 1, 2, 3).withDm(Alarm.Dm.OFF).withFriend(ANN, true).miss(2, 5).miss(1, 9);
        assertTrue(a.watches());
        assertEquals(3, a.missed());
        assertEquals(9, a.missedAt());
        Alarm d = a.down();
        assertFalse(d.watches());
        assertEquals(Alarm.Dm.OFF, d.dm());
        assertEquals(java.util.Set.of(ANN), d.friends());
        assertEquals(0, d.missed());
        assertTrue(a.withOn(false).at("world", 4, 5, 6).watches(), "put up again it watches");
        assertEquals(Alarm.NONE, Alarm.NONE.at("w", 1, 1, 1).down());
    }

    @Test void whenADiscordMessageIsWanted() {
        assertTrue(Alarm.Dm.ALWAYS.sends(false) && Alarm.Dm.ALWAYS.sends(true));
        assertTrue(!Alarm.Dm.AWAY.sends(false) && Alarm.Dm.AWAY.sends(true));
        assertTrue(!Alarm.Dm.OFF.sends(false) && !Alarm.Dm.OFF.sends(true));
        assertEquals(Alarm.Dm.ALWAYS, Alarm.Dm.OFF.next());
    }
}
