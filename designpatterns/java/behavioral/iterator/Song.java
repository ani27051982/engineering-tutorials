package behavioral.iterator;

/**
 * One playlist entry.
 *
 * @param title song title
 * @param genre genre used by {@link Playlist#genreIterator(String)}
 */
public record Song(String title, String genre) {
}
