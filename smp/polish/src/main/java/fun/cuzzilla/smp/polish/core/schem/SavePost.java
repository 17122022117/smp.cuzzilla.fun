package fun.cuzzilla.smp.polish.core.schem;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** The request body for the gateway: the multipart form its upload code already reads (one part, "file"). */
public final class SavePost {
    /** Fixed: a file that happened to hold it would only be cut short, and refused as broken. */
    static final String BOUNDARY = "smp-build-7c1f0b5e9d3a4286b1e0";
    public static final String CONTENT_TYPE = "multipart/form-data; boundary=" + BOUNDARY;

    private SavePost() {}

    public static byte[] body(byte[] file) {
        byte[] head = ("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"build.litematic\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] tail = ("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        var out = new ByteArrayOutputStream(head.length + file.length + tail.length);
        out.writeBytes(head);
        out.writeBytes(file);
        out.writeBytes(tail);
        return out.toByteArray();
    }
}
