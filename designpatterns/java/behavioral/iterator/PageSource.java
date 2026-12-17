package behavioral.iterator;

/**
 * Anything that serves songs page by page, such as a web API.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface PageSource {

    /**
     * Fetches one page.
     *
     * @param index 0-based page number
     * @return the page
     */
    SongPage fetchPage(int index);
}
