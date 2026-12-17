package behavioral.iterator;

import java.util.List;

/**
 * A fake paged web API: {@code fetchPage(i)} returns songs {@code [i*k, (i+1)*k)}.
 * {@link #fetchCount()} counts calls, which is how the tests prove that {@link PaginatedIterator}
 * is lazy.
 *
 * @author Animesh Kumar Dubey
 */
public final class PagedSongApi implements PageSource {

    private final List<Song> songs;
    private final int pageSize;
    private int fetches;

    /**
     * Serves {@code songs} in pages of {@code pageSize}.
     *
     * @param songs the catalogue (copied)
     * @param pageSize songs per page, at least 1
     * @throws IllegalArgumentException if {@code pageSize < 1}
     */
    public PagedSongApi(List<Song> songs, int pageSize) {
        if (pageSize < 1) {
            throw new IllegalArgumentException("pageSize must be at least 1: " + pageSize);
        }
        this.songs = List.copyOf(songs);
        this.pageSize = pageSize;
    }

    /**
     * Returns one page; every call counts as one network round trip.
     *
     * @param index 0-based page number
     * @return the page
     */
    @Override
    public SongPage fetchPage(int index) {
        fetches++;
        // long arithmetic: index * pageSize must not overflow for large page numbers
        long start = Math.min((long) index * pageSize, songs.size());
        long end = Math.min(start + pageSize, songs.size());
        return new SongPage(songs.subList((int) start, (int) end), end < songs.size());
    }

    /**
     * Pages fetched so far.
     *
     * @return the number of {@link #fetchPage(int)} calls
     */
    public int fetchCount() {
        return fetches;
    }
}
