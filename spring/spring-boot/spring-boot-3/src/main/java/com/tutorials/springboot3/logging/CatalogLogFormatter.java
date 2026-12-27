package com.tutorials.springboot3.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLogFormatter;
import org.springframework.core.env.Environment;

/**
 * A custom structured-logging format: one compact JSON object per log line.
 *
 * <p>Boot 3.4 added structured logging. The built-in formats are switched on with one property,
 * e.g. {@code logging.structured.format.console=ecs} (Elastic Common Schema), {@code gelf}
 * (Graylog) or {@code logstash}. For a house format, implement {@link StructuredLogFormatter} and
 * give its class name instead: {@code logging.structured.format.console=com.tutorials.springboot3.logging.CatalogLogFormatter}.
 * Boot instantiates it and can pass the {@link Environment} to the constructor.
 *
 * <p>{@link JsonWriter} (also 3.4) is Boot's small, dependency-free JSON writer used by the built-in
 * formats; it takes care of escaping.
 *
 * @author Animesh Kumar Dubey
 */
public class CatalogLogFormatter implements StructuredLogFormatter<ILoggingEvent> {

    private final JsonWriter<ILoggingEvent> writer;

    /**
     * @param environment used to read {@code spring.application.name}
     */
    public CatalogLogFormatter(Environment environment) {
        String app = environment.getProperty("spring.application.name", "unknown");
        this.writer = JsonWriter.<ILoggingEvent>of(members -> {
            members.add("app", app);
            members.add("level", event -> event.getLevel().toString());
            members.add("logger", ILoggingEvent::getLoggerName);
            members.add("message", ILoggingEvent::getFormattedMessage);
            // Key/value pairs from the SLF4J 2 fluent API, e.g. log.atInfo().addKeyValue("bookId", 7)
            members.add("kv", ILoggingEvent::getKeyValuePairs)
                    .whenNotEmpty()
                    .as(pairs -> pairs.stream().map(kv -> kv.key + "=" + kv.value).toList());
            // A formatter replaces the whole pattern, stack trace included: leave it out and it is lost.
            members.add("exception", ILoggingEvent::getThrowableProxy)
                    .whenNotNull()
                    .as(ThrowableProxyUtil::asString);
        }).withNewLineAtEnd();
    }

    /**
     * @param event the logback event
     * @return one JSON line
     */
    @Override
    public String format(ILoggingEvent event) {
        return writer.writeToString(event);
    }
}
