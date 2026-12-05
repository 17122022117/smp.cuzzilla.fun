package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ImageCoreTest {
    // ------------------------------------------------------------------ URL parsing
    private static String refusal(String url) {
        try {
            ImageSafety.parse(url, false);
            return null;
        } catch (ImageSafety.Refused r) {
            return r.key;
        }
    }

    @Test void onlyHttpsOnPort443ToNamedPublicHosts() throws Exception {
        var t = ImageSafety.parse("https://i.imgur.com/abc.png?x=1", false);
        assertEquals("i.imgur.com", t.host());
        assertEquals(443, t.port());
        assertEquals("/abc.png?x=1", t.pathAndQuery());
        assertEquals("/", ImageSafety.parse("https://Example.COM", false).pathAndQuery());
        assertEquals("example.com", ImageSafety.parse("https://Example.COM", false).host());
        assertEquals("image-https-only", refusal("http://example.com/a.png"));
        assertEquals("image-https-only", refusal("ftp://example.com/a.png"));
        assertEquals("image-bad-url", refusal("file:///etc/passwd"));
        assertEquals("image-blocked-host", refusal("https://example.com:8443/a.png"));
        assertEquals("image-blocked-host", refusal("https://localhost/a.png"));
        assertEquals("image-blocked-host", refusal("https://printer.local/a.png"));
        assertEquals("image-blocked-host", refusal("https://router.lan/a.png"));
        assertEquals("image-blocked-host", refusal("https://nas.home.arpa/a.png"));
        assertEquals("image-blocked-host", refusal("https://intranet/a.png"));
        assertEquals("image-blocked-host", refusal("https://x.localhost/"));
        assertEquals("image-blocked-host", refusal("https://metadata.internal/"));
        assertEquals("image-bad-url", refusal("https://user:pw@example.com/a.png"));
        assertEquals("image-bad-url", refusal("not a url"));
        assertEquals("image-bad-url", refusal(""));
        assertEquals("image-bad-url", refusal(null));
        assertEquals("image-bad-url", refusal("https:///nohost"));
        assertEquals("image-bad-url", refusal("https://example.com/" + "a".repeat(2100)));
        assertEquals("image-bad-url", refusal("https://example.com:99999/"));
        // IP literals pass parsing (the resolver check refuses private ones); brackets are stripped
        assertEquals("::1", ImageSafety.parse("https://[::1]/", false).host());
        assertEquals("1.1.1.1", ImageSafety.parse("https://1.1.1.1/a.png", false).host());
    }

    @Test void plainHttpOnlyForTheTestLoopbackServer() throws Exception {
        var t = ImageSafety.parse("http://127.0.0.1:8123/a.png", true);
        assertEquals(8123, t.port());
        assertEquals("http", t.scheme());
        assertEquals(80, ImageSafety.parse("http://127.0.0.1/a.png", true).port());
        assertThrows(ImageSafety.Refused.class, () -> ImageSafety.parse("http://127.0.0.1:8123/a.png", false));
        assertThrows(ImageSafety.Refused.class, () -> ImageSafety.parse("http://10.0.0.1/a.png", true));
    }

    // ------------------------------------------------------------------ address classification
    private static boolean pub(String ip) throws Exception {
        return ImageSafety.isPublic(InetAddress.getByName(ip));
    }

    @Test void privateAndSpecialAddressesAreRefused() throws Exception {
        for (String no : new String[] {"127.0.0.1", "127.1.2.3", "10.1.2.3", "172.16.0.1", "172.31.255.255",
                "192.168.1.10", "169.254.169.254", "100.64.0.1", "100.127.255.254", "0.0.0.0", "0.1.2.3",
                "224.0.0.1", "239.1.1.1", "255.255.255.255", "240.0.0.1", "192.0.0.8", "192.0.2.1", "198.18.0.1",
                "198.19.1.1", "198.51.100.7", "203.0.113.9", "192.88.99.1",
                "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "fec0::1", "ff02::1",
                "::ffff:127.0.0.1", "::ffff:192.168.0.1", "::ffff:169.254.169.254", "::127.0.0.1",
                "64:ff9b::a00:1", "2002:c0a8:0101::1", "2001:0:4136:e378::1", "2001:db8::1", "100::1",
                "3fff:ffff::1".replace("3fff", "4000")})
            assertFalse(pub(no), no);
        // decimal/octal/hex forms resolve to the same bytes (InetAddress normalises them)
        assertFalse(ImageSafety.isPublic(InetAddress.getByAddress(new byte[] {127, 0, 0, 1})));
        for (String yes : new String[] {"1.1.1.1", "8.8.8.8", "151.101.1.140", "172.32.0.1", "172.15.255.255",
                "100.128.0.1", "100.63.255.255", "169.253.1.1", "192.169.0.1", "198.20.0.1", "223.255.255.254",
                "2606:4700::1111", "2a00:1450:4001::1", "::ffff:8.8.8.8", "64:ff9b::808:808", "2002:0808:0808::1"})
            assertTrue(pub(yes), yes);
    }

    // ------------------------------------------------------------------ size rules
    @Test void parsesSizeArguments() {
        assertEquals(new ImageFit.Request("u", true, 0, 0), ImageFit.parse("u", 4));
        assertEquals(new ImageFit.Request("u", true, 0, 0), ImageFit.parse("  u   AUTO ", 4));
        assertEquals(new ImageFit.Request("u", false, 2, 3), ImageFit.parse("u 2 3", 4));
        assertNull(ImageFit.parse("u 5 1", 4));
        assertNull(ImageFit.parse("u 0 1", 4));
        assertNull(ImageFit.parse("u -1 2", 4));
        assertNull(ImageFit.parse("u 2", 4));
        assertNull(ImageFit.parse("u a b", 4));
        assertNull(ImageFit.parse("u 1 2 3", 4));
        assertNull(ImageFit.parse("u big", 4));
        assertNull(ImageFit.parse("", 4));
        assertNull(ImageFit.parse("   ", 4));
        assertNull(ImageFit.parse(null, 4));
    }

    @Test void autoPicksTheClosestAspectAndTheBiggerGridOnTies() {
        assertArrayEquals(new int[] {4, 4}, ImageFit.auto(1000, 1000, 4));
        assertArrayEquals(new int[] {4, 2}, ImageFit.auto(1920, 960, 4));
        assertArrayEquals(new int[] {2, 4}, ImageFit.auto(960, 1920, 4));
        assertArrayEquals(new int[] {4, 1}, ImageFit.auto(5000, 100, 4));
        assertArrayEquals(new int[] {1, 4}, ImageFit.auto(100, 5000, 4));
        assertArrayEquals(new int[] {4, 3}, ImageFit.auto(1600, 1200, 4));
        int[] wide = ImageFit.auto(1920, 1080, 4);   // 16:9 ≈ 1.78 → 4:2 (2.0) vs 3:2 (1.5) vs 2:1... closest is 4x2? check log distance
        assertTrue(wide[0] <= 4 && wide[1] <= 4 && wide[0] > wide[1]);
        assertArrayEquals(new int[] {1, 1}, ImageFit.auto(0, 5, 4));
        assertArrayEquals(new int[] {2, 2}, ImageFit.auto(10, 10, 2));
    }

    @Test void coverCropsTheCentre() {
        assertArrayEquals(new int[] {50, 0, 100, 100}, ImageFit.cover(200, 100, 1, 1));
        assertArrayEquals(new int[] {0, 50, 100, 100}, ImageFit.cover(100, 200, 1, 1));
        assertArrayEquals(new int[] {0, 0, 200, 100}, ImageFit.cover(200, 100, 2, 1));
        assertArrayEquals(new int[] {0, 25, 200, 50}, ImageFit.cover(200, 100, 4, 1));
    }

    // ------------------------------------------------------------------ dithering
    private static final int[] PALETTE = {0x00000000, 0xff000000, 0xffffffff, 0xffff0000, 0xff00ff00, 0xff0000ff};

    @Test void exactColoursMapExactlyAndTransparencyIsKept() {
        int[] px = {0xff000000, 0xffffffff, 0xffff0000, 0xff00ff00, 0xff0000ff, 0x00ffffff};
        byte[] out = Dither.toPalette(px, 6, 1, PALETTE);
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 0}, out);
    }

    @Test void neverPicksAnUnusableEntryAndAveragesOut() {
        int n = 64;
        int[] grey = new int[n * n];
        java.util.Arrays.fill(grey, 0xff808080);
        byte[] out = Dither.toPalette(grey, n, n, PALETTE);
        int white = 0, black = 0;
        for (byte b : out) {
            assertNotEquals(0, b, "transparent chosen for an opaque pixel");
            if (b == 2) white++;
            if (b == 1) black++;
        }
        // mid grey dithers to roughly half white, half black (error diffusion keeps the average)
        assertEquals(0.5, white / (double) (white + black), 0.08);
        assertThrows(IllegalArgumentException.class, () -> Dither.nearest(new int[] {0}, 1, 2, 3));
    }

    @Test void randomImagesStayInRange() {
        Random r = new Random(7);
        int[] px = new int[32 * 32];
        for (int i = 0; i < px.length; i++) px[i] = r.nextInt() | (r.nextBoolean() ? 0xff000000 : 0);
        for (byte b : Dither.toPalette(px, 32, 32, PALETTE)) assertTrue(b >= 0 && b < PALETTE.length);
    }

    // ------------------------------------------------------------------ HTTP
    private static HttpLite.Response parse(String raw, int max) throws IOException {
        return HttpLite.read(new ByteArrayInputStream(raw.getBytes(StandardCharsets.ISO_8859_1)), max);
    }

    @Test void requestIsMinimalAndPinnedToTheHost() throws IOException {
        var out = new ByteArrayOutputStream();
        HttpLite.writeGet(out, "example.com", 443, "/a.png?x=1", true);
        String s = out.toString(StandardCharsets.US_ASCII);
        assertTrue(s.startsWith("GET /a.png?x=1 HTTP/1.1\r\nHost: example.com\r\n"), s);
        assertTrue(s.contains("Connection: close") && s.endsWith("\r\n\r\n"));
        out.reset();
        HttpLite.writeGet(out, "::1", 8080, "/", false);
        assertTrue(out.toString(StandardCharsets.US_ASCII).contains("Host: [::1]:8080\r\n"));
    }

    @Test void readsLengthChunkedAndCloseDelimitedBodies() throws IOException {
        var a = parse("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: 5\r\n\r\nhelloEXTRA", 100);
        assertEquals(200, a.status());
        assertEquals("image/png", a.header("Content-Type"));
        assertEquals("hello", new String(a.body()));
        var b = parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3;ext=1\r\nhel\r\n2\r\nlo\r\n0\r\nX-T: 1\r\n\r\n", 100);
        assertEquals("hello", new String(b.body()));
        var c = parse("HTTP/1.0 200 OK\r\n\r\nhello", 100);
        assertEquals("hello", new String(c.body()));
        var d = parse("HTTP/1.1 302 Found\r\nLocation: https://x.example/b.png\r\n\r\n", 100);
        assertEquals(302, d.status());
        assertEquals("https://x.example/b.png", d.header("location"));
        assertEquals(0, d.body().length);
    }

    @Test void capsAndMalformedResponses() {
        assertThrows(HttpLite.TooBig.class, () -> parse("HTTP/1.1 200 OK\r\nContent-Length: 101\r\n\r\n", 100));
        assertThrows(HttpLite.TooBig.class, () -> parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n65\r\n", 100));
        assertThrows(HttpLite.TooBig.class, () -> parse("HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(101), 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nshort", 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 200 OK\r\nContent-Length: -1\r\n\r\n", 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 200 OK\r\nContent-Length: abc\r\n\r\n", 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n", 100));
        assertThrows(IOException.class, () -> parse("SSH-2.0-OpenSSH\r\n\r\n", 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 abc OK\r\n\r\n", 100));
        assertThrows(IOException.class, () -> parse("", 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 200 OK\r\n" + "X: y\r\n".repeat(101) + "\r\n", 100));
        assertThrows(IOException.class, () -> parse("HTTP/1.1 200 " + "x".repeat(9000) + "\r\n\r\n", 100));
    }
}
