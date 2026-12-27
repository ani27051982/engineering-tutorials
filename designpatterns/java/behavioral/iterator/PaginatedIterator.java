package behavioral.iterator;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Walks every song of a {@link PageSource}, one page at a time.
 *
 * <p>Nothing is fetched in the constructor. A page is fetched only when a song that is not loaded
 * yet is needed, and never after a page said {@code hasMore == false}.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaginatedIterator implements Iterator<Song> {

    private final PageSource source;
    private List<Song> page = List.of();
    private int posInPage;
    private int nextPage;
    private boolean hasMore = true;

    /**
     * Iterates over {@code source} lazily.
     *
     * @param source the paged source
     */
    public PaginatedIterator(PageSource source) {
        this.source = source;
    }

    private void ensureLoaded() {
        // while, not if: an empty page that still says hasMore must not end the walk
        while (posInPage >= page.size() && hasMore) {
            SongPage fetched = source.fetchPage(nextPage);
            nextPage++; // only now: if fetchPage throws, the next call asks for the same page again
            page = fetched.items();
            posInPage = 0;
            hasMore = fetched.hasMore();
        }
    }

    @Override
    public boolean hasNext() {
        ensureLoaded();
        return posInPage < page.size();
    }

    @Override
    public Song next() {
        if (!hasNext()) {
            throw new NoSuchElementException("paginated iterator is exhausted");
        }
        return page.get(posInPage++);
    }
}
