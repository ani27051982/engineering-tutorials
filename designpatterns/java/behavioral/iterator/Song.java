package behavioral.iterator;

/**
 * One playlist entry.
 *
 * @param title song title
 * @param genre genre used by {@link Playlist#genreIterator(String)}
 *
 * @author Animesh Kumar Dubey
 */
public record Song(String title, String genre) {
}
