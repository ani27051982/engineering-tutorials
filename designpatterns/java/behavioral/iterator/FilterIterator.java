package behavioral.iterator;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.function.Predicate;

/**
 * Yields only the elements of a source iterator that match a predicate.
 *
 * <p>To answer {@link #hasNext()} it must find the next match, so it pulls from the source and
 * keeps that one element buffered until {@link #next()} returns it. Without the buffer,
 * {@code hasNext()} would swallow a match. A separate flag (not {@code null}) marks the buffer as
 * full, so {@code null} elements pass through correctly.
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class FilterIterator<T> implements Iterator<T> {

    private final Iterator<? extends T> source;
    private final Predicate<? super T> keep;
    private T buffered;
    private boolean hasBuffered;

    /**
     * Wraps {@code source}.
     *
     * @param source any iterator
     * @param keep decides which elements pass
     */
    public FilterIterator(Iterator<? extends T> source, Predicate<? super T> keep) {
        this.source = source;
        this.keep = keep;
    }

    @Override
    public boolean hasNext() {
        while (!hasBuffered && source.hasNext()) {
            T candidate = source.next();
            if (keep.test(candidate)) {
                buffered = candidate;
                hasBuffered = true;
            }
        }
        return hasBuffered;
    }

    @Override
    public T next() {
        if (!hasNext()) {
            throw new NoSuchElementException("filter iterator is exhausted");
        }
        T item = buffered;
        buffered = null;
        hasBuffered = false;
        return item;
    }
}
