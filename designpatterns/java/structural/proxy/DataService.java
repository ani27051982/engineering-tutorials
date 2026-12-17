package structural.proxy;

/**
 * The subject interface: both the real service and its proxies implement it.
 *
 * @author Animesh Kumar Dubey
 */
public interface DataService {

    /**
     * Fetches the value stored under a key.
     *
     * @param key record key
     * @return the value
     * @throws java.util.NoSuchElementException if the key does not exist
     */
    String fetch(String key);
}
