package fun.cuzzilla.smp.polish.core;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/**
 * /image fetch safety (SSRF): the homelab sits on a LAN, so a player-supplied URL must never reach anything private.
 * Only https on a public address; the caller resolves DNS ONCE, checks every address here, then connects to that exact
 * address (no second lookup a rebinding DNS server could answer differently).
 */
public final class ImageSafety {
    private ImageSafety() {}

    /** A parsed, allowed URL. */
    public record Target(String scheme, String host, int port, String pathAndQuery) {}

    /** Thrown with a player-facing reason key (messages: image-bad-url ...). */
    public static final class Refused extends Exception {
        public final String key;
        public Refused(String key) {
            super(key);
            this.key = key;
        }
    }

    /**
     * @param allowPlainHttpLoopback test-only: allow http://127.0.0.1:port (the e2e image server); never in production.
     */
    public static Target parse(String raw, boolean allowPlainHttpLoopback) throws Refused {
        if (raw == null || raw.isBlank() || raw.length() > 2000) throw new Refused("image-bad-url");
        URI u;
        try {
            u = new URI(raw.strip());
        } catch (Exception e) {
            throw new Refused("image-bad-url");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        String host = u.getHost();
        if (host == null || host.isEmpty() || u.getRawUserInfo() != null) throw new Refused("image-bad-url");
        host = host.toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        boolean testHttp = allowPlainHttpLoopback && scheme.equals("http") && host.equals("127.0.0.1");
        if (!scheme.equals("https") && !testHttp) throw new Refused("image-https-only");
        int port = u.getPort() == -1 ? (scheme.equals("https") ? 443 : 80) : u.getPort();
        if (port < 1 || port > 65535) throw new Refused("image-bad-url");
        if (!testHttp && port != 443) throw new Refused("image-blocked-host");   // no poking at other services
        if (!testHttp && (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".lan") || host.endsWith(".home.arpa") || !host.contains(".") && !host.contains(":")))
            throw new Refused("image-blocked-host");
        String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
        if (u.getRawQuery() != null) path += "?" + u.getRawQuery();
        if (path.chars().anyMatch(c -> c < 0x21 || c > 0x7e)) throw new Refused("image-bad-url");   // no header injection
        return new Target(scheme, host, port, path);
    }

    /** True only for globally routable unicast addresses. */
    public static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) return publicV4(b, 0);
        if (a instanceof Inet6Address) {
            int f = b[0] & 0xff;
            if ((f & 0xfe) == 0xfc) return false;                         // fc00::/7 unique local
            if (f == 0xfe && (b[1] & 0xc0) == 0xc0) return false;         // fec0::/10 old site-local
            if (allZero(b, 0, 10) && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) return publicV4(b, 12);  // ::ffff:v4
            if (allZero(b, 0, 12)) return false;                          // ::/96 (v4-compatible, ::, ::1)
            if ((b[0] & 0xff) == 0x00 && (b[1] & 0xff) == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b)
                return publicV4(b, 12);                                   // 64:ff9b::/96 NAT64
            if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x02) return publicV4(b, 2);   // 2002::/16 6to4
            if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && b[2] == 0 && b[3] == 0) return false;  // 2001::/32 Teredo
            if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) return false; // doc
            if ((b[0] & 0xff) == 0x01 && allZero(b, 1, 8)) return false;  // 100::/64 discard
            return (f & 0xe0) == 0x20;                                    // only 2000::/3 is global unicast
        }
        return false;
    }

    private static boolean allZero(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) if (b[i] != 0) return false;
        return true;
    }

    private static boolean publicV4(byte[] b, int o) {
        int a = b[o] & 0xff, c = b[o + 1] & 0xff, d = b[o + 2] & 0xff;
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false;      // this-net, private, loopback, multicast+reserved
        if (a == 100 && (c & 0xc0) == 64) return false;                   // 100.64/10 CGNAT
        if (a == 169 && c == 254) return false;                           // link-local (cloud metadata)
        if (a == 172 && (c & 0xf0) == 16) return false;                   // 172.16/12
        if (a == 192 && c == 168) return false;                           // 192.168/16
        if (a == 192 && c == 0 && (d == 0 || d == 2)) return false;       // 192.0.0/24, TEST-NET-1
        if (a == 192 && c == 88 && d == 99) return false;                 // 6to4 relay anycast
        if (a == 198 && (c & 0xfe) == 18) return false;                   // 198.18/15 benchmarking
        if (a == 198 && c == 51 && d == 100) return false;                // TEST-NET-2
        if (a == 203 && c == 0 && d == 113) return false;                 // TEST-NET-3
        return true;
    }
}
