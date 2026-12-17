package behavioral.iterator;

import java.util.List;

/**
 * One page returned by a paged source.
 *
 * @param items the songs on this page
 * @param hasMore whether a later page exists
 *
 * @author Animesh Kumar Dubey
 */
public record SongPage(List<Song> items, boolean hasMore) {

    /**
     * Copies the items so the page is immutable.
     *
     * @param items the songs on this page
     * @param hasMore whether a later page exists
     */
    public SongPage {
        items = List.copyOf(items);
    }
}
