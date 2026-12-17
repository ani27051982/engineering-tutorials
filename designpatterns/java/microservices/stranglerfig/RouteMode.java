package microservices.stranglerfig;

/**
 * How a routed prefix is served.
 *
 * @author Animesh Kumar Dubey
 */
public enum RouteMode {
    /** Legacy answers; GETs are also sent to the modern service and compared. */
    SHADOW,
    /** The modern service answers. */
    MIGRATED;

    /**
     * The lower-case name used in {@link StranglerRouter#routes()} and the fixtures.
     *
     * @return {@code "shadow"} or {@code "migrated"}
     */
    public String label() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
