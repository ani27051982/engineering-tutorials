package support;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Arrays;
import java.util.List;

/**
 * Which databases this run may use: the DBS environment variable (comma-separated, default all
 * six), the same switch as the Python and Node.js suites. A test for a database that is not
 * selected is SKIPPED through a JUnit assumption, never failed, so a CI job per database can run
 * {@code make test DBS=<that one>}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Dbs {

    public static final String ALL = "postgresql,mysql,oracle,sqlserver,mongodb,redis";

    private Dbs() {
    }

    public static List<String> selected(String raw) {
        return Arrays.stream((raw == null ? ALL : raw).split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** Skips the calling test unless {@code db} is in DBS. */
    public static void require(String db) {
        assumeTrue(selected(System.getenv("DBS")).contains(db), db + " not in DBS");
    }
}
