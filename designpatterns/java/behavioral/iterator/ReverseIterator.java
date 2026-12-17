package behavioral.iterator;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Walks a list from the last element to the first.
 *
 * @param <T> element type
 *
 * @author Animesh Kumar Dubey
 */
public final class ReverseIterator<T> implements Iterator<T> {

    private final List<T> items;
    private int pos; // index of the next element; -1 means exhausted

    /**
     * Iterates over an immutable copy of {@code items}, starting at the last element.
     *
     * @param items elements to walk
     */
    public ReverseIterator(List<T> items) {
        this.items = List.copyOf(items);
        this.pos = this.items.size() - 1; // size - 1, not size: the classic off-by-one
    }

    @Override
    public boolean hasNext() {
        return pos >= 0;
    }

    @Override
    public T next() {
        if (!hasNext()) {
            throw new NoSuchElementException("reverse iterator is exhausted");
        }
        return items.get(pos--);
    }
}
