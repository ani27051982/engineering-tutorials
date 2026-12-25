package com.tutorials.controlplane.store;

import com.tutorials.controlplane.support.Hashing;
import java.util.HexFormat;

/**
 * An object and its tag. The tag changes with the content, like an HTTP {@code ETag}.
 *
 * @param bytes the content. Do not change the array
 * @param tag   what to give to {@link ObjectStore#putIf} to replace exactly this content
 * @author Animesh Kumar Dubey
 */
public record StoredObject(byte[] bytes, String tag) {

    /**
     * Creates an object with the tag that belongs to its content.
     *
     * @param bytes the content
     * @return the object
     */
    public static StoredObject of(byte[] bytes) {
        return new StoredObject(bytes, HexFormat.of().formatHex(Hashing.sha256(bytes, bytes.length), 0, 16));
    }
}
