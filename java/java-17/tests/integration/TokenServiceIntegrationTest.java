package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.instantsource.InstantSourceExample.ManualTime;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a small session-token service built from five Java 17 features at once.
 * <ul>
 *   <li>{@code RandomGenerator} (JEP 356) creates the token bytes; injected, so tests use a seed;</li>
 *   <li>{@code HexFormat} turns the bytes into the token text and parses it back;</li>
 *   <li>{@code InstantSource} is the only notion of "now", so expiry is tested without sleeping;</li>
 *   <li>a sealed interface of records describes every possible lookup result, and a pattern
 *       {@code switch} (PREVIEW in 17, JEP 406) handles them exhaustively;</li>
 *   <li>the store is saved with Java serialization and loaded back through an allow-list
 *       deserialization filter (JEP 415), so a tampered file cannot smuggle in other classes.</li>
 * </ul>
 * In production the generator would be a {@code SecureRandom} (which also implements
 * {@code RandomGenerator}); the design is the same.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class TokenServiceIntegrationTest {

    private static final Instant START = Instant.parse("2021-09-14T10:00:00Z");

    /** Every outcome of a lookup; sealed, so the switch in {@link #message} needs no default. */
    sealed interface Lookup permits Valid, Expired, Unknown { }

    /** The token is known and still valid. */
    record Valid(String user, Duration remaining) implements Lookup { }

    /** The token is known but its time is up. */
    record Expired(String user) implements Lookup { }

    /** The token text is well-formed hex but not in the store (or not hex at all). */
    record Unknown(String token) implements Lookup { }

    /** One stored session: a record is serializable once it implements Serializable. */
    record StoredSession(String user, long expiresAtMillis) implements Serializable { }

    /** The service under test. */
    static final class TokenService {
        private final RandomGenerator random;
        private final InstantSource time;
        private final Duration ttl;
        private HashMap<String, StoredSession> sessions = new HashMap<>();

        TokenService(RandomGenerator random, InstantSource time, Duration ttl) {
            this.random = random;
            this.time = time;
            this.ttl = ttl;
        }

        /** Issues a 16-byte random token, shown as 32 lower-case hex digits. */
        String issue(String user) {
            byte[] bytes = new byte[16];
            random.nextBytes(bytes); // nextBytes is a default method of RandomGenerator
            String token = HexFormat.of().formatHex(bytes);
            sessions.put(token, new StoredSession(user, time.instant().plus(ttl).toEpochMilli()));
            return token;
        }

        /** Looks a token up and classifies the result. */
        Lookup lookup(String token) {
            // Normalise through HexFormat: upper-case input is accepted, junk is Unknown.
            String key;
            try {
                key = HexFormat.of().formatHex(HexFormat.of().parseHex(token));
            } catch (IllegalArgumentException e) {
                return new Unknown(token);
            }
            StoredSession session = sessions.get(key);
            if (session == null) {
                return new Unknown(token);
            }
            Duration left = Duration.between(time.instant(), Instant.ofEpochMilli(session.expiresAtMillis()));
            return left.isNegative() || left.isZero() ? new Expired(session.user()) : new Valid(session.user(), left);
        }

        /** Saves the store as bytes (Java serialization of a HashMap of records). */
        byte[] save() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(sessions);
            }
            return bytes.toByteArray();
        }

        /**
         * Loads a store, letting only HashMap, our record and HashMap's internal Map.Entry[] check
         * through. Strings need no entry: they have no class descriptor, so no class check is made.
         */
        @SuppressWarnings("unchecked")
        void load(byte[] data) throws IOException, ClassNotFoundException {
            ObjectInputFilter allowList = ObjectInputFilter.allowFilter(
                    // HashMap.readObject asks the filter about a Map.Entry[] of the table size before
                    // allocating it (a guard against huge-array attacks), so that type must be allowed.
                    type -> type == HashMap.class || type == Map.Entry[].class || type == StoredSession.class,
                    ObjectInputFilter.Status.REJECTED);
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
                in.setObjectInputFilter(ObjectInputFilter.rejectUndecidedClass(allowList));
                sessions = (HashMap<String, StoredSession>) in.readObject();
            }
        }
    }

    /** What the web layer would show; the switch covers every Lookup without a default. */
    static String message(Lookup lookup) {
        return switch (lookup) {
            case Valid v && v.remaining().toMinutes() < 5 -> "welcome " + v.user() + " (expires soon)";
            case Valid v -> "welcome " + v.user();
            case Expired e -> "session of " + e.user() + " expired";
            case Unknown u -> "unknown token";
        };
    }

    private static TokenService newService(ManualTime time) {
        return new TokenService(RandomGeneratorFactory.of("L64X128MixRandom").create(2021), time, Duration.ofMinutes(30));
    }

    /** Full life cycle: issue, use, near expiry, expiry. */
    @Test
    void tokenLifeCycle() {
        ManualTime time = new ManualTime(START);
        TokenService service = newService(time);
        String token = service.issue("ana");
        assertEquals(32, token.length());
        assertEquals("welcome ana", message(service.lookup(token)));
        time.advance(Duration.ofMinutes(26));
        assertEquals("welcome ana (expires soon)", message(service.lookup(token)));
        time.advance(Duration.ofMinutes(4));
        assertEquals("session of ana expired", message(service.lookup(token)));
    }

    /** Upper-case tokens are the same token; malformed text is simply unknown. */
    @Test
    void lookupNormalisesAndRejectsJunk() {
        ManualTime time = new ManualTime(START);
        TokenService service = newService(time);
        String token = service.issue("ben");
        assertEquals(new Valid("ben", Duration.ofMinutes(30)), service.lookup(token.toUpperCase()));
        assertEquals("unknown token", message(service.lookup("not-hex")));
        assertEquals("unknown token", message(service.lookup("abc")));          // odd length
        assertEquals("unknown token", message(service.lookup("00".repeat(16)))); // well-formed, not issued
    }

    /** A seeded generator makes tokens reproducible in tests, yet each token is different. */
    @Test
    void tokensAreReproducibleWithASeedAndUnique() {
        TokenService first = newService(new ManualTime(START));
        TokenService second = newService(new ManualTime(START));
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            String a = first.issue("u" + i);
            assertEquals(a, second.issue("u" + i));
            assertTrue(seen.add(a), "duplicate token " + a);
        }
        TokenService otherSeed = new TokenService(RandomGeneratorFactory.of("L64X128MixRandom").create(7),
                new ManualTime(START), Duration.ofMinutes(30));
        assertNotEquals(newService(new ManualTime(START)).issue("x"), otherSeed.issue("x"));
    }

    /** The store survives a save/load round trip through the filtered stream. */
    @Test
    void storeSurvivesSerializationRoundTrip() throws Exception {
        ManualTime time = new ManualTime(START);
        TokenService service = newService(time);
        String token = service.issue("cleo");
        byte[] saved = service.save();

        TokenService restarted = newService(time);
        restarted.load(saved);
        time.advance(Duration.ofMinutes(10));
        assertEquals(new Valid("cleo", Duration.ofMinutes(20)), restarted.lookup(token));
    }

    /** A tampered file holding another class (here a Date) is refused by the filter. */
    @Test
    void tamperedStoreIsRejectedByTheFilter() throws Exception {
        Map<String, Object> evil = new HashMap<>();
        evil.put("token", new Date(0));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(evil);
        }
        TokenService service = newService(new ManualTime(START));
        assertThrows(InvalidClassException.class, () -> service.load(bytes.toByteArray()));
    }
}
