package com.tutorials.controlplane.settings;

import com.tutorials.controlplane.support.Hashing;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;

/**
 * What every published file has around its content.
 *
 * <pre>
 * offset  bytes  field
 * 0       8      what it is: SETTINGS or STOPLIST
 * 8       4      number of the format, 1
 * 12      4      length of the whole file
 * 16      8      version
 * 24      8      when it was written, milliseconds since 1970
 * 32      8      version of the last big deletion that an operator confirmed
 * 40      16     group of servers it is for
 * 56      8      which key signed it
 * 64      16     how many slots of each of the four kinds are used
 * 80      48     zero
 * 128     ...    the slots, used or not
 * end-96  32     SHA-256 over everything before
 * end-64  64     Ed25519 signature over that SHA-256
 * </pre>
 *
 * The signature covers the hash and the hash covers the file, so the file is read only once.
 *
 * @author Animesh Kumar Dubey
 */
final class Envelope {

    static final int HEADER = 128;
    static final int DIGEST = 32;
    static final int TRAILER = DIGEST + 64;
    static final int FORMAT = 1;

    /** The first 80 bytes. */
    record Header(String what, int format, int length, long version, long writtenAt, long bigDeletionAt, String group,
                  String keyId, int[] used) {
    }

    private Envelope() {
    }

    /** Makes a file of the given size and fills in the header. The buffer then stands at the first slot. */
    static ByteBuffer begin(String what, int size, long version, long writtenAt, long bigDeletionAt, String group,
                            SigningKey key, int... used) {
        ByteBuffer file = ByteBuffer.allocate(size);
        putText(file, what, 8);
        file.putInt(FORMAT).putInt(size).putLong(version).putLong(writtenAt).putLong(bigDeletionAt);
        putText(file, group, 16);
        file.put(TrustedKeys.id(key.publicKey()));
        for (int n : used) {
            file.putInt(n);
        }
        return file.position(HEADER);
    }

    /** Writes the hash and the signature into the last 96 bytes. */
    static byte[] seal(ByteBuffer file, SigningKey key) {
        byte[] bytes = file.array();
        byte[] digest = Hashing.sha256(bytes, bytes.length - TRAILER);
        file.put(bytes.length - TRAILER, digest);
        file.put(bytes.length - TRAILER + DIGEST, key.sign(digest));
        return bytes;
    }

    static Header header(byte[] bytes) {
        ByteBuffer file = ByteBuffer.wrap(bytes);
        String what = text(file, 8);
        int format = file.getInt();
        int length = file.getInt();
        long version = file.getLong();
        long writtenAt = file.getLong();
        long bigDeletionAt = file.getLong();
        String group = text(file, 16);
        byte[] id = new byte[8];
        file.get(id);
        return new Header(what, format, length, version, writtenAt, bigDeletionAt, group, HexFormat.of().formatHex(id),
                new int[] {file.getInt(), file.getInt(), file.getInt(), file.getInt()});
    }

    /** The checks that do not look at the content. */
    static void check(byte[] bytes, String what, int size, TrustedKeys trusted, String group, Set<Check> checks)
            throws Refused {
        if (checks.contains(Check.FORMAT)) {
            if (bytes.length != size) {
                throw new Refused(Check.FORMAT, bytes.length + " bytes instead of " + size);
            }
            Header h = header(bytes);
            if (!h.what().equals(what) || h.format() != FORMAT || h.length() != size) {
                throw new Refused(Check.FORMAT, "not a file of the kind " + what + ", format " + FORMAT);
            }
        }
        byte[] digest = Hashing.sha256(bytes, size - TRAILER);
        if (checks.contains(Check.CHECKSUM)
                && !Arrays.equals(digest, 0, DIGEST, bytes, size - TRAILER, size - TRAILER + DIGEST)) {
            throw new Refused(Check.CHECKSUM, "the content does not match its SHA-256");
        }
        Header h = header(bytes);
        if (checks.contains(Check.SIGNATURE)
                && !trusted.verify(h.keyId(), digest, Arrays.copyOfRange(bytes, size - TRAILER + DIGEST, size))) {
            throw new Refused(Check.SIGNATURE, "not signed by a key that this server trusts (key " + h.keyId() + ")");
        }
        if (checks.contains(Check.GROUP) && !h.group().equals(group)) {
            throw new Refused(Check.GROUP, "written for the group " + h.group() + ", not for " + group);
        }
    }

    /** Writes a text into a field of fixed width, filled up with zeros. */
    static void putText(ByteBuffer file, String text, int width) {
        byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
        if (bytes.length > width) {
            throw new IllegalArgumentException("longer than " + width + " bytes: " + text);
        }
        file.put(bytes).position(file.position() + width - bytes.length);
    }

    /** Reads such a field. Any bytes give some text, so a damaged file is found by a check and not by an exception. */
    static String text(ByteBuffer file, int width) {
        byte[] bytes = new byte[width];
        file.get(bytes);
        int end = 0;
        while (end < width && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, 0, end, StandardCharsets.ISO_8859_1);
    }
}
