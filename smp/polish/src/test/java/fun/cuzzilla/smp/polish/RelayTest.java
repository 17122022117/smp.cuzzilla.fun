package fun.cuzzilla.smp.polish;

import com.google.gson.JsonParser;
import fun.cuzzilla.smp.polish.core.race.Records;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Discord bridge, plugin side: payload JSON and the in-game line for Discord messages. */
class RelayTest {
    static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test void luckyPayloadCarriesOnlyWhoAndWhat() {
        var o = JsonParser.parseString(DiscordRelay.luckyPayload("smp\"tester", "netherite")).getAsJsonObject();
        assertEquals("lucky", o.get("type").getAsString());
        assertEquals("smp\"tester", o.get("player").getAsString());
        assertEquals("netherite", o.get("outcome").getAsString());
        assertEquals(3, o.size());
    }

    /** A base alarm says how many, to whom and in whose base: never who it was. */
    @Test void theAlarmNamesNoIntruder() {
        var o = JsonParser.parseString(DiscordRelay.baseAlarmPayload("amy", null, 3, false)).getAsJsonObject();
        assertEquals(java.util.Set.of("type", "player", "people"), o.keySet());
        assertEquals("base-alarm", o.get("type").getAsString());
        assertEquals("amy", o.get("player").getAsString());
        assertEquals(3, o.get("people").getAsInt());
        o = JsonParser.parseString(DiscordRelay.baseAlarmPayload("bob", "amy", 1, true)).getAsJsonObject();
        assertEquals("amy", o.get("base").getAsString());
        assertTrue(o.get("test").getAsBoolean());
        assertEquals(DiscordRelay.Dm.SENT, DiscordRelay.dm(204));
        assertEquals(DiscordRelay.Dm.CLOSED, DiscordRelay.dm(409));
        for (int bad : new int[]{200, 400, 403, 429, 500, 502}) assertEquals(DiscordRelay.Dm.FAILED, DiscordRelay.dm(bad));
    }

    @Test void theAlarmSaysWhereFromTheBaseBlock() {
        var b = new fun.cuzzilla.smp.polish.core.BaseBook.Base("world", 100, 64, -200, 0, 0);
        java.util.function.BiFunction<Integer, Integer, String> at = (dx, dz) -> BaseAlarm.where(b, new org.bukkit.Location(null, 100.5 + dx, 70, -199.5 + dz));
        assertEquals("48 blocks north of the base block", at.apply(0, -48));
        assertEquals("48 blocks east of the base block", at.apply(48, 3));
        assertEquals("20 blocks south of the base block", at.apply(0, 20));
        assertEquals("20 blocks west of the base block", at.apply(-20, 0));
        assertEquals("14 blocks north-east of the base block", at.apply(10, -10));
        assertEquals("14 blocks south-west of the base block", at.apply(-10, 10));
        assertEquals("right at the base block", at.apply(2, 2));
    }

    /** Racing's track record line: who, where, which car and class, the lap to the millisecond (the bot words it). */
    @Test void recordPayloadCarriesTheLap() {
        var o = JsonParser.parseString(DiscordRelay.recordPayload("amy", "Harbour Loop", "vandal", "sport", 62.34567, Records.Board.RACE)).getAsJsonObject();
        assertEquals("record", o.get("type").getAsString());
        assertEquals("amy", o.get("player").getAsString());
        assertEquals("Harbour Loop", o.get("track").getAsString());
        assertEquals("vandal", o.get("car").getAsString(), "the id stays");
        assertEquals("Vandal (sports car)", o.get("carName").getAsString(), "what the line says");
        assertEquals("sport", o.get("class").getAsString());
        assertEquals(62.346, o.get("lap").getAsDouble(), 1e-9);
        assertEquals("race", o.get("board").getAsString(), "which record: the bot names it");
        assertFalse(JsonParser.parseString(DiscordRelay.recordPayload("a", "t", "quad", null, 1, Records.Board.TRIAL)).getAsJsonObject().has("class"));
    }

    @Test void chatPayloadEscapes() {
        String json = DiscordRelay.chatPayload("smptester", "the menace", "he said \"hi\"\n\\ <red> ✦");
        var o = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("chat", o.get("type").getAsString());
        assertEquals("smptester", o.get("name").getAsString());
        assertEquals("the menace", o.get("flair").getAsString());
        assertFalse(JsonParser.parseString(DiscordRelay.chatPayload("a", null, "x")).getAsJsonObject().has("flair"));
        assertEquals("he said \"hi\"\n\\ <red> ✦", o.get("msg").getAsString());
    }

    @Test void finalDailyPayloadIsFlagged() {
        var o = JsonParser.parseString(DiscordRelay.dailyPayload(30, 30, List.of("over"), true)).getAsJsonObject();
        assertTrue(o.get("final").getAsBoolean());
        assertFalse(JsonParser.parseString(DiscordRelay.dailyPayload(3, 30, List.of())).getAsJsonObject().has("final"));
    }

    @Test void dailyPayload() {
        var o = JsonParser.parseString(DiscordRelay.dailyPayload(3, 14, List.of("a died 4 times", "b played 5h"))).getAsJsonObject();
        assertEquals(3, o.get("day").getAsInt());
        assertEquals(14, o.get("length").getAsInt());
        assertEquals(2, o.getAsJsonArray("lines").size());
    }

    @Test void discordTextCannotInjectFormatting() throws Exception {
        String line = ConfigTest.config().getString("discord.chat-line");
        assertNotNull(line);
        var c = DiscordRelay.render(line, "<bold>evil</bold>", "<red>hi</red> <click:run_command:'/op me'>x</click> @everyone");
        String plain = PLAIN.serialize(c);
        assertEquals("[SMP] [D] <bold>evil</bold> » <red>hi</red> <click:run_command:'/op me'>x</click> @everyone", plain);
        assertFalse(c.toString().contains("RUN_COMMAND"), "no click event made it in");
    }

    @Test void otherServerChatIsTaggedAndCannotInjectFormatting() throws Exception {
        String line = ConfigTest.config().getString("discord.server-line");
        assertNotNull(line);
        var c = DiscordRelay.serverLine(line, "arena", "<bold>evil</bold>", "<click:run_command:'/op me'>gg</click>");
        assertEquals("[SMP] [arena] <bold>evil</bold> » <click:run_command:'/op me'>gg</click>", PLAIN.serialize(c));
        assertFalse(c.toString().contains("RUN_COMMAND"));
        assertTrue(c.toString().contains("chat from the arena"), "the hover names the server");
        // owner 2026-12-21: every game server's chat crosses, future side servers too: any short lowercase tag
        for (String ok : new String[] {"smp", "arena", "deathmatch", "season_0", "build2"}) {
            assertTrue(DiscordRelay.SERVER_TAG.matcher(ok).matches(), ok);
        }
        for (String bad : new String[] {"", "Arena", "season 0", "<red>", "a".repeat(17), "x;op"}) {
            assertFalse(DiscordRelay.SERVER_TAG.matcher(bad).matches(), bad);
        }
    }
}
