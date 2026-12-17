package behavioral.iterator;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * The aggregate of the Iterator pattern: owns the songs and hands out iterators instead of its
 * list. Every iterator works on a snapshot taken when it is created, so adding a song later does
 * not change an iterator that is already running.
 *
 * @author Animesh Kumar Dubey
 */
public final class Playlist implements Iterable<Song> {

    private final List<Song> songs = new ArrayList<>();

    /** Creates an empty playlist. */
    public Playlist() {
        // no songs yet
    }

    /**
     * Appends a song.
     *
     * @param title song title
     * @param genre song genre
     * @return the new song
     */
    public Song add(String title, String genre) {
        Song song = new Song(title, genre);
        songs.add(song);
        return song;
    }

    /**
     * Number of songs.
     *
     * @return the size
     */
    public int size() {
        return songs.size();
    }

    /**
     * Songs in insertion order, over a snapshot. Also makes the playlist usable in for-each loops.
     *
     * @return a forward iterator
     */
    @Override
    public Iterator<Song> iterator() {
        return new ForwardIterator<>(songs);
    }

    /**
     * Songs from last to first.
     *
     * @return a reverse iterator
     */
    public Iterator<Song> reverseIterator() {
        return new ReverseIterator<>(songs);
    }

    /**
     * Songs of one genre, in insertion order.
     *
     * @param genre genre to keep
     * @return a filtering iterator
     */
    public Iterator<Song> genreIterator(String genre) {
        return new FilterIterator<>(iterator(), song -> song.genre().equals(genre));
    }

    /**
     * A copy of the songs, for building other sources (such as {@link PagedSongApi}).
     *
     * @return the songs in insertion order
     */
    public List<Song> songs() {
        return List.copyOf(songs);
    }

    /**
     * Runnable demo of the Iterator lesson: one playlist walked forwards, backwards and filtered
     * by genre without exposing its list, then a paged API walked lazily so each page is fetched
     * only when the iteration reaches it. An exhausted iterator throws.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.iterator.Playlist}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Iterator: Playlist ==");
        Playlist playlist = new Playlist();
        playlist.add("Blue Train", "jazz");
        playlist.add("Paranoid", "rock");
        playlist.add("So What", "jazz");
        playlist.add("Back in Black", "rock");
        System.out.println("forward -> " + titles(playlist.iterator()));
        System.out.println("reverse -> " + titles(playlist.reverseIterator()));
        System.out.println("genre rock -> " + titles(playlist.genreIterator("rock")));
        System.out.println("genre pop -> " + titles(playlist.genreIterator("pop")));

        PagedSongApi api = new PagedSongApi(playlist.songs(), 2);
        Iterator<Song> paged = new PaginatedIterator(api);
        System.out.println("paged (2 per page) before next() -> fetches " + api.fetchCount());
        // Laziness: the first next() loads page 0 only; page 1 waits until song 3 is needed.
        Song first = paged.next();
        System.out.println("next() -> " + first.title() + ", fetches " + api.fetchCount());
        paged.next();
        paged.next();
        System.out.println("next() x2 more -> fetches " + api.fetchCount());
        while (paged.hasNext()) {
            paged.next();
        }
        try {
            paged.next();
        } catch (NoSuchElementException e) {
            System.out.println("next() after the last song -> error: " + e.getMessage());
        }
        try {
            new PagedSongApi(playlist.songs(), 0);
        } catch (IllegalArgumentException e) {
            System.out.println("new PagedSongApi(songs, 0) -> error: " + e.getMessage());
        }
    }

    private static List<String> titles(Iterator<Song> it) {
        List<String> out = new ArrayList<>();
        while (it.hasNext()) {
            out.add(it.next().title());
        }
        return out;
    }
}
