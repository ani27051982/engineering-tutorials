package unit;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import com.tutorials.springboot3.logging.CatalogLogFormatter;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;
import org.springframework.mock.env.MockEnvironment;

/**
 * Unit tests of the custom structured-log formatter: build a Logback event by hand and check the JSON.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogLogFormatterTest {

    private final CatalogLogFormatter formatter =
            new CatalogLogFormatter(new MockEnvironment().withProperty("spring.application.name", "catalog"));

    private static LoggingEvent event(String message) {
        LoggerContext context = new LoggerContext();
        LoggingEvent event = new LoggingEvent();
        event.setLoggerName("com.example.Books");
        event.setLevel(Level.WARN);
        event.setMessage(message);
        event.setLoggerContext(context);
        return event;
    }

    @Test
    void writesOneJsonObjectPerLine() {
        assertThat(formatter.format(event("Low stock")))
                .isEqualTo("{\"app\":\"catalog\",\"level\":\"WARN\",\"logger\":\"com.example.Books\",\"message\":\"Low stock\"}\n");
    }

    @Test
    void escapesQuotesAndAddsKeyValuePairs() {
        LoggingEvent event = event("Book \"Dune\" lent");
        event.setKeyValuePairs(List.of(new KeyValuePair("bookId", 7)));

        assertThat(formatter.format(event))
                .contains("\"message\":\"Book \\\"Dune\\\" lent\"")
                .contains("\"kv\":[\"bookId=7\"]");
    }

    @Test
    void aLoggedExceptionIsNotLost() {
        LoggingEvent event = event("No usable answer");
        event.setThrowableProxy(new ThrowableProxy(new IllegalStateException("outer", new IOException("connection reset"))));

        assertThat(formatter.format(event))
                .contains("\"exception\":\"java.lang.IllegalStateException: outer")
                .contains("Caused by: java.io.IOException: connection reset")
                .containsOnlyOnce("\n"); // still one line: the line breaks of the trace are escaped
    }
}
