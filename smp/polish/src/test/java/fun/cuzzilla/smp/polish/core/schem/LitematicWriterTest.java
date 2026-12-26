package fun.cuzzilla.smp.polish.core.schem;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

class LitematicWriterTest {
    // ---- a small NBT reader, only for these tests
    static Object payload(DataInputStream in, int type) throws IOException {
        return switch (type) {
            case 3 -> in.readInt();
            case 8 -> in.readUTF();
            case 9 -> {
                int t = in.readByte();
                List<Object> l = new ArrayList<>();
                for (int n = in.readInt(); n > 0; n--) l.add(payload(in, t));
                yield l;
            }
            case 10 -> {
                Map<String, Object> m = new LinkedHashMap<>();
                for (int t = in.readByte(); t != 0; t = in.readByte()) {
                    String k = in.readUTF();
                    m.put(k, payload(in, t));
                }
                yield m;
            }
            case 12 -> {
                long[] a = new long[in.readInt()];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                yield a;
            }
            default -> throw new IOException("type " + type);
        };
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> read(byte[] file) throws IOException {
        try (var in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(file)))) {
            assertEquals(10, in.readByte());
            assertEquals("", in.readUTF());
            var m = (Map<String, Object>) payload(in, 10);
            assertEquals(-1, in.read(), "nothing after the root");
            return m;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> at(Map<String, Object> m, String... path) {
        for (String p : path) m = (Map<String, Object>) m.get(p);
        return m;
    }

    static int unpack(long[] words, int bits, int i) {
        long start = (long) i * bits;
        int w = (int) (start >> 6), off = (int) (start & 63);
        long v = words[w] >>> off;
        if (off + bits > 64) v |= words[w + 1] << (64 - off);
        return (int) (v & ((1L << bits) - 1));
    }

    static BuildCells hut() {
        var b = new BuildCells(BlockBox.of(10, 64, -5, 12, 66, -2));       // 3 x 3 x 4
        String stairs = "minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]";
        b.set(0, 0, 0, b.indexOf("minecraft:stone"));
        b.set(1, 0, 0, b.indexOf(stairs));
        b.set(2, 1, 3, b.indexOf("minecraft:glass"));
        b.set(0, 2, 1, b.indexOf("minecraft:chest[facing=west,type=single,waterlogged=false]"));
        b.set(1, 1, 1, b.indexOf("minecraft:cave_air"));
        return b;
    }

    @Test void theFileHoldsTheBlocksAndNothingElse() throws Exception {
        var root = read(LitematicWriter.write("Hut", 5000, hut()));
        assertEquals(List.of("Version", "MinecraftDataVersion", "Metadata", "Regions"), List.copyOf(root.keySet()));
        assertEquals(6, root.get("Version"));
        assertEquals(Map.of("Name", "Hut"), root.get("Metadata"));
        var r = at(root, "Regions", "build");
        assertEquals(List.of("Position", "Size", "BlockStatePalette", "BlockStates"), List.copyOf(r.keySet()));
        assertEquals(Map.of("x", 0, "y", 0, "z", 0), r.get("Position"));
        assertEquals(Map.of("x", 3, "y", 3, "z", 4), r.get("Size"));
        var palette = (List<?>) r.get("BlockStatePalette");
        assertEquals(5, palette.size());
        assertEquals(Map.of("Name", "minecraft:air"), palette.get(0));
        assertEquals(Map.of("Name", "minecraft:stone"), palette.get(1));
        assertEquals(Map.of("Name", "minecraft:oak_stairs", "Properties",
                Map.of("facing", "north", "half", "bottom", "shape", "straight", "waterlogged", "false")), palette.get(2));
        long[] states = (long[]) r.get("BlockStates");
        assertEquals((36 * 3 + 63) / 64, states.length);
        assertEquals(1, unpack(states, 3, 0));
        assertEquals(2, unpack(states, 3, 1));
        assertEquals(3, unpack(states, 3, (1 * 4 + 3) * 3 + 2));
        assertEquals(4, unpack(states, 3, (2 * 4 + 1) * 3));
        assertEquals(0, unpack(states, 3, (1 * 4 + 1) * 3 + 1), "cave air is air");
    }

    @Test void everyPaletteSizePacksAndUnpacks() throws Exception {
        assertArrayEquals(new int[]{2, 2, 2, 3, 4, 5, 12}, java.util.stream.IntStream.of(1, 2, 4, 5, 16, 17, 4096).map(LitematicWriter::bitsFor).toArray());
        for (int kinds : new int[]{1, 2, 4, 5, 17, 33, 100, 1000, 4095}) {
            var b = new BuildCells(BlockBox.of(0, 0, 0, 12, 18, 20));
            var rnd = new Random(kinds);
            int[] want = new int[b.cells.length];
            for (int i = 1; i <= kinds; i++) b.indexOf("minecraft:b" + i);
            for (int y = 0, i = 0; y < 19; y++) for (int z = 0; z < 21; z++) for (int x = 0; x < 13; x++, i++)
                b.set(x, y, z, want[i] = rnd.nextInt(kinds + 1));
            long[] states = (long[]) at(read(LitematicWriter.write("x", 1, b)), "Regions", "build").get("BlockStates");
            int bits = LitematicWriter.bitsFor(kinds + 1);
            assertEquals((want.length * bits + 63) / 64, states.length);
            for (int i = 0; i < want.length; i++) assertEquals(want[i], unpack(states, bits, i), kinds + " kinds, block " + i);
        }
    }

    @Test void thePaletteHasALimitAndAirIsNeverCounted() {
        var b = new BuildCells(BlockBox.of(0, 0, 0, 0, 0, 0));
        for (int i = 1; i < BuildCells.MAX_PALETTE; i++) assertEquals(i, b.indexOf("minecraft:b" + i));
        assertEquals(-1, b.indexOf("minecraft:one_more"));
        assertEquals(7, b.indexOf("minecraft:b7"), "known ones still resolve");
        assertEquals(0, b.indexOf("minecraft:void_air"));
        assertEquals(0, b.solid());
        b.set(0, 0, 0, 7);
        b.set(0, 0, 0, 8);
        assertEquals(1, b.solid(), "the same block twice counts once");
        b.set(0, 0, 0, 0);
        assertEquals(0, b.solid());
        assertTrue(b.toString().startsWith("1x1x1, 0 blocks"));
    }

    /** gateway/tests/test_builds.py reads this very file: what the plugin writes is what the gateway's parser takes. */
    @Test void theGatewaysExampleIsWhatWeWrite() throws Exception {
        Path f = Path.of("src/test/resources/build-hut.litematic");
        byte[] now = LitematicWriter.write("Hut", 5000, hut());
        if ("1".equals(System.getenv("SMP_WRITE_EXAMPLES"))) Files.write(f, now);
        assertArrayEquals(new GZIPInputStream(new ByteArrayInputStream(now)).readAllBytes(),
                new GZIPInputStream(Files.newInputStream(f)).readAllBytes());
    }

    @Test void theFormCarriesTheFile() {
        byte[] file = {31, -117, 0, 13, 10, 45, 45};
        String s = new String(SavePost.body(file), java.nio.charset.StandardCharsets.ISO_8859_1);
        String mark = SavePost.CONTENT_TYPE.substring(SavePost.CONTENT_TYPE.indexOf('=') + 1);
        assertTrue(s.startsWith("--" + mark + "\r\nContent-Disposition: form-data; name=\"file\""));
        assertTrue(s.contains("\r\n\r\n" + new String(file, java.nio.charset.StandardCharsets.ISO_8859_1) + "\r\n--" + mark + "--"));
    }
}
