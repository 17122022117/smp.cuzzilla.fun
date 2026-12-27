package fun.cuzzilla.smp.polish.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * A moving picture's frames as one compressed stream (PictureNet → the overlay's SmpPictures). Inside the deflate: frame
 * by frame, tile by tile, one mode byte, then the tile's palette bytes unless it didn't change:
 * 0 = same as in the frame before · 1 = the bytes · 2 = the bytes XOR the frame before (mostly zeros when little moved).
 * Unchanged tiles cost nothing on the wire and share one array in the client, so {@link Packed#memory} counts them once.
 */
public final class PictureCodec {
    private PictureCodec() {}

    public static final int TILE = 128 * 128;
    public static final int SAME = 0, RAW = 1, XOR = 2;

    /** The stream, and what the client keeps in memory for it (bytes of palette data). */
    public record Packed(byte[] data, int memory) {}

    /** @param tiles [tile][frame] → 16384 palette bytes; every tile has the same number of frames */
    public static Packed pack(byte[][][] tiles) {
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384], x = new byte[TILE], mode = new byte[1];
            int memory = 0;
            for (int f = 0; f < tiles[0].length; f++)
                for (byte[][] tile : tiles) {
                    byte[] now = tile[f], before = f == 0 ? null : tile[f - 1];
                    if (before != null && Arrays.equals(now, before)) {
                        mode[0] = SAME;
                        feed(d, mode, buf, out);
                        continue;
                    }
                    memory += TILE;
                    int still = 0;
                    if (before != null) for (int i = 0; i < TILE; i++) if ((x[i] = (byte) (now[i] ^ before[i])) == 0) still++;
                    mode[0] = still > TILE / 3 ? (byte) XOR : RAW;
                    feed(d, mode, buf, out);
                    feed(d, mode[0] == XOR ? x : now, buf, out);
                }
            d.finish();
            while (!d.finished()) out.write(buf, 0, d.deflate(buf));
            return new Packed(out.toByteArray(), memory);
        } finally {
            d.end();
        }
    }

    private static void feed(Deflater d, byte[] in, byte[] buf, ByteArrayOutputStream out) {
        d.setInput(in);
        while (!d.needsInput()) out.write(buf, 0, d.deflate(buf));
    }

    /** The client's side, for the tests: [tile][frame]. */
    public static byte[][][] unpack(byte[] data, int tiles, int frames) throws java.util.zip.DataFormatException {
        Inflater inf = new Inflater();
        try {
            inf.setInput(data);
            byte[][][] out = new byte[tiles][frames][];
            byte[] mode = new byte[1];
            for (int f = 0; f < frames; f++)
                for (int t = 0; t < tiles; t++) {
                    read(inf, mode);
                    if (mode[0] == SAME) {
                        out[t][f] = out[t][f - 1];
                        continue;
                    }
                    byte[] px = new byte[TILE];
                    read(inf, px);
                    if (mode[0] == XOR) for (int i = 0; i < TILE; i++) px[i] ^= out[t][f - 1][i];
                    out[t][f] = px;
                }
            return out;
        } finally {
            inf.end();
        }
    }

    private static void read(Inflater inf, byte[] into) throws java.util.zip.DataFormatException {
        int n = 0;
        while (n < into.length) {
            int k = inf.inflate(into, n, into.length - n);
            if (k == 0) throw new java.util.zip.DataFormatException("short");
            n += k;
        }
    }
}
