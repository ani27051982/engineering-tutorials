package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java18.inetaddressresolver.ResolverExample;
import com.tutorials.java18.inetaddressresolver.TutorialResolverProvider;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolver.LookupPolicy;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TutorialResolverProvider} (JEP 418): forward and reverse look-ups,
 * delegation to the fallback resolver and the look-up policy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TutorialResolverProviderTest {

    private final InetAddressResolver resolver =
            TutorialResolverProvider.withFallback(ResolverExample.stubBuiltin());

    private List<String> lookup(String host, int characteristics) throws UnknownHostException {
        return resolver.lookupByName(host, LookupPolicy.of(characteristics))
                .map(InetAddress::getHostAddress).toList();
    }

    @Test
    void resolvesNamesFromTheTable() throws Exception {
        assertEquals(List.of("10.0.0.7"), lookup("app.tutorial.test", LookupPolicy.IPV4));
    }

    @Test
    void namesAreCaseInsensitive() throws Exception {
        assertEquals(List.of("10.0.0.8"), lookup("DB.TUTORIAL.TEST", LookupPolicy.IPV4));
    }

    @Test
    void returnedAddressKeepsTheRequestedHostName() throws Exception {
        InetAddress address = resolver.lookupByName("app.tutorial.test", LookupPolicy.of(LookupPolicy.IPV4))
                .findFirst().orElseThrow();
        assertEquals("app.tutorial.test", address.getHostName());
    }

    @Test
    void unknownTutorialNameThrows() {
        assertThrows(UnknownHostException.class, () -> lookup("x.tutorial.test", LookupPolicy.IPV4));
    }

    @Test
    void otherNamesAreDelegatedToTheFallback() throws Exception {
        assertEquals(List.of("127.0.0.1"), lookup("localhost", LookupPolicy.IPV4));
        assertThrows(UnknownHostException.class, () -> lookup("example.org", LookupPolicy.IPV4));
    }

    @Test
    void ipv6OnlyPolicyFindsNothingInAnIpv4Table() {
        assertThrows(UnknownHostException.class, () -> lookup("app.tutorial.test", LookupPolicy.IPV6));
    }

    @Test
    void ipv4AndIpv6PolicyStillFindsTheIpv4Entry() throws Exception {
        assertEquals(List.of("10.0.0.7"), lookup("app.tutorial.test", LookupPolicy.IPV4 | LookupPolicy.IPV6));
    }

    @Test
    void reverseLookupUsesTheTable() throws Exception {
        assertEquals("app.tutorial.test", resolver.lookupByAddress(new byte[] {10, 0, 0, 7}));
    }

    @Test
    void reverseLookupOfUnknownAddressIsDelegated() {
        assertThrows(UnknownHostException.class, () -> resolver.lookupByAddress(new byte[] {1, 2, 3, 4}));
    }

    @Test
    void providerHasAName() {
        assertEquals("tutorial-table-resolver", new TutorialResolverProvider().name());
    }

    @Test
    void lookupPolicyRejectsEmptyCharacteristics() {
        // A policy must allow at least one address family.
        assertThrows(IllegalArgumentException.class, () -> LookupPolicy.of(0));
    }
}
