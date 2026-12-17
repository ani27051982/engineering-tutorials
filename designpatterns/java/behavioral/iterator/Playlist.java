package behavioral.iterator;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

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
}
