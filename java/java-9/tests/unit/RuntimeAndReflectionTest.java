package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.deprecation.EnhancedDeprecationExample;
import com.tutorials.java9.modules.ModulesExample;
import com.tutorials.java9.processapi.ProcessApiExample;
import com.tutorials.java9.stackwalker.StackWalkerExample;
import com.tutorials.java9.versionstring.RuntimeVersionExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the runtime-inspection APIs of Java 9: ProcessHandle (JEP 102), StackWalker
 * (JEP 259), Module / ModuleDescriptor reflection (JEP 261), {@code @Deprecated(since, forRemoval)}
 * (JEP 277) and Runtime.Version (JEP 223).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RuntimeAndReflectionTest {

    @Test
    void currentProcessHandle() {
        assertEquals("pid > 0: true, isAlive: true, same as ProcessHandle.of(pid): true, command looks like java: true",
                ProcessApiExample.currentProcessFacts());
        assertTrue(ProcessApiExample.startTimeIsInThePast());
        assertTrue(ProcessApiExample.javaLauncher().endsWith("java") || ProcessApiExample.javaLauncher().endsWith("java.exe"));
    }

    @Test
    void childProcessesCanBeObservedAndDestroyed() throws Exception {
        assertEquals("child pid != our pid: true, exit code via onExit: 0, alive after exit: false",
                ProcessApiExample.childProcessFacts());
        assertEquals("listed in children(): true, parent() is us: true, ended after destroy(): true",
                ProcessApiExample.destroyChild());
    }

    @Test
    void stackWalkerSeesOnlyRealFrames() {
        List<String> frames = StackWalkerExample.level1();
        assertEquals(List.of("ownFrames", "level3", "level2", "level1"), frames.subList(0, 4));
        assertEquals("Helper", StackWalkerExample.callerSeenFromHelper());
        assertFalse(StackWalkerExample.lineOf("noSuchMethod").isPresent());
    }

    @Test
    void getCallerClassNeedsTheRetainOption() {
        // Without RETAIN_CLASS_REFERENCE the walker refuses to hand out Class objects.
        assertThrows(UnsupportedOperationException.class, () -> StackWalker.getInstance().getCallerClass());
    }

    @Test
    void moduleReflection() {
        assertEquals("java.base", ModulesExample.moduleOf(String.class));
        assertEquals("(unnamed)", ModulesExample.moduleOf(ModulesExample.class));
        assertTrue(ModulesExample.exports(String.class, "java.lang"));
        assertFalse(ModulesExample.exports(String.class, "jdk.internal.misc"));
        assertTrue(ModulesExample.requiresOf(java.sql.Connection.class).contains("java.logging"));
        assertEquals(List.of("java.base=present", "nope=absent"), ModulesExample.bootLayerContains("java.base", "nope"));
        assertTrue(ModulesExample.buildDescriptor().startsWith("com.shop.orders requires [java.base, java.sql]"));
    }

    @Test
    void deprecationCarriesSinceAndForRemoval() throws Exception {
        assertEquals("since=3.0, forRemoval=true",
                EnhancedDeprecationExample.deprecationOf(EnhancedDeprecationExample.LegacyApi.class, "legacyGreeting"));
        assertEquals("not deprecated", EnhancedDeprecationExample.deprecationOf(String.class, "length"));
        assertThrows(NoSuchMethodException.class,
                () -> EnhancedDeprecationExample.deprecationOf(String.class, "noSuchMethod"));
    }

    @Test
    void runtimeVersionParsesAndOrders() {
        assertEquals("9.0.1+11-LTS -> major=9 minor=0 security=1 pre=- build=11 optional=LTS version=[9, 0, 1]",
                RuntimeVersionExample.describe("9.0.1+11-LTS"));
        // Numeric (not lexical) ordering, and a pre-release sorts before its release.
        assertEquals(List.of("9-ea", "9", "9.0.2", "9.0.10"),
                RuntimeVersionExample.sortVersions(List.of("9.0.10", "9", "9.0.2", "9-ea")));
        assertEquals("IllegalArgumentException", RuntimeVersionExample.parseOldStyle());
        assertTrue(RuntimeVersionExample.atLeastJava9());
        assertThrows(IllegalArgumentException.class, () -> Runtime.Version.parse("1.8.0_151"));
    }
}
