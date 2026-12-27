package fun.cuzzilla.smp.polish.core.schem;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The blocks of one selection while it is read: a palette of block states + one palette index per block. Block states
 *  only: there is nowhere to put what a chest holds or a sign says. Starts as all air. */
public final class BuildCells {
    /** Different block states in one file (the gateway's MAX_PALETTE). */
    public static final int MAX_PALETTE = 4096;
    public static final String AIR = "minecraft:air";
    private static final Set<String> AIRS = Set.of(AIR, "minecraft:cave_air", "minecraft:void_air");

    final int sx, sy, sz;
    final short[] cells;
    private final List<String> palette = new ArrayList<>(List.of(AIR));
    private final Map<String, Integer> index = new HashMap<>(Map.of(AIR, 0));
    private int solid;

    public BuildCells(BlockBox box) {
        this.sx = Math.toIntExact(box.sizeX());
        this.sy = Math.toIntExact(box.sizeY());
        this.sz = Math.toIntExact(box.sizeZ());
        this.cells = new short[Math.toIntExact(box.volume())];
    }

    /** The palette index for a state as Minecraft writes it ("minecraft:oak_stairs[facing=north,half=bottom]"), or -1
     *  when the palette is full. */
    public int indexOf(String state) {
        if (AIRS.contains(state)) return 0;
        Integer known = index.get(state);
        if (known != null) return known;
        if (palette.size() >= MAX_PALETTE) return -1;
        palette.add(state);
        index.put(state, palette.size() - 1);
        return palette.size() - 1;
    }

    /** Coordinates from the box's lowest corner. */
    public void set(int x, int y, int z, int paletteIndex) {
        int i = (y * sz + z) * sx + x;      // Litematica's order
        if (cells[i] != 0) solid--;
        cells[i] = (short) paletteIndex;
        if (paletteIndex != 0) solid++;
    }

    public int solid() { return solid; }
    public List<String> palette() { return List.copyOf(palette); }
    int paletteSize() { return palette.size(); }

    @Override public String toString() { return sx + "x" + sy + "x" + sz + ", " + solid + " blocks, " + Arrays.hashCode(cells); }
}
