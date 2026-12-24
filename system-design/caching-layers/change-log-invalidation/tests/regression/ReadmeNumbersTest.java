package regression;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.changelog.sim.LoadTestMain;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The tables in the README are built here again from the golden files and must be in the README
 * word for word. So a change of the numbers cannot leave an old README behind.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ReadmeNumbersTest {

    private static String readme;

    @BeforeAll
    static void read() throws IOException {
        readme = Files.readString(Path.of("README.md"));
    }

    private static void contains(String format, Object... values) {
        String text = String.format(Locale.ROOT, format, values);
        assertTrue(readme.contains(text), "not in the README: " + text);
    }

    @Test
    void theLoadTestTable() {
        String table = LoadTestMain.table(GoldenScenarios.SIMULATION);
        contains("%s", table.substring(table.indexOf("  the invalidator runs")).stripTrailing());
    }

    @Test
    void theCrashTable() throws IOException {
        JsonNode app = GoldenFilesTest.golden("crash_at_every_step").at("/appServerDies/deleteFromTheApp");
        String[] steps = {"the request arrived | no", "the commit | yes", "the first delete | yes",
            "the second delete | yes", "the third delete | yes", "all, before the answer | yes"};
        for (int i = 0; i < steps.length; i++) {
            int stale = app.get(i).get("staleKeys").size();
            contains("| %s | %s | 0 |", steps[i], stale == 0 ? "0" : "**" + stale + "**");
        }
        JsonNode invalidator = GoldenFilesTest.golden("crash_at_every_step").get("invalidatorDies");
        int most = 0;
        for (JsonNode run : invalidator.get("runs")) {
            most = Math.max(most, run.get("deletesApplied").asInt());
        }
        contains("two writes that need %d deletes. There are %d positions", invalidator.get("deletesNeeded").asInt(),
                invalidator.get("runs").size() - 1);
        contains("The replay costs up to %d deletes instead of %d.", most, invalidator.get("deletesNeeded").asInt());
    }

    @Test
    void theBatchingTable() throws IOException {
        JsonNode golden = GoldenFilesTest.golden("batching");
        for (int rate : new int[] {1_000, 10_000}) {
            for (JsonNode r : golden.get("writesPerSecond" + rate)) {
                contains("| %,d | %d | %d ms | %,d | %,d | %s | %s ms | %s ms |", rate, r.get("batchSize").asInt(),
                        r.get("flushDelayMs").asInt(), r.get("deletesSent").asInt(), r.get("packets").asInt(),
                        r.get("deletesPerPacket").asText(), r.get("meanDelayMs").asText(),
                        r.get("longestDelayMs").asText());
            }
            JsonNode rows = golden.get("writesPerSecond" + rate);
            long saved = Math.round(100 - 100.0 * rows.get(2).get("packets").asInt() / rows.get(0).get("packets").asInt());
            contains(rate == 1_000 ? "saves %d%% of the packets at 1,000 writes/s" : "and %d%% at 10,000", saved);
        }
    }

    @Test
    void theDowntimeTables() throws IOException {
        JsonNode golden = GoldenFilesTest.golden("downtime_and_replay");
        JsonNode down = golden.get("fiveSecondsDown");
        for (JsonNode t : down.get("timeline")) {
            contains("| %d s | %,d | %,d |", t.get("downForMs").asInt() / 1_000, t.get("logRecordsWaiting").asInt(),
                    t.get("staleKeys").asInt());
        }
        contains("caught up after %d ms with %d stale keys. The %,d records ask for %,d deletes; %,d are sent, in %d "
                        + "packets", down.get("caughtUpAfterMs").asInt(), down.get("staleKeysAfterCatchUp").asInt(),
                down.get("recordsReplayed").asInt(), down.get("keysToDelete").asInt(),
                down.get("deletesSent").asInt(), down.get("packets").asInt());
        contains("Measured: %d ms", down.get("caughtUpAfterMs").asInt());
        JsonNode after = golden.at("/positionSaved/afterTheAcknowledgement");
        JsonNode before = golden.at("/positionSaved/beforeTheDeletesAreSent");
        contains("| after the acknowledgement | %d of %d | %d | %d |", after.get("runsThatLeaveStaleKeys").asInt(),
                after.get("crashPositions").asInt(), after.get("mostStaleKeysInOneRun").asInt(),
                after.get("deletesRepeatedOverAllRuns").asInt());
        contains("| before the deletes are sent | **%d of %d** | **%d** | %d |",
                before.get("runsThatLeaveStaleKeys").asInt(), before.get("crashPositions").asInt(),
                before.get("mostStaleKeysInOneRun").asInt(), before.get("deletesRepeatedOverAllRuns").asInt());
        JsonNode cut = golden.get("logRemovedDuringTheDowntime");
        contains("%d of %d cached keys are stale. All %d nodes are flushed, and %d stale keys remain.",
                cut.get("staleKeysBefore").asInt(), cut.get("cachedKeysBefore").asInt(),
                cut.get("nodesFlushed").asInt(), cut.get("staleKeysAfter").asInt());
    }

    @Test
    void theNodeTable() throws IOException {
        JsonNode golden = GoldenFilesTest.golden("node_down");
        String[][] rows = {{"hintsFit", "hints fit: 4 packets"},
            {"boundPassedThenFlush", "too many hints: flush the node"},
            {"boundPassedThenTtl", "too many hints: wait for the TTL"},
            {"hintsFitButNoGate", "hints fit, but no gate"}};
        for (String[] row : rows) {
            JsonNode r = golden.get(row[0]);
            int stale = r.get("staleKeysAfter").asInt();
            contains("| %s | %s | %d | %s | %d |", row[1],
                    r.get("firstReadIsStale").asBoolean() ? "**old value from the cache**" : "from the database",
                    r.get("entriesLeft").asInt(), stale == 0 ? "0" : "**" + stale + "**",
                    r.get("databaseReadsToRefillTheNode").asInt());
        }
        JsonNode first = golden.get("hintsFit");
        assertTrue(first.get("packetsToCatchUp").asInt() == 4);
        contains("holds %d entries when it is cut off. 600 random items change, and %d of its keys",
                first.get("entriesOnTheNode").asInt(), first.get("keysMissed").asInt());
    }

    @Test
    void theOutOfOrderTable() throws IOException {
        JsonNode golden = GoldenFilesTest.golden("out_of_order");
        contains("next read gets `%s` | accepted, next read gets **`%s` from the cache**",
                golden.at("/slowFill/versions/nextRead").asText(), golden.at("/slowFill/noVersions/nextRead").asText());
        contains("the cache holds **`%s`**", golden.at("/twoLogPartitions/noVersions/cached").asText());
        contains("the entry stays, %d extra database reads | the fresh entry is removed, %d extra database read |",
                golden.at("/repeatedDelete/versions/extraDatabaseReads").asInt(),
                golden.at("/repeatedDelete/noVersions/extraDatabaseReads").asInt());
        assertTrue(!golden.at("/fillAfterTheTombstoneIsGone/accepted").asBoolean());
    }
}
