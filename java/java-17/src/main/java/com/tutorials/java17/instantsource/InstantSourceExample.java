package com.tutorials.java17.instantsource;

import java.io.PrintStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;

/**
 * {@link InstantSource} (STANDARD API, new in Java 17).
 *
 * <p>Code that needs "now" should not call {@code Instant.now()} directly, or tests cannot control
 * time. The usual fix was to inject a {@link Clock}, but a Clock also carries a time zone that most
 * such code never uses. Java 17 extracts the time-only part into the interface
 * {@code InstantSource} ({@code instant()}, {@code millis()}), which {@code Clock} now implements:
 * <ul>
 *   <li>{@code InstantSource.system()}: the real clock;</li>
 *   <li>{@code InstantSource.fixed(instant)}: always the same instant (tests);</li>
 *   <li>{@code InstantSource.offset(source, duration)} / {@code tick(source, duration)}: shifted or
 *       truncated sources;</li>
 *   <li>{@code source.withZone(zone)}: turn it into a Clock when a zone is needed after all.</li>
 * </ul>
 * Because it has one abstract method, a lambda {@code () -> someInstant} is an InstantSource too.
 *
 * @author Animesh Kumar Dubey
 */
public final class InstantSourceExample {

    private InstantSourceExample() {
    }

    /** A session that expires; depends only on an InstantSource, so it is trivial to test. */
    public static final class Session {
        private final InstantSource time;
        private final Instant expiresAt;

        /**
         * Starts a session that lasts {@code ttl}.
         *
         * @param time where "now" comes from
         * @param ttl  time to live
         */
        public Session(InstantSource time, Duration ttl) {
            this.time = time;
            this.expiresAt = time.instant().plus(ttl);
        }

        /**
         * Whether the session is still valid now.
         *
         * @return true before the expiry instant
         */
        public boolean isActive() {
            return time.instant().isBefore(expiresAt);
        }

        /**
         * Time left, never negative.
         *
         * @return remaining duration
         */
        public Duration remaining() {
            Duration left = Duration.between(time.instant(), expiresAt);
            return left.isNegative() ? Duration.ZERO : left;
        }
    }

    /** A manually advanced source for tests, written as a tiny class implementing the interface. */
    public static final class ManualTime implements InstantSource {
        private Instant now;

        /**
         * Starts at a given instant.
         *
         * @param start initial instant
         */
        public ManualTime(Instant start) {
            this.now = start;
        }

        /**
         * Moves time forward.
         *
         * @param step how far
         */
        public void advance(Duration step) {
            now = now.plus(step);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /**
     * Prints a deterministic walkthrough (only fixed and manual sources are printed).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== InstantSource (Java 17) ==");
        Instant start = Instant.parse("2021-09-14T10:00:00Z"); // the day Java 17 was released
        InstantSource fixed = InstantSource.fixed(start);
        out.println("fixed.instant()           = " + fixed.instant());
        out.println("fixed.millis()            = " + fixed.millis());
        out.println("offset(+90s).instant()    = " + InstantSource.offset(fixed, Duration.ofSeconds(90)).instant());
        InstantSource odd = InstantSource.fixed(Instant.parse("2021-09-14T10:07:42.123Z"));
        out.println("tick(odd, 5 min).instant()= " + InstantSource.tick(odd, Duration.ofMinutes(5)).instant());
        Clock clock = fixed.withZone(ZoneOffset.ofHours(2));
        out.println("withZone(+02:00) -> Clock = " + clock.getZone() + ", local time " + clock.instant().atZone(clock.getZone()).toLocalTime());
        out.println("Clock is an InstantSource = " + (clock instanceof InstantSource));

        ManualTime time = new ManualTime(start);
        Session session = new Session(time, Duration.ofMinutes(30));
        out.println("session active at start   = " + session.isActive() + ", remaining " + session.remaining());
        time.advance(Duration.ofMinutes(29));
        out.println("after 29 min              = " + session.isActive() + ", remaining " + session.remaining());
        time.advance(Duration.ofMinutes(2));
        out.println("after 31 min              = " + session.isActive() + ", remaining " + session.remaining());
        InstantSource lambda = () -> start; // one abstract method: a lambda works
        out.println("lambda source             = " + lambda.instant());
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
