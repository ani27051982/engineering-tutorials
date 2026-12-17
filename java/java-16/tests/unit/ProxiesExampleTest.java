package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java16.proxies.ProxiesExample;
import com.tutorials.java16.proxies.ProxiesExample.Greeter;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ProxiesExample}: default methods run through
 * {@code InvocationHandler.invokeDefault}, nested calls return to the handler, and misuse fails.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProxiesExampleTest {

    @Test
    void defaultMethodRunsAndCallsBackIntoHandler() {
        List<String> log = new ArrayList<>();
        Greeter g = ProxiesExample.loggingGreeter("Ada", log);
        assertEquals("Hello, Ada!", g.greet());
        assertEquals(List.of("greet", "name"), log);
    }

    @Test
    void defaultMethodWithArguments() {
        List<String> log = new ArrayList<>();
        assertEquals("", ProxiesExample.loggingGreeter("x", log).greetTimes(0));
        assertEquals(List.of("greetTimes", "greet", "name"), log);
    }

    @Test
    void abstractMethodAnsweredByHandler() {
        assertEquals("Bo", ProxiesExample.loggingGreeter("Bo", new ArrayList<>()).name());
    }

    @Test
    void unsupportedObjectMethod() {
        Greeter g = ProxiesExample.loggingGreeter("x", new ArrayList<>());
        assertThrows(UnsupportedOperationException.class, g::hashCode);
    }

    @Test
    void invokeDefaultRejectsNonDefaultMethods() {
        assertEquals("IllegalArgumentException", ProxiesExample.invokeDefaultOnAbstractMethod());
    }
}
