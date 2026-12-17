package com.tutorials.eventsourcing.command;

import com.tutorials.eventsourcing.store.StoredEvent;
import java.util.List;

/**
 * What a successful command produced.
 *
 * @param accountId  the account
 * @param newVersion the stream version after the command (an ETag for clients)
 * @param events     the events appended
 * @param attempts   1 if it succeeded first time, more if it was retried after conflicts
 *
 * @author Animesh Kumar Dubey
 */
public record CommandResult(String accountId, long newVersion, List<StoredEvent> events, int attempts) {
}
