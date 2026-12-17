package behavioral.iterator;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Walks a list from the first element to the last.
 *
 * <p>Implements {@link java.util.Iterator}, the JDK's own form of the pattern, so it works with
 * every API that takes an iterator. {@link #hasNext()} never advances.
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class ForwardIterator<T> implements Iterator<T> {

    private final List<T> items;
    private int pos;

    /**
     * Iterates over an immutable copy of {@code items}, so later changes to the list do not leak in.
     *
     * @param items elements to walk
     */
    public ForwardIterator(List<T> items) {
        this.items = List.copyOf(items);
    }

    @Override
    public boolean hasNext() {
        return pos < items.size();
    }

    @Override
    public T next() {
        if (!hasNext()) {
            throw new NoSuchElementException("forward iterator is exhausted");
        }
        return items.get(pos++);
    }
}
