package structural.proxy;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;

/**
 * The real subject: pretend this is a remote database where each call is slow and costs money.
 * It counts its calls so tests can prove when a proxy answered from cache instead.
 *
 * @author Animesh Kumar Dubey
 */
public final class SlowDataService implements DataService {

    private final Map<String, String> records;
    private int backendCalls;

    /**
     * Creates the service over fixed data.
     *
     * @param records key to value (copied)
     */
    public SlowDataService(Map<String, String> records) {
        this.records = new TreeMap<>(records);
    }

    @Override
    public String fetch(String key) {
        backendCalls++;
        String value = records.get(key);
        if (value == null) {
            throw new NoSuchElementException("no record " + key);
        }
        return value;
    }

    /**
     * Changes a record (simulates another writer updating the database).
     *
     * @param key record key
     * @param value new value
     */
    public void update(String key, String value) {
        records.put(key, value);
    }

    /**
     * How many times {@link #fetch} actually ran.
     *
     * @return call count
     */
    public int backendCalls() {
        return backendCalls;
    }
}
