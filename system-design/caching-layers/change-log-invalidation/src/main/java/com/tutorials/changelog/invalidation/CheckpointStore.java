package com.tutorials.changelog.invalidation;

/**
 * Durable storage for the {@link Checkpoint}. This one is an object that outlives the invalidator
 * in the same process; a real one is a small table, a replicated log topic or a file with fsync.
 *
 * @author Animesh Kumar Dubey
 */
public final class CheckpointStore {

    private Checkpoint saved;
    private long saves;

    /**
     * Replaces the checkpoint in one step.
     *
     * @param checkpoint the new one
     */
    public synchronized void save(Checkpoint checkpoint) {
        saved = checkpoint;
        saves++;
    }

    /** @return the last saved checkpoint, or null when there is none */
    public synchronized Checkpoint load() {
        return saved;
    }

    /** @return how often one was written */
    public synchronized long saves() {
        return saves;
    }
}
