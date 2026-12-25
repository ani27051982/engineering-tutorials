package com.tutorials.controlplane.data;

import com.tutorials.controlplane.support.VirtualClock;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A disk for examples and tests. It can take time on a {@link VirtualClock}, be full, and lose a bit.
 *
 * @author Animesh Kumar Dubey
 */
public final class MemoryDisk implements Disk {

    private final Map<String, byte[]> files = new HashMap<>();
    private final VirtualClock clock;
    private final long callMs;
    private boolean full;

    /**
     * Creates an empty disk.
     *
     * @param clock  moved on by every call
     * @param callMs how long a call takes
     */
    public MemoryDisk(VirtualClock clock, long callMs) {
        this.clock = clock;
        this.callMs = callMs;
    }

    /**
     * Fills the disk up, or makes room again.
     *
     * @param nowFull true if nothing can be saved any more
     */
    public void setFull(boolean nowFull) {
        this.full = nowFull;
    }

    /**
     * Turns one bit around in the middle of a file.
     *
     * @param name the file
     */
    public void damage(String name) {
        byte[] bytes = files.get(name).clone();
        bytes[bytes.length / 2] ^= 1;
        files.put(name, bytes);
    }

    @Override
    public Optional<byte[]> load(String name, int maxSize) {
        clock.advance(callMs);
        return Optional.ofNullable(files.get(name));
    }

    @Override
    public void save(String name, byte[] bytes) throws IOException {
        clock.advance(callMs);
        if (full) {
            throw new IOException("no space left on the disk");
        }
        files.put(name, bytes);
    }
}
