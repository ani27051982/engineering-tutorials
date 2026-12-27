package integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.tutorials.springmvc7.database.Database;
import com.tutorials.springmvc7.database.StorageProfiles;
import com.tutorials.springmvc7.versioning.ApiVersions;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import support.CatalogServer;

/**
 * Many clients create a book with the same ISBN at the same moment. Whatever stores the books, one
 * of them gets 201 and all others the 400 "Invalid book" problem, never a 500.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ConcurrentCreateIntegrationTest {

    private static final int CLIENTS = 8;

    /** Several rounds, because one round may be lucky with its timing. */
    private static final int ROUNDS = 6;

    @Test
    void oneServerWithTheInMemoryStoreCreatesEachIsbnOnce() throws Exception {
        try (CatalogServer server = CatalogServer.start(StorageProfiles.MEMORY, Database.H2)) {
            assertEveryIsbnIsCreatedOnce(server, server);
        }
    }

    /**
     * Two servers on one database, as in production: the lock in BookService cannot see the other
     * server, so the UNIQUE constraint decides and the losers must still get the 400 problem.
     */
    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void twoServersOnOneDatabaseCreateEachIsbnOnce(String profile) throws Exception {
        try (CatalogServer first = CatalogServer.start(profile, Database.H2);
             CatalogServer second = CatalogServer.start(profile, Database.H2)) {
            assertEveryIsbnIsCreatedOnce(first, second);
        }
    }

    private static void assertEveryIsbnIsCreatedOnce(CatalogServer first, CatalogServer second) throws Exception {
        try (ExecutorService clients = Executors.newFixedThreadPool(CLIENTS)) {
            for (int round = 0; round < ROUNDS; round++) {
                String json = """
                        {"isbn":"978000000010%d","title":"T","authors":["A"],"year":2000,"genre":"fiction"}""".formatted(round);
                CyclicBarrier together = new CyclicBarrier(CLIENTS);
                List<Future<String>> calls = new ArrayList<>();
                for (int i = 0; i < CLIENTS; i++) {
                    CatalogServer server = i % 2 == 0 ? first : second;
                    calls.add(clients.submit(() -> {
                        together.await();
                        return create(server, json);
                    }));
                }
                List<String> answers = new ArrayList<>();
                for (Future<String> call : calls) {
                    answers.add(call.get());
                }
                assertThat(answers).as("round %d", round).containsOnlyOnce("201");
                assertThat(answers).filteredOn(answer -> !answer.equals("201")).hasSize(CLIENTS - 1)
                        .allSatisfy(answer -> assertThat(answer).startsWith("400 ")
                                .contains("problems/invalid-book", "already exists"));
            }
        }
    }

    /** @return "201", or the error status followed by the body */
    private static String create(CatalogServer server, String json) {
        var result = server.client().post().uri("/api/books").header(ApiVersions.HEADER, "2.0")
                .contentType(MediaType.APPLICATION_JSON).body(json).exchange().expectBody(String.class).returnResult();
        int status = result.getStatus().value();
        return status == 201 ? "201" : status + " " + result.getResponseBody();
    }
}
