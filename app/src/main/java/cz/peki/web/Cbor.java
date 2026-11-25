package cz.peki.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimální CBOR (RFC 8949) pro CTAP2: celá čísla, bajty, text, pole, mapy, true/false/null.
 * Mapy se kódují v pořadí vložení – volající vkládá klíče v kanonickém pořadí CTAP.
 */
final class Cbor {
    private Cbor() {
    }

    // ------------------------------------------------------------------ kódování

    static byte[] encode(Object o) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, o);
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, Object o) {
        if (o == null) {
            out.write(0xF6);
        } else if (o instanceof Boolean) {
            out.write((Boolean) o ? 0xF5 : 0xF4);
        } else if (o instanceof Integer || o instanceof Long) {
            long v = ((Number) o).longValue();
            if (v >= 0) head(out, 0, v);
            else head(out, 1, -1 - v);
        } else if (o instanceof byte[]) {
            byte[] b = (byte[]) o;
            head(out, 2, b.length);
            out.write(b, 0, b.length);
        } else if (o instanceof String) {
            byte[] b = ((String) o).getBytes(StandardCharsets.UTF_8);
            head(out, 3, b.length);
            out.write(b, 0, b.length);
        } else if (o instanceof List) {
            List<?> l = (List<?>) o;
            head(out, 4, l.size());
            for (Object x : l) write(out, x);
        } else if (o instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) o;
            head(out, 5, m.size());
            for (Map.Entry<?, ?> e : m.entrySet()) {
                write(out, e.getKey());
                write(out, e.getValue());
            }
        } else {
            throw new IllegalArgumentException("CBOR: " + o.getClass());
        }
    }

    private static void head(ByteArrayOutputStream out, int major, long v) {
        int m = major << 5;
        if (v < 24) {
            out.write(m | (int) v);
        } else if (v < 0x100) {
            out.write(m | 24);
            out.write((int) v);
        } else if (v < 0x10000) {
            out.write(m | 25);
            out.write((int) (v >> 8));
            out.write((int) v);
        } else if (v < 0x100000000L) {
            out.write(m | 26);
            for (int i = 3; i >= 0; i--) out.write((int) (v >> (8 * i)));
        } else {
            out.write(m | 27);
            for (int i = 7; i >= 0; i--) out.write((int) (v >> (8 * i)));
        }
    }

    // ------------------------------------------------------------------ dekódování

    static Object decode(byte[] data) throws IOException {
        return decode(data, 0, data.length);
    }

    static Object decode(byte[] data, int off, int len) throws IOException {
        Reader r = new Reader(data, off, off + len);
        return r.read();
    }

    /** Délka prvního CBOR objektu od pozice off (kvůli authData s rozšířeními apod.). */
    static int length(byte[] data, int off) throws IOException {
        Reader r = new Reader(data, off, data.length);
        r.read();
        return r.pos - off;
    }

    private static final class Reader {
        final byte[] d;
        int pos;
        final int end;

        Reader(byte[] d, int pos, int end) {
            this.d = d;
            this.pos = pos;
            this.end = end;
        }

        int u8() throws IOException {
            if (pos >= end) throw new IOException("CBOR: konec dat");
            return d[pos++] & 0xFF;
        }

        long arg(int info) throws IOException {
            if (info < 24) return info;
            int n;
            switch (info) {
                case 24:
                    n = 1;
                    break;
                case 25:
                    n = 2;
                    break;
                case 26:
                    n = 4;
                    break;
                case 27:
                    n = 8;
                    break;
                default:
                    throw new IOException("CBOR: nepodporovaná délka");
            }
            long v = 0;
            for (int i = 0; i < n; i++) v = (v << 8) | u8();
            return v;
        }

        byte[] bytes(long n) throws IOException {
            if (n < 0 || pos + n > end) throw new IOException("CBOR: krátká data");
            byte[] b = new byte[(int) n];
            System.arraycopy(d, pos, b, 0, (int) n);
            pos += (int) n;
            return b;
        }

        Object read() throws IOException {
            int ib = u8();
            int major = ib >> 5;
            int info = ib & 0x1F;
            switch (major) {
                case 0:
                    return arg(info);
                case 1:
                    return -1 - arg(info);
                case 2:
                    return bytes(arg(info));
                case 3:
                    return new String(bytes(arg(info)), StandardCharsets.UTF_8);
                case 4: {
                    long n = arg(info);
                    List<Object> l = new ArrayList<>();
                    for (long i = 0; i < n; i++) l.add(read());
                    return l;
                }
                case 5: {
                    long n = arg(info);
                    Map<Object, Object> m = new LinkedHashMap<>();
                    for (long i = 0; i < n; i++) {
                        Object k = read();
                        m.put(k, read());
                    }
                    return m;
                }
                case 6:
                    arg(info);          // tag – ignorovat
                    return read();
                default:
                    if (info == 20) return false;
                    if (info == 21) return true;
                    if (info == 22 || info == 23) return null;
                    throw new IOException("CBOR: nepodporovaný typ");
            }
        }
    }

    // ------------------------------------------------------------------ pomocníci pro mapy s číselnými klíči

    static Object get(Map<?, ?> m, long key) {
        return m == null ? null : m.get(key);
    }

    static byte[] bytes(Map<?, ?> m, long key) {
        Object o = get(m, key);
        return o instanceof byte[] ? (byte[]) o : null;
    }

    @SuppressWarnings("unchecked")
    static Map<Object, Object> map(Object o) {
        return o instanceof Map ? (Map<Object, Object>) o : null;
    }
}
