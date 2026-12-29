package support;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * Child-JVM program for the pre-sizing test: prints how many buckets {@code new HashMap<>(n)} and
 * {@code HashMap.newHashMap(n)} really allocate for each {@code n} given as an argument.
 *
 * <p>It reads the private field {@code HashMap.table}, so it needs
 * {@code --add-opens=java.base/java.util=ALL-UNNAMED}. For tests only: never do this in an application.
 *
 * @author Animesh Kumar Dubey
 */
public final class HashTableSizeProbe {

    private HashTableSizeProbe() {
    }

    /** Prints "n constructorBuckets newHashMapBuckets" for every argument. */
    public static void main(String[] args) throws ReflectiveOperationException {
        for (String arg : args) {
            int n = Integer.parseInt(arg);
            System.out.println(n + " " + buckets(new HashMap<>(n)) + " " + buckets(HashMap.newHashMap(n)));
        }
    }

    private static int buckets(Map<Integer, Integer> map) throws ReflectiveOperationException {
        map.put(1, 1); // the table is created by the first put
        Field table = HashMap.class.getDeclaredField("table");
        table.setAccessible(true);
        return ((Object[]) table.get(map)).length;
    }
}
