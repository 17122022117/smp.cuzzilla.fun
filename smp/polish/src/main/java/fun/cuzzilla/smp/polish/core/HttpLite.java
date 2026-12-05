package fun.cuzzilla.smp.polish.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal HTTP/1.1 GET over an already-connected socket stream (the caller pins the address; see ImageSafety).
 * Supports Content-Length, chunked and close-delimited bodies, with a hard byte cap.
 */
public final class HttpLite {
    private HttpLite() {}

    public record Response(int status, Map<String, String> headers, byte[] body) {
        public String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    public static final class TooBig extends IOException {
        public TooBig() {
            super("body over the limit");
        }
    }

    public static void writeGet(OutputStream out, String host, int port, String pathAndQuery, boolean defaultPort) throws IOException {
        String req = "GET " + pathAndQuery + " HTTP/1.1\r\n"
                + "Host: " + (host.contains(":") ? "[" + host + "]" : host) + (defaultPort ? "" : ":" + port) + "\r\n"
                + "User-Agent: smp-image/1.0\r\n"
                + "Accept: image/png,image/jpeg,image/gif,image/bmp;q=0.9,*/*;q=0.1\r\n"
                + "Accept-Encoding: identity\r\n"
                + "Connection: close\r\n\r\n";
        out.write(req.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    public static Response read(InputStream in, int maxBody) throws IOException {
        String status = line(in);
        String[] sp = status.split(" ", 3);
        if (sp.length < 2 || !sp[0].startsWith("HTTP/1.")) throw new IOException("not an HTTP response");
        int code;
        try {
            code = Integer.parseInt(sp[1]);
        } catch (NumberFormatException e) {
            throw new IOException("bad status");
        }
        Map<String, String> h = new LinkedHashMap<>();
        for (int n = 0; ; n++) {
            if (n > 100) throw new IOException("too many headers");
            String l = line(in);
            if (l.isEmpty()) break;
            int c = l.indexOf(':');
            if (c > 0) h.put(l.substring(0, c).strip().toLowerCase(Locale.ROOT), l.substring(c + 1).strip());
        }
        byte[] body;
        String te = h.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT);
        if (code >= 300 && code < 400 || code == 204 || code == 304) body = new byte[0];
        else if (te.contains("chunked")) body = chunked(in, maxBody);
        else if (h.containsKey("content-length")) {
            long len;
            try {
                len = Long.parseLong(h.get("content-length"));
            } catch (NumberFormatException e) {
                throw new IOException("bad content-length");
            }
            if (len < 0) throw new IOException("bad content-length");
            if (len > maxBody) throw new TooBig();
            body = exactly(in, (int) len);
        } else body = untilClose(in, maxBody);
        return new Response(code, h, body);
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("header line too long");
        }
        if (c == -1 && b.size() == 0) throw new IOException("connection closed");
        return b.toString(StandardCharsets.ISO_8859_1);
    }

    private static byte[] exactly(InputStream in, int n) throws IOException {
        byte[] out = in.readNBytes(n);
        if (out.length != n) throw new IOException("truncated body");
        return out;
    }

    private static byte[] untilClose(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (b.size() + n > max) throw new TooBig();
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }

    private static byte[] chunked(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            String l = line(in);
            int semi = l.indexOf(';');
            String hex = (semi >= 0 ? l.substring(0, semi) : l).strip();
            long size;
            try {
                size = Long.parseLong(hex, 16);
            } catch (NumberFormatException e) {
                throw new IOException("bad chunk size");
            }
            if (size < 0) throw new IOException("bad chunk size");
            if (size == 0) {
                while (!line(in).isEmpty()) { /* trailers */ }
                return b.toByteArray();
            }
            if (b.size() + size > max) throw new TooBig();
            b.write(exactly(in, (int) size));
            line(in);
        }
    }
}
