package com.tutorials.controlplane.data;

import java.io.IOException;
import java.util.Optional;

/**
 * The disk of a data server. It holds the last good files and survives a restart.
 *
 * @author Animesh Kumar Dubey
 */
public interface Disk {

    /**
     * Reads a file.
     *
     * @param name    its name
     * @param maxSize a longer file is not read to its end
     * @return the bytes, not checked; empty if there is no such file or the disk does not work
     */
    Optional<byte[]> load(String name, int maxSize);

    /**
     * Replaces a file, completely or not at all.
     *
     * @param name  its name
     * @param bytes the new content
     * @throws IOException if it is not safe on the disk now. The old file is still there then
     */
    void save(String name, byte[] bytes) throws IOException;
}
