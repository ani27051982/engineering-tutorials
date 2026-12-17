package microservices.canary;

import java.nio.charset.StandardCharsets;

/**
 * Stable bucketing with FNV-1a (32 bit), shared by the canary and feature-flag lessons.
 *
 * <p>A user must land in the same bucket on every request, on every server and in every language.
 * {@link String#hashCode()} is stable in Java but not specified across languages, so the lessons
 * use FNV-1a, which is specified to the bit:
 * <pre>
 * h = 2166136261
 * for each UTF-8 byte b:  h = ((h XOR b) * 16777619) mod 2^32
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class StableHash {

    /** FNV-1a 32-bit offset basis. */
    public static final int OFFSET_BASIS = (int) 2166136261L;
    /** FNV-1a 32-bit prime. */
    public static final int PRIME = 16777619;

    private StableHash() {
    }

    /**
     * FNV-1a 32-bit hash of the UTF-8 bytes of the text.
     *
     * @param text any string
     * @return the hash as an unsigned value, 0 .. 2^32 - 1
     */
    public static long fnv1a32(String text) {
        int h = OFFSET_BASIS;
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            // Java bytes are signed; the mask turns -61 back into the UTF-8 byte 195.
            h ^= b & 0xFF;
            h *= PRIME; // int overflow is exactly "mod 2^32"
        }
        return Integer.toUnsignedLong(h);
    }

    /**
     * Bucket 0..99 of a key; the same key always gives the same bucket.
     *
     * @param key user id or {@code "<flag>:<user>"}
     * @return the bucket
     */
    public static int stableBucket(String key) {
        // fnv1a32 is unsigned; a signed int here could give a negative bucket.
        return (int) (fnv1a32(key) % 100);
    }
}
