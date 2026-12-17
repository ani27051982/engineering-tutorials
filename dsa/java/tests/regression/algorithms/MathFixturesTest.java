package regression.algorithms;

import algorithms.math.fastpower.FastPower;
import algorithms.math.gcdlcm.GcdLcm;
import algorithms.math.modularinverse.ModularInverse;
import algorithms.math.sieve.Sieve;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static regression.algorithms.MoreFixtureSupport.expect;

/**
 * Replays {@code algorithms/math.json}: gcd/lcm, sieve, fast power, modular
 * inverse.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MathFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/math.json");

    @TestFactory
    Stream<DynamicTest> gcdLcm() {
        return Fixtures.each(DOC.get("gcd_lcm")).map(c -> DynamicTest.dynamicTest("gcd_lcm(" + c.get("a") + ", " + c.get("b") + ")", () -> {
            long a = c.get("a").asLong();
            long b = c.get("b").asLong();
            assertEquals(c.get("gcd").asLong(), GcdLcm.gcd(a, b), "gcd");
            assertEquals(c.get("lcm").asLong(), GcdLcm.lcm(a, b), "lcm");
        }));
    }

    @TestFactory
    Stream<DynamicTest> sieve() {
        return Fixtures.each(DOC.get("sieve")).map(c -> DynamicTest.dynamicTest("sieve(" + c.get("n") + ")", () ->
                Fixtures.assertJsonEquals(c.get("expected"), Sieve.sieve(c.get("n").asInt()), "sieve")));
    }

    @TestFactory
    Stream<DynamicTest> fastPower() {
        return Fixtures.each(DOC.get("fast_power")).map(c -> DynamicTest.dynamicTest(
                "fast_power(" + c.get("base") + ", " + c.get("exp") + ", " + c.get("mod") + ")", () ->
                        expect(c.get("expected"), () -> FastPower.fastPower(c.get("base").asLong(), c.get("exp").asLong(), c.get("mod").asLong()), "fast_power")));
    }

    @TestFactory
    Stream<DynamicTest> modInverse() {
        return Fixtures.each(DOC.get("mod_inverse")).map(c -> DynamicTest.dynamicTest("mod_inverse(" + c.get("a") + ", " + c.get("m") + ")", () ->
                expect(c.get("expected"), () -> ModularInverse.modInverse(c.get("a").asLong(), c.get("m").asLong()), "mod_inverse")));
    }
}
