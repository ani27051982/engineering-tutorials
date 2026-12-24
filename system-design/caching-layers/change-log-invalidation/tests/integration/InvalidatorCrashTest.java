package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The failure test of this lesson. The invalidator is killed at every position there is in a
 * batch of changes: after each log record, before each packet, after each single delete of a
 * packet, after each acknowledgement, after the save. A new one starts from the saved position.
 * Then every key is compared with the database, over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class InvalidatorCrashTest {

    private static final int ITEMS = 12;

    @Test
    void afterACrashAtAnyPositionAndAReplayNoKeyIsStale() throws Exception {
        try (TestServer s = new TestServer()) {
            for (int i = 0; i < ITEMS; i++) {
                s.put("p" + i, "start", "c" + i % 3, "");
            }
            int position = 0;
            boolean died = true;
            while (died) {
                position++;
                String value = "round-" + position;
                readEverything(s);
                assertEquals(ITEMS + 3, s.get("/check").json().get("cachedKeys").asInt(), "all keys are cached");
                s.call("POST", "/admin/invalidator/start", "{\"crashAtStep\":" + position + "}");
                for (int i = 0; i < ITEMS; i++) {
                    // Items change their list in every round, so three keys can be old per write.
                    s.put("p" + i, value, "c" + (i + position) % 3, "?delete=log");
                }
                died = !s.post("/admin/drain").json().get("settled").asBoolean();
                if (died) {
                    assertFalse(s.get("/stats").json().at("/invalidator/running").asBoolean());
                    s.post("/admin/invalidator/start");
                    assertTrue(s.post("/admin/drain").json().get("settled").asBoolean());
                }
                assertEquals("[]", s.get("/check").json().get("staleKeys").toString(), "position " + position);
                for (int i = 0; i < ITEMS; i++) {
                    assertEquals(value, s.get("/items/p" + i).json().get("value").asText(), "position " + position);
                }
                for (int c = 0; c < 3; c++) {
                    assertEquals(list(c, position, value),
                            s.get("/categories/c" + c).json().get("value").asText(), "position " + position);
                }
            }
            assertTrue(position > 35, "it must have died after every record, delete and packet: " + position);
        }
    }

    private static void readEverything(TestServer s) throws Exception {
        for (int i = 0; i < ITEMS; i++) {
            s.get("/items/p" + i);
        }
        for (int c = 0; c < 3; c++) {
            s.get("/categories/c" + c);
        }
    }

    /** What the database must hold: worked out here, without asking the service. */
    private static String list(int category, int position, String value) {
        return IntStream.range(0, ITEMS).filter(i -> (i + position) % 3 == category).mapToObj(i -> "p" + i).sorted()
                .map(id -> id + "=" + value).collect(Collectors.joining(","));
    }
}
