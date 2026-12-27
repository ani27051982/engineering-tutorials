package integration;

import com.tutorials.springmvc5.database.Database;
import com.tutorials.springmvc5.database.StorageProfiles;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import support.EmbeddedTomcat;
import support.Http;
import support.ProfiledServer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Many clients create a book with the same ISBN at the same moment. Whatever stores the books, one
 * of them gets 201 and all others a clean 409 with the usual error body.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ConcurrentCreateIntegrationTest {

    private static final int CLIENTS = 8;

    /** Several rounds, because one round may be lucky with its timing. */
    private static final String[] ISBNS = {"9780132350884", "9780201633610", "9780134757599",
        "9780140444308", "9780321336781", "9781617294945"};

    private final Http http = new Http();

    @Test
    void oneServerWithTheInMemoryStoreCreatesEachIsbnOnce() throws Exception {
        try (EmbeddedTomcat server = ProfiledServer.start(StorageProfiles.MEMORY, Database.H2)) {
            assertEveryIsbnIsCreatedOnce(server, server);
        }
    }

    /**
     * Two servers on one database, as in production: the lock in BookService cannot see the other
     * server, so the UNIQUE constraint decides and the losers' error must still be a 409.
     */
    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void twoServersOnOneDatabaseCreateEachIsbnOnce(String profile) throws Exception {
        try (EmbeddedTomcat first = ProfiledServer.start(profile, Database.H2);
             EmbeddedTomcat second = ProfiledServer.start(profile, Database.H2)) {
            assertEveryIsbnIsCreatedOnce(first, second);
        }
    }

    private void assertEveryIsbnIsCreatedOnce(EmbeddedTomcat first, EmbeddedTomcat second) throws Exception {
        ExecutorService clients = Executors.newFixedThreadPool(CLIENTS);
        try {
            for (String isbn : ISBNS) {
                String json = "{\"title\":\"T\",\"author\":\"A\",\"isbn\":\"" + isbn + "\",\"year\":2000}";
                CyclicBarrier together = new CyclicBarrier(CLIENTS);
                List<Future<Integer>> calls = new ArrayList<>();
                for (int i = 0; i < CLIENTS; i++) {
                    String url = (i % 2 == 0 ? first : second).url("/api/books");
                    calls.add(clients.submit(() -> {
                        together.await();
                        return http.send(HttpMethod.POST, url, json).getStatusCodeValue();
                    }));
                }
                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> call : calls) {
                    statuses.add(call.get());
                }
                Collections.sort(statuses);
                assertThat(statuses).as("statuses for ISBN %s", isbn)
                        .containsExactly(201, 409, 409, 409, 409, 409, 409, 409);
            }
        } finally {
            clients.shutdownNow();
        }
    }
}
