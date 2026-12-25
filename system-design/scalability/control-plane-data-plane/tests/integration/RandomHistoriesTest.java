package integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import shared.History;

/**
 * The property test: many random histories with crashes at every step.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RandomHistoriesTest {

    @TempDir
    private Path dir;

    @Test
    void serversOnlyServeCompleteVersionsNeverGoBackAndCatchUpInTwoRounds() throws Exception {
        int crashes = 0;
        for (int seed = 0; seed < 200; seed++) {
            try {
                crashes += new History(seed, Files.createDirectory(dir.resolve("h-" + seed)), true, Set.of()).play();
            } catch (AssertionError e) {
                throw new AssertionError("history " + seed + ": " + e.getMessage(), e);
            }
        }
        assertTrue(crashes > 300, "the histories must have crashes in them, not only " + crashes);
    }
}
