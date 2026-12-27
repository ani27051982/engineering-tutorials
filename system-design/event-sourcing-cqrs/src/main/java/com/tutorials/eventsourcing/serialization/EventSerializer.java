package com.tutorials.eventsourcing.serialization;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.domain.TransferCreditCancelled;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.domain.TransferDebited;
import com.tutorials.eventsourcing.domain.TransferRefunded;
import com.tutorials.eventsourcing.http.Json;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes events in their current schema and reads every schema that was ever written.
 *
 * <p>The history of the schemas in this lesson (each change shipped with an upcaster):
 * <table>
 *   <caption>schema versions</caption>
 *   <tr><th>type</th><th>v1</th><th>v2</th><th>v3 (current)</th></tr>
 *   <tr><td>AccountOpened</td><td>{@code {"id","name"}}</td><td>{@code {"accountId","owner"}}</td><td></td></tr>
 *   <tr><td>MoneyDeposited</td><td>{@code {"account","amount":"12.50"}} (euros as text)</td>
 *       <td>{@code {"account","amountCents":1250}}</td><td>{@code {"accountId","amountCents"}}</td></tr>
 * </table>
 * The other event types are still at version 1.
 *
 * <p>Rules that keep old events readable forever:
 * <ul>
 *   <li>never change the meaning of a stored field; add a new field or a new version;</li>
 *   <li>convert money with {@link BigDecimal}: {@code (long) (Double.parseDouble("0.29") * 100)}
 *       is 28, not 29 (see {@code bugUpcasterParsedEurosAsDoubleAndLostACent});</li>
 *   <li>a reader that meets a version newer than it knows must fail loudly, not guess:
 *       during a rolling deploy, upgrade every reader before the first writer;</li>
 *   <li>keep the old events in tests ({@code SchemaEvolutionTest} replays a v1 stream).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class EventSerializer {

    private static final Map<String, Integer> CURRENT = Map.of(
            "AccountOpened", 2,
            "MoneyDeposited", 3,
            "MoneyWithdrawn", 1,
            "TransferDebited", 1,
            "TransferCredited", 1,
            "TransferCreditCancelled", 1,
            "TransferRefunded", 1);

    private final Map<String, Upcaster> upcasters = new HashMap<>();
    private long upcastsApplied;

    /**
     * @param upcasters every upcaster, at most one per type and version
     */
    public EventSerializer(List<Upcaster> upcasters) {
        for (Upcaster u : upcasters) {
            if (this.upcasters.put(u.type() + "@" + u.fromVersion(), u) != null) {
                throw new IllegalArgumentException("two upcasters for " + u.type() + " v" + u.fromVersion());
            }
        }
    }

    /** @return a serializer with every upcaster this lesson's schema history needs */
    public static EventSerializer standard() {
        return new EventSerializer(List.of(
                upcaster("AccountOpened", 1, p -> fields("accountId", p.get("id"), "owner", p.get("name"))),
                upcaster("MoneyDeposited", 1, p -> fields("account", p.get("account"),
                        "amountCents", eurosToCents((String) p.get("amount")))),
                upcaster("MoneyDeposited", 2, p -> fields("accountId", p.get("account"),
                        "amountCents", p.get("amountCents")))));
    }

    /**
     * Converts a decimal euro amount written as text, such as {@code "12.50"}, to cents
     * exactly.
     *
     * @param euros the amount
     * @return the amount in cents
     * @throws ArithmeticException if it has more than two decimals
     */
    public static long eurosToCents(String euros) {
        return new BigDecimal(euros).movePointRight(2).longValueExact();
    }

    /** @return the current schema version of each event type */
    public static Map<String, Integer> currentVersions() {
        return CURRENT;
    }

    /**
     * @param event a domain event
     * @return its stored form in the current schema
     */
    public SerializedEvent serialize(AccountEvent event) {
        Map<String, Object> m = switch (event) {
            case AccountOpened e -> fields("accountId", e.accountId(), "owner", e.owner());
            case MoneyDeposited e -> fields("accountId", e.accountId(), "amountCents", e.amountCents());
            case MoneyWithdrawn e -> fields("accountId", e.accountId(), "amountCents", e.amountCents());
            case TransferDebited e -> fields("accountId", e.accountId(), "transferId", e.transferId(),
                    "toAccountId", e.toAccountId(), "amountCents", e.amountCents());
            case TransferCredited e -> fields("accountId", e.accountId(), "transferId", e.transferId(),
                    "fromAccountId", e.fromAccountId(), "amountCents", e.amountCents());
            case TransferCreditCancelled e -> fields("accountId", e.accountId(), "transferId", e.transferId(),
                    "reason", e.reason());
            case TransferRefunded e -> fields("accountId", e.accountId(), "transferId", e.transferId(),
                    "amountCents", e.amountCents());
        };
        return new SerializedEvent(event.type(), CURRENT.get(event.type()), Json.write(m));
    }

    /**
     * Reads a stored event of any known schema version.
     *
     * @param stored the stored form
     * @return the domain event in today's shape
     * @throws IllegalStateException if the type is unknown, the version is newer than this
     *                               code knows or an upcaster is missing
     */
    public AccountEvent deserialize(SerializedEvent stored) {
        Map<String, Object> p = upcastToCurrent(stored);
        String id = (String) p.get("accountId");
        return switch (stored.type()) {
            case "AccountOpened" -> new AccountOpened(id, (String) p.get("owner"));
            case "MoneyDeposited" -> new MoneyDeposited(id, (Long) p.get("amountCents"));
            case "MoneyWithdrawn" -> new MoneyWithdrawn(id, (Long) p.get("amountCents"));
            case "TransferDebited" -> new TransferDebited(id, (String) p.get("transferId"),
                    (String) p.get("toAccountId"), (Long) p.get("amountCents"));
            case "TransferCredited" -> new TransferCredited(id, (String) p.get("transferId"),
                    (String) p.get("fromAccountId"), (Long) p.get("amountCents"));
            case "TransferCreditCancelled" -> new TransferCreditCancelled(id, (String) p.get("transferId"),
                    (String) p.get("reason"));
            case "TransferRefunded" -> new TransferRefunded(id, (String) p.get("transferId"),
                    (Long) p.get("amountCents"));
            default -> throw new IllegalStateException("unknown event type " + stored.type());
        };
    }

    /**
     * Applies the upcaster chain without building the domain event (useful to show what
     * each step did).
     *
     * @param stored the stored form
     * @return the payload in the current schema
     */
    public Map<String, Object> upcastToCurrent(SerializedEvent stored) {
        Integer current = CURRENT.get(stored.type());
        if (current == null) {
            throw new IllegalStateException("unknown event type " + stored.type());
        }
        if (stored.schemaVersion() > current) {
            throw new IllegalStateException(stored.type() + " v" + stored.schemaVersion()
                    + " was written by newer code (this reader knows up to v" + current + ")");
        }
        Map<String, Object> payload = Json.parseObject(stored.json());
        for (int v = stored.schemaVersion(); v < current; v++) {
            Upcaster u = upcasters.get(stored.type() + "@" + v);
            if (u == null) {
                throw new IllegalStateException("no upcaster for " + stored.type() + " v" + v);
            }
            payload = u.upcast(payload);
            synchronized (this) {
                upcastsApplied++;
            }
        }
        return payload;
    }

    /** @return how many single-version upcast steps ran (a metric worth watching) */
    public synchronized long upcastsApplied() {
        return upcastsApplied;
    }

    private static Upcaster upcaster(String type, int from, java.util.function.UnaryOperator<Map<String, Object>> f) {
        return new Upcaster() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public int fromVersion() {
                return from;
            }

            @Override
            public Map<String, Object> upcast(Map<String, Object> payload) {
                return f.apply(payload);
            }
        };
    }

    private static Map<String, Object> fields(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] == null) {
                throw new IllegalStateException("field " + kv[i] + " is missing");
            }
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
