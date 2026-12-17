package inventory;

/**
 * Sample class for the Java 20 reflection lesson (AccessFlag / ClassFileFormatVersion). Not part
 * of the Maven build: tests/integration/ClassFileInspectionIntegrationTest compiles it for two
 * different releases, reads the class-file version and inspects the flags of what it loaded.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class Item {

    /** A constant: public static final. */
    public static final String CATEGORY = "general";

    /** Transient: not serialized. */
    protected transient int cachedHash;

    /** Abstract: subclasses decide the price. */
    public abstract long priceInCents();

    /** Varargs and synchronized on purpose, to show both flags. */
    public static synchronized long total(Item... items) {
        long sum = 0;
        for (Item item : items) {
            sum += item.priceInCents();
        }
        return sum;
    }
}
