package behavioral.memento;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The caretaker of the Memento pattern: a bounded undo stack.
 *
 * <p>It is generic over the snapshot type and only pushes and pops, so it works for any
 * originator and cannot depend on what a snapshot holds (for {@link Editor.Snapshot} it could not
 * read the fields anyway: they are private to {@link Editor}).
 *
 * @param <S> snapshot type
 *
 * @author Animesh Kumar Dubey
 */
public final class History<S> {

    private final Deque<S> stack = new ArrayDeque<>(); // head = newest
    private final int maxSize;

    /**
     * Keeps at most {@code maxSize} snapshots.
     *
     * @param maxSize the bound, at least 1
     * @throws IllegalArgumentException if {@code maxSize < 1}
     */
    public History(int maxSize) {
        if (maxSize < 1) {
            throw new IllegalArgumentException("maxSize must be at least 1: " + maxSize);
        }
        this.maxSize = maxSize;
    }

    /**
     * Stores a snapshot; when full, the oldest one is dropped, never the newest.
     *
     * @param snapshot the snapshot, not null
     */
    public void push(S snapshot) {
        stack.push(snapshot);
        if (stack.size() > maxSize) {
            stack.removeLast();
        }
    }

    /**
     * Removes and returns the newest snapshot.
     *
     * @return the newest snapshot
     * @throws IllegalStateException if nothing is saved
     */
    public S pop() {
        S snapshot = stack.poll();
        if (snapshot == null) {
            throw new IllegalStateException("nothing to restore: the history is empty");
        }
        return snapshot;
    }

    /**
     * Number of stored snapshots.
     *
     * @return the size
     */
    public int size() {
        return stack.size();
    }

    /**
     * Whether nothing is stored.
     *
     * @return true when empty
     */
    public boolean isEmpty() {
        return stack.isEmpty();
    }
}
