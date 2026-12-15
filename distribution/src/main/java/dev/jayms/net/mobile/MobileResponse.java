package dev.jayms.net.mobile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Single pass through live fields. The only raw fragment is our encoded terrain array. */
final class MobileResponse extends ByteArrayOutputStream {
    static final int MAX = 8_000_000;
    static final class Oversize extends RuntimeException {}
    private final int limit;
    private MobileResponse(int limit) { this.limit = limit; }

    static byte[] encode(Object value,int limit) {
        var out = new MobileResponse(limit);
        out.append(value);
        return out.toByteArray();
    }

    private void bytes(byte[] data) {
        if (data.length > limit-count) throw new Oversize();
        writeBytes(data);
    }

    private void ascii(int value) {
        if (count == limit) throw new Oversize();
        write(value);
    }

    private void append(Object value) {
        if (value instanceof byte[] data) bytes(data);
        else if (value instanceof Map<?,?> map) {
            ascii('{');
            int n=0;
            for (var e : map.entrySet()) {
                if (n++>0) ascii(',');
                append(e.getKey().toString());
                ascii(':');
                append(e.getValue());
            }
            ascii('}');
        } else if (value instanceof Iterable<?> items) {
            ascii('[');
            int n=0;
            for (var item : items) {
                if (n++>0) ascii(',');
                append(item);
            }
            ascii(']');
        } else if (value instanceof Integer n) {
            String digits=Integer.toString(n);
            for(int i=0;i<digits.length();i++)ascii(digits.charAt(i));
        } else bytes(Json.write(value).getBytes(StandardCharsets.UTF_8));
    }
}
