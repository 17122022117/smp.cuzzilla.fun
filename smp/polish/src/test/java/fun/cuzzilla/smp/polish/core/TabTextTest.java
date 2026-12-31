package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TabTextTest {
    static String plain(String s) {
        return s.replaceAll("&#[0-9a-f]{6}", "");
    }

    /** Only the brand palette (docs/BRANDING.md), like every other line smp-polish draws. */
    static void brandOnly(String s) {
        Matcher m = Pattern.compile("&#([0-9a-f]{6})").matcher(s);
        while (m.find()) assertTrue(java.util.Set.of("e9ecef", "9aa3a8", "4f7a52", "8fd19e", "c8a24a", "c0504d")
                .contains(m.group(1)), "off-brand colour in " + s);
    }

    @Test
    void kd() {
        assertEquals("0.00", TabText.kd(0, 0));
        assertEquals("7.00", TabText.kd(7, 0));
        assertEquals("2.40", TabText.kd(12, 5));
        assertEquals("0.33", TabText.kd(1, 3));
    }

    @Test
    void clockRoundsUpAndNeverGoesNegative() {
        assertEquals("10:00", TabText.clock(600_000));
        assertEquals("7:42", TabText.clock(461_100));
        assertEquals("0:01", TabText.clock(400));
        assertEquals("0:00", TabText.clock(0));
        assertEquals("0:00", TabText.clock(-5));
    }

    @Test
    void smpKeepsTheSeasonStats() {
        assertEquals("day 3", plain(TabText.smpInfo("day 3")));
        assertEquals("  ☠ 2  ⏱ 1h 5m", plain(TabText.smpSuffix(2, "1h 5m")));
        assertEquals("☠ 2", plain(TabText.deathsFancy(2)));
        brandOnly(TabText.smpSuffix(2, "1h"));
    }

    @Test
    void kitpvpShowsKillsKdAndBestStreak() {
        String s = TabText.kitpvpInfo(12, 5, 7);
        assertEquals("⚔ kitpvp  ·  12 kills  ·  K/D 2.40  ·  best streak 7", plain(s));
        assertEquals("⚔ kitpvp  ·  1 kill  ·  K/D 1.00  ·  best streak 1", plain(TabText.kitpvpInfo(1, 0, 1)));
        assertEquals("  ⚔ 12  ☠ 5", plain(TabText.fightSuffix(12, 5)));
        assertEquals("⚔ 12", plain(TabText.killsFancy(12)));
        brandOnly(s);
    }

    @Test
    void deathmatchShowsTimeLeftYourScoreAndTheLeader() {
        assertEquals("deathmatch  ·  7:42 left  ·  you 3  ·  leader smpsniper 11",
                plain(TabText.deathmatchInfo(false, 461_100, 3, "smpgunner", "smpsniper", 11)));
        assertEquals("deathmatch  ·  9:59 left  ·  you 11  ·  you lead",
                plain(TabText.deathmatchInfo(false, 599_000, 11, "smpsniper", "smpsniper", 11)));
        assertEquals("deathmatch  ·  10:00 left  ·  you 0  ·  leader nobody yet",
                plain(TabText.deathmatchInfo(false, 600_000, 0, "smpgunner", null, 0)));
        assertEquals("deathmatch  ·  round over, next in 0:07",
                plain(TabText.deathmatchInfo(true, 6_500, 3, "smpgunner", "smpsniper", 11)));
        brandOnly(TabText.deathmatchInfo(false, 1, 1, "a", "a", 1));
        brandOnly(TabText.deathmatchInfo(false, 1, 1, "a", "b", 1));
    }

    @Test
    void racingShowsTheTrackAndYourBestThere() {
        assertEquals("racing  ·  Foundry  ·  your best lap 1:02.346", plain(TabText.raceInfo("Foundry", "best lap", "1:02.346")));
        assertEquals("racing  ·  Foundry  ·  your best race lap none yet", plain(TabText.raceInfo("Foundry", "best race lap", null)));
        assertEquals("racing  ·  The Lot", plain(TabText.raceInfo("The Lot", null, null)));
        assertEquals("racing  ·  12 races  ·  1 win  ·  4 podiums", plain(TabText.raceLobbyInfo(12, 1, 4)));
        assertEquals("racing  ·  1 race  ·  0 wins  ·  1 podium", plain(TabText.raceLobbyInfo(1, 0, 1)));
        assertEquals("  🏆 3", plain(TabText.raceSuffix(3)));
        assertEquals("  drift 12,340", plain(TabText.driftSuffix("12,340", 3)));
        assertEquals("  🏆 3", plain(TabText.driftSuffix(null, 3)), "no run on this map yet");
        for (String s : new String[] {TabText.raceInfo("a", "b", "c"), TabText.raceLobbyInfo(1, 2, 3), TabText.raceSuffix(1), TabText.driftSuffix("1", 1)}) brandOnly(s);
    }

    @Test
    void seasonZeroIsLastYearsWorldAndItsVisitors() {
        assertEquals("season 0  ·  last year's world  ·  12 visitors so far", plain(TabText.museumInfo(12)));
        assertEquals("season 0  ·  last year's world  ·  1 visitor so far", plain(TabText.museumInfo(1)));
        brandOnly(TabText.museumInfo(3));
    }

    @Test
    void aServerWithoutItsOwnNumbersShowsItsName() {
        assertEquals("racing", plain(TabText.placeInfo("racing")));
    }

    @Test
    void brawlShowsWinsFightsAndLives() {
        assertEquals("brawl  ·  2 wins  ·  7 fights  ·  12 knocked off", plain(TabText.brawlInfo(2, 7, 12)));
        assertEquals("brawl  ·  1 win  ·  1 fight  ·  0 knocked off", plain(TabText.brawlInfo(1, 1, 0)));
        assertEquals("  ♥ 5", plain(TabText.livesSuffix(5)));
        brandOnly(TabText.brawlInfo(2, 7, 12) + TabText.livesSuffix(5));
    }
}
