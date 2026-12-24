package fun.cuzzilla.smp.cars.net;

/** Big-endian byte packing for the smp:car channel. No java.nio and no streams: this runs every frame in the browser. */
public final class Wire {
    private Wire() {
    }

    /** A message could not be read (too short, a count out of range). The receiver drops the message. */
    public static final class Malformed extends RuntimeException {
        public Malformed(String what) {
            super(what, null, false, false);
        }
    }

    public static final class Out {
        private byte[] b = new byte[96];
        private int n;

        public Out u8(int v) {
            if (n == b.length) {
                byte[] g = new byte[b.length * 2];
                System.arraycopy(b, 0, g, 0, n);
                b = g;
            }
            b[n++] = (byte) v;
            return this;
        }

        public Out i16(int v) {
            return u8(v >> 8).u8(v);
        }

        public Out i24(int v) {
            return u8(v >> 16).u8(v >> 8).u8(v);
        }

        public Out i32(int v) {
            return u8(v >> 24).u8(v >> 16).u8(v >> 8).u8(v);
        }

        public Out i40(long v) {
            return u8((int) (v >> 32)).i32((int) v);
        }

        public Out i48(long v) {
            return i16((int) (v >> 32)).i32((int) v);
        }

        /** Unsigned LEB128, for ids and counts that are usually small. */
        public Out varint(int v) {
            while ((v & ~0x7f) != 0) {
                u8(v & 0x7f | 0x80);
                v >>>= 7;
            }
            return u8(v);
        }

        /** Short ASCII-safe text (model ids): a length byte and UTF-16 code units below 256 dropped to '?'. */
        public Out text(String s) {
            int len = Math.min(255, s.length());
            u8(len);
            for (int i = 0; i < len; i++) {
                char c = s.charAt(i);
                u8(c < 256 ? c : '?');
            }
            return this;
        }

        /** A length (varint) and that many bytes. */
        public Out blob(byte[] v) {
            varint(v.length);
            for (byte x : v) {
                u8(x);
            }
            return this;
        }

        public int size() {
            return n;
        }

        public byte[] bytes() {
            byte[] r = new byte[n];
            System.arraycopy(b, 0, r, 0, n);
            return r;
        }
    }

    public static final class In {
        private final byte[] b;
        private int p;

        public In(byte[] b) {
            this.b = b;
        }

        public int u8() {
            if (p >= b.length) {
                throw new Malformed("short");
            }
            return b[p++] & 0xff;
        }

        public int i8() {
            return (byte) u8();
        }

        public int i16() {
            return (short) (u8() << 8 | u8());
        }

        public int u16() {
            return u8() << 8 | u8();
        }

        public int i24() {
            return (u8() << 24 | u8() << 16 | u8() << 8) >> 8;
        }

        public int i32() {
            return u8() << 24 | u8() << 16 | u8() << 8 | u8();
        }

        public long i40() {
            long hi = (byte) u8();
            return hi << 32 | i32() & 0xffffffffL;
        }

        public long i48() {
            long hi = (short) u16();
            return hi << 32 | i32() & 0xffffffffL;
        }

        public int varint() {
            int v = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int c = u8();
                v |= (c & 0x7f) << shift;
                if ((c & 0x80) == 0) {
                    return v;
                }
            }
            throw new Malformed("varint");
        }

        public String text() {
            int len = u8();
            char[] c = new char[len];
            for (int i = 0; i < len; i++) {
                c[i] = (char) u8();
            }
            return new String(c);
        }

        public byte[] blob(int max) {
            int len = varint();
            if (len < 0 || len > max || len > left()) {
                throw new Malformed("blob");
            }
            byte[] r = new byte[len];
            System.arraycopy(b, p, r, 0, len);
            p += len;
            return r;
        }

        public int left() {
            return b.length - p;
        }
    }
}
