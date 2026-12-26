package fun.cuzzilla.smp.polish.core.plot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EditCommandsTest {
    private static final Set<String> KNOWN = Set.of("stone", "dirt", "air", "oak_stairs", "tnt", "glass");

    private static EditCommands.Parsed p(String line) {
        return EditCommands.parse(line, KNOWN::contains, b -> !b.equals("tnt"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"//wand", "//pos1", "//pos2 1,64,-9", "//hpos1", "//size", "//desel", "//expand 10", "//expand vert",
            "//expand 10 5 up", "//expand 10 up", "//contract 3 north", "//shift 5 e", "//set stone", "//SET Stone",
            "//set 50%stone,50%dirt", "//set oak_stairs[facing=north,half=top]", "//set minecraft:stone,dirt", "//replace dirt stone",
            "//replace #existing stone", "//replace !air stone", "//replace ##wool stone", "//walls stone", "//faces glass",
            "//overlay dirt", "//hollow", "//hollow 2", "//hollow 2 glass", "//move 5 up", "//move 5 up stone -s", "//move", "//stack",
            "//stack 3 north -a", "//stack 3 -sa", "//smooth 2", "//copy", "//cut", "//cut stone", "//paste -a", "//paste",
            "//rotate 90", "//rotate -90", "//flip", "//flip up", "//undo", "//undo 3", "//redo", "//cyl stone 5", "//cyl stone 5,3 10 -h",
            "//hcyl stone 5 3", "//sphere stone 5", "//sphere stone 5,6,7 -r", "//hsphere stone 4.5", "//pyramid stone 9",
            "//hpyramid stone 9", "//mask", "//mask dirt", "//mask #solid", "/brush sphere stone 3", "/brush cylinder stone 3 4", "/brush none"})
    void whatBuildersUse(String line) {
        EditCommands.Parsed r = p(line);
        assertTrue(r.ok(), line + " -> " + r);
        assertFalse(r.line().isEmpty());
    }

    /** Everything that reads elsewhere, runs a formula, carries data, writes files or isn't a building command. */
    @ParameterizedTest
    @ValueSource(strings = {"//schem load x", "//schematic list", "//generate stone 1", "//g stone 1", "//deform y-=1", "//regen", "//lazycopy",
            "//fill stone 5", "//drain 5", "//calc 1", "//forest", "//setbiome plains", "/tool tree", "/superpickaxe", "/sp", "/up 5", "/ascend",
            "/thru", "/jumpto", "//limit 9", "//fast", "/butcher", "/remove all 5", "/worldedit reload", "/we", "/fawe", "/cs x", "//gmask",
            "/clearhistory", "/snapshot list", "//restore", "//world x", "//perf off", "//update off", "//timeout 1", "//sel poly",
            "//chunk", "//line stone", "//curve stone", "//naturalize", "//center stone", "//download", "//distr", "//paste x y", "//green",
            "/toggleplace", "/searchitem x", "/fastasyncworldedit:/set stone", "/worldedit:/set stone", "/brush gravity", "/brush clipboard"})
    void nothingElseIsACommand(String line) {
        assertFalse(p(line).ok(), line);
    }

    @ParameterizedTest
    @ValueSource(strings = {"//set #clipboard", "//set #offset[200][0][0][#existing]", "//set #copy", "//set {x}", "//set =y", "//set stone|x",
            "//set chest{Items:[]}", "//set #existing", "//set hand", "//set pos1", "//set ##wool", "//set 1:2", "//set 35", "//set #hand",
            "//set oak_sign|a|b", "//set ^stone", "//set *oak_stairs", "//set $plains", "//set stone,#clipboard", "//set [", "//set ,", "//set stone,",
            "//set oak_stairs[facing=north", "//set nosuchblock", "//set https://x", "//replace #offset[1][0][0][stone] stone",
            "//replace =x>5 stone", "//replace $plains stone", "//replace %50 stone", "//replace <dirt stone", "//replace >dirt stone",
            "//replace 50%dirt stone", "//replace #region stone", "//replace !!air stone", "//mask #dregion", "/brush sphere #clipboard 3"})
    void patternsAreBlocksAndNothingElse(String line) {
        EditCommands.Parsed r = p(line);
        assertEquals(EditCommands.No.BLOCK, r.no(), line + " -> " + r);
    }

    @Test
    void turnedOffBlocksCanBeReplacedButNotPlaced() {
        assertEquals(EditCommands.No.BLOCK_OFF, p("//set tnt").no());
        assertEquals(EditCommands.No.BLOCK_OFF, p("//set 1%tnt,99%stone").no());
        assertEquals(EditCommands.No.BLOCK_OFF, p("//replace stone minecraft:tnt").no());
        assertEquals("tnt", p("//set tnt").word());
        assertTrue(p("//replace tnt stone").ok());
    }

    @ParameterizedTest
    @ValueSource(strings = {"//sphere stone 65", "//cyl stone 5 999", "//stack 65", "//stack 0", "//smooth 11", "//undo 11", "//hollow 65",
            "/brush sphere stone 7", "/brush cylinder stone 3 14", "//expand 385", "//cyl stone 5,99"})
    void numbersHaveAnEnd(String line) {
        assertEquals(EditCommands.No.NUMBER, p(line).no(), line);
    }

    @ParameterizedTest
    @ValueSource(strings = {"//copy -e", "//copy -b", "//move 5 up -e", "//stack 2 -m", "//paste -e", "//set stone -x", "//paste -ab", "//cut -e"})
    void entitiesBiomesAndMasksStayOut(String line) {
        assertEquals(EditCommands.No.FLAG, p(line).no(), line);
    }

    @Test
    void wrongUseShowsHowItGoes() {
        for (String line : new String[]{"//set", "//set stone stone", "//replace stone", "//rotate 45", "//expand", "//pos1 a", "//stack up up",
                "//sphere stone x", "//undo Someone", "//undo 1 Someone", "//expand x"}) {
            EditCommands.Parsed r = p(line);
            assertFalse(r.ok(), line);
            assertEquals(EditCommands.No.USAGE, r.no(), line);
            assertFalse(r.usage().isEmpty(), line);
        }
        assertEquals("plot-we-block-off", EditCommands.No.BLOCK_OFF.key());
    }

    @Test
    void theLineIsBuiltAgainNotPassedOn() {
        assertEquals("/set stone", p("//set   STONE  ").line());
        assertEquals("/move 5 up -as", p("//move -s 5 -a up").line());
        assertEquals("gmask dirt", p("//mask dirt").line());
        assertEquals(EditCommands.Kind.COPY, p("//cut").kind());
        assertEquals("fastasyncworldedit:/set", EditCommands.label("/fastasyncworldedit:/set stone"));
        assertFalse(p("//set " + "stone,".repeat(200) + "stone").ok(), "endless lines");
        assertTrue(EditCommands.names().contains("/set"));
    }

    @Test
    void completionOffersOnlyWhatWouldBeTaken() {
        for (String ok : new String[]{"stone", "minecraft:stone", "oak_stairs[", "stone,dirt", "north", "12", "#solid", "##wool", "vert",
                "oak_stairs[facing=north,half=top],stone"})
            assertTrue(EditCommands.suggests(ok, KNOWN::contains, b -> !b.equals("tnt")), ok);
        for (String no : new String[]{"tnt", "stone,tnt", "#clipboard", "#offset", "hand", "pos1", "{", "=x"})
            assertFalse(EditCommands.suggests(no, KNOWN::contains, b -> !b.equals("tnt")), no);
    }
}
