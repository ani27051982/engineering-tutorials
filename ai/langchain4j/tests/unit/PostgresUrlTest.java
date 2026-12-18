package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.langchain4j.support.PostgresUrl;

/**
 * The PGVECTOR_URL parser used by the pgvector and JDBC memory lessons.
 *
 * <p>Author: Animesh Kumar Dubey
 */
@Tag("unit")
class PostgresUrlTest {

    @Test
    void localUrlWithoutPassword() {
        PostgresUrl url = PostgresUrl.parse("postgresql://postgres@127.0.0.1:5433/ai");
        assertThat(url).isEqualTo(new PostgresUrl("127.0.0.1", 5433, "ai", "postgres", ""));
        assertThat(url.jdbcUrl()).isEqualTo("jdbc:postgresql://127.0.0.1:5433/ai");
    }

    @Test
    void ciUrlWithPassword() {
        PostgresUrl url = PostgresUrl.parse("postgresql://postgres:postgres@localhost:5432/ai");
        assertThat(url.password()).isEqualTo("postgres");
        assertThat(url.toString()).doesNotContain(":postgres@").contains("password=***");
    }

    @Test
    void defaultsAndEncodedCharacters() {
        PostgresUrl url = PostgresUrl.parse("postgres://app:p%40ss+word@db");
        assertThat(url.port()).isEqualTo(5432);
        assertThat(url.database()).isEqualTo("app");
        assertThat(url.password()).isEqualTo("p@ss+word");
    }

    @Test
    void rejectsOtherSchemes() {
        assertThatThrownBy(() -> PostgresUrl.parse("mysql://root@localhost/ai"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
