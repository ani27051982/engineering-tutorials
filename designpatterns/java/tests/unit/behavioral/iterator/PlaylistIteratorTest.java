package unit.behavioral.iterator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.iterator.FilterIterator;
import behavioral.iterator.ForwardIterator;
import behavioral.iterator.PagedSongApi;
import behavioral.iterator.PaginatedIterator;
import behavioral.iterator.Playlist;
import behavioral.iterator.ReverseIterator;
import behavioral.iterator.Song;
import behavioral.iterator.SongPage;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for PlaylistIterator.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PlaylistIteratorTest {

    private static Playlist playlist() {
        Playlist p = new Playlist();
        p.add("Blue Train", "jazz");
        p.add("Paranoid", "rock");
        p.add("So What", "jazz");
        return p;
    }

    private static List<String> titles(Iterator<Song> it) {
        List<String> out = new ArrayList<>();
        while (it.hasNext()) {
            out.add(it.next().title());
        }
        return out;
    }

    private static List<Song> songs(int n) {
        return IntStream.range(0, n).mapToObj(i -> new Song("T" + i, "pop")).toList();
    }

    @Test
    void forwardAndReverseOrders() {
        assertEquals(List.of("Blue Train", "Paranoid", "So What"), titles(playlist().iterator()));
        assertEquals(List.of("So What", "Paranoid", "Blue Train"), titles(playlist().reverseIterator()));
    }

    @Test
    void nextOnExhaustedIteratorThrowsAndStaysExhausted() {
        Iterator<Integer> it = new ForwardIterator<>(List.of(1));
        assertEquals(1, it.next());
        assertThrows(NoSuchElementException.class, it::next);
        assertThrows(NoSuchElementException.class, it::next);
        assertFalse(it.hasNext());
    }

    @Test
    void emptyCollections() {
        Playlist empty = new Playlist();
        for (Iterator<Song> it : List.of(empty.iterator(), empty.reverseIterator(), empty.genreIterator("jazz"))) {
            assertFalse(it.hasNext());
            assertThrows(NoSuchElementException.class, it::next);
        }
    }

    @Test
    void hasNextIsIdempotent() {
        Iterator<Song> it = playlist().genreIterator("jazz");
        for (int i = 0; i < 5; i++) {
            assertTrue(it.hasNext());
        }
        assertEquals("Blue Train", it.next().title());
        assertTrue(it.hasNext() && it.hasNext());
        assertEquals("So What", it.next().title());
        assertFalse(it.hasNext());
    }

    @Test
    void genreWithNoMatchIsEmpty() {
        Iterator<Song> it = playlist().genreIterator("blues");
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
    }

    @Test
    void filterWrapsAnyIteratorAndPassesNulls() {
        Iterator<Integer> evens = new FilterIterator<>(new ReverseIterator<>(List.of(1, 2, 3, 4, 5, 6)), n -> n % 2 == 0);
        List<Integer> got = new ArrayList<>();
        evens.forEachRemaining(got::add);
        assertEquals(List.of(6, 4, 2), got);

        List<String> withNull = new ArrayList<>();
        withNull.add(null);
        withNull.add("x");
        Iterator<String> all = new FilterIterator<>(withNull.iterator(), s -> true);
        assertTrue(all.hasNext());
        assertEquals(null, all.next());
        assertEquals("x", all.next());
    }

    @Test
    void iteratorIsASnapshotOfThePlaylist() {
        Playlist p = playlist();
        Iterator<Song> it = p.iterator();
        p.add("Late addition", "pop");
        assertEquals(3, titles(it).size());
        assertEquals(4, p.size());
    }

    @Test
    void playlistWorksInForEach() {
        List<String> got = new ArrayList<>();
        for (Song s : playlist()) {
            got.add(s.title());
        }
        assertEquals(List.of("Blue Train", "Paranoid", "So What"), got);
    }

    @Test
    void pagedApiPagesAndCounts() {
        PagedSongApi api = new PagedSongApi(songs(5), 2);
        SongPage page = api.fetchPage(2);
        assertEquals(List.of(new Song("T4", "pop")), page.items());
        assertFalse(page.hasMore());
        assertTrue(api.fetchPage(0).hasMore());
        assertEquals(List.of(), api.fetchPage(Integer.MAX_VALUE).items()); // no int overflow
        assertEquals(3, api.fetchCount());
    }

    @Test
    void pagedApiRejectsPageSizeBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> new PagedSongApi(List.of(), 0));
    }

    @Test
    void paginatedIteratorIsLazy() {
        PagedSongApi api = new PagedSongApi(songs(5), 2);
        PaginatedIterator it = new PaginatedIterator(api);
        assertEquals(0, api.fetchCount(), "constructor must not fetch");
        assertEquals("T0", it.next().title());
        assertEquals("T1", it.next().title());
        assertEquals(1, api.fetchCount());
        assertTrue(it.hasNext());
        assertEquals(2, api.fetchCount());
        assertEquals(List.of("T2", "T3", "T4"), titles(it));
        assertEquals(3, api.fetchCount());
        assertThrows(NoSuchElementException.class, it::next);
        assertEquals(3, api.fetchCount(), "no fetch after a page said hasMore=false");
    }

    @Test
    void paginatedIteratorFetchesOnceForAnEmptyApi() {
        PagedSongApi api = new PagedSongApi(List.of(), 3);
        PaginatedIterator it = new PaginatedIterator(api);
        assertFalse(it.hasNext());
        assertFalse(it.hasNext());
        assertEquals(1, api.fetchCount());
    }

    @Test
    void paginatedIteratorSkipsEmptyPagesThatSayHasMore() {
        PagedSongApi api = new PagedSongApi(songs(3), 2);
        PaginatedIterator it = new PaginatedIterator(i -> i == 0 ? new SongPage(List.of(), true) : api.fetchPage(i));
        assertEquals(List.of("T2"), titles(it));
    }

    @Test
    void failedPageFetchIsRepeatedNotSkipped() {
        // Counting the page before fetching it would lose T0 and T1 after one failed call.
        PagedSongApi api = new PagedSongApi(songs(3), 2);
        AtomicInteger calls = new AtomicInteger();
        PaginatedIterator it = new PaginatedIterator(i -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("connection reset");
            }
            return api.fetchPage(i);
        });
        assertThrows(IllegalStateException.class, it::hasNext);
        assertEquals(List.of("T0", "T1", "T2"), titles(it));
    }
}
