package support;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.hibernate5.support.Db;

/**
 * Test-side helpers for choosing the database.
 *
 * @author Animesh Kumar Dubey
 */
public final class Databases {

    private Databases() {
    }

    /** Skips the calling test unless DB / -Ddb names a real database. */
    public static void assumeRealDatabase() {
        assumeTrue(Db.current() != Db.H2, "set DB=postgresql|mysql|oracle|sqlserver to run the database tests");
    }

    /** Skips the calling test unless it runs on H2 (golden files hold the H2 output). */
    public static void assumeH2() {
        assumeTrue(Db.current() == Db.H2, "golden files are recorded on H2");
    }
}
