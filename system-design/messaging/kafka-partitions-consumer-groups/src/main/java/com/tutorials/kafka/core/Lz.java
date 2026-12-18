package com.tutorials.kafka.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * A small LZ77 compressor, standing in for the lz4, snappy or zstd codec a real producer
 * applies to a whole batch. It is written here (instead of using {@code java.util.zip})
 * so that compressed sizes are identical on every machine and can go into golden files.
 *
 * <p>Format: a control byte below 0x80 is followed by {@code control + 1} literal bytes; a
 * control byte of 0x80 or more is a match of {@code (control & 0x7f) + 4} bytes copied
 * from {@code offset} bytes back, the offset in the next two bytes (big endian). Matches
 * are found with a hash table of 4-byte prefixes.
 *
 * <p>The point it makes is the real one: records in one batch repeat field names and
 * values, so the bigger the batch, the better it compresses, and the fewer bytes the
 * broker writes, replicates and serves.
 *
 * @author Animesh Kumar Dubey
 */
public final class Lz {

    private static final int MIN_MATCH = 4;
    private static final int MAX_MATCH = 131;
    private static final int MAX_LITERALS = 128;
    private static final int WINDOW = 65_535;

    private Lz() {
    }

    /**
     * @param in bytes to compress
     * @return compressed bytes
     */
    public static byte[] compress(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length / 2 + 16);
        int[] table = new int[1 << 14];
        Arrays.fill(table, -1);
        int i = 0;
        int literalStart = 0;
        while (i + MIN_MATCH <= in.length) {
            int h = hash(in, i);
            int candidate = table[h];
            table[h] = i;
            if (candidate >= 0 && i - candidate <= WINDOW && matches(in, candidate, i)) {
                int len = MIN_MATCH;
                while (i + len < in.length && len < MAX_MATCH && in[candidate + len] == in[i + len]) {
                    len++;
                }
                flushLiterals(in, literalStart, i, out);
                int offset = i - candidate;
                out.write(0x80 | (len - MIN_MATCH));
                out.write(offset >>> 8);
                out.write(offset & 0xff);
                for (int k = 1; k < len && i + k + MIN_MATCH <= in.length; k++) {
                    table[hash(in, i + k)] = i + k;
                }
                i += len;
                literalStart = i;
            } else {
                i++;
            }
        }
        flushLiterals(in, literalStart, in.length, out);
        return out.toByteArray();
    }

    /**
     * @param in output of {@link #compress}
     * @return the original bytes
     */
    public static byte[] decompress(byte[] in) {
        byte[] out = new byte[Math.max(16, in.length * 4)];
        int n = 0;
        int i = 0;
        while (i < in.length) {
            int control = in[i++] & 0xff;
            int len = control < 0x80 ? control + 1 : (control & 0x7f) + MIN_MATCH;
            if (n + len > out.length) {
                out = Arrays.copyOf(out, Math.max(out.length * 2, n + len));
            }
            if (control < 0x80) {
                System.arraycopy(in, i, out, n, len);
                i += len;
            } else {
                int offset = ((in[i] & 0xff) << 8) | (in[i + 1] & 0xff);
                i += 2;
                for (int k = 0; k < len; k++) { // byte by byte: a match may overlap its own output
                    out[n + k] = out[n - offset + k];
                }
            }
            n += len;
        }
        return Arrays.copyOf(out, n);
    }

    private static boolean matches(byte[] in, int a, int b) {
        return in[a] == in[b] && in[a + 1] == in[b + 1] && in[a + 2] == in[b + 2] && in[a + 3] == in[b + 3];
    }

    private static int hash(byte[] in, int i) {
        int v = (in[i] & 0xff) | (in[i + 1] & 0xff) << 8 | (in[i + 2] & 0xff) << 16 | (in[i + 3] & 0xff) << 24;
        return (v * 0x9E3779B1) >>> 18;
    }

    private static void flushLiterals(byte[] in, int from, int to, ByteArrayOutputStream out) {
        while (from < to) {
            int n = Math.min(MAX_LITERALS, to - from);
            out.write(n - 1);
            out.write(in, from, n);
            from += n;
        }
    }
}
