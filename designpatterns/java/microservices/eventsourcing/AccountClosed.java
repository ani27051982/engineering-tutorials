package microservices.eventsourcing;

/** No more commands are accepted. */
public record AccountClosed() implements AccountEvent {
}
