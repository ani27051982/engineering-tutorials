package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Jdk;

/**
 * Integration scenario for the module system (JPMS, JEP 261 / JEP 200): compile the three
 * modules under {@code samples/modules} with javac's multi-module mode, then launch the app
 * module with {@code java --module-path ... -m}.
 *
 * <p>What the scenario proves, end to end:
 * <ul>
 *   <li>{@code requires} / {@code exports}: com.shop.app uses com.shop.pricing's exported api package;</li>
 *   <li>{@code uses} / {@code provides}: com.shop.discount plugs a PriceRule in through
 *       ServiceLoader without the app or pricing module naming it (service binding);</li>
 *   <li>strong encapsulation: a module that imports the non-exported internal package does not compile,
 *       and leaving the provider module off the module path simply removes the rule.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ModulesIntegrationTest {

    private static final Path MODULES = Paths.get("samples", "modules");

    /** Compiles all sample modules into one exploded-module folder per module under out. */
    private static Path compileModules(Path out) throws Exception {
        List<String> args = new ArrayList<>(Arrays.asList("--module-source-path", MODULES.toString(), "-d", out.toString()));
        args.addAll(Jdk.javaFiles(MODULES));
        Jdk.Result r = Jdk.javac(args);
        assertEquals(0, r.exitCode, r.output);
        return out;
    }

    @Test
    void appRunsAsANamedModuleAndFindsTheServiceProvider(@TempDir Path tmp) throws Exception {
        Path out = compileModules(tmp.resolve("mods"));
        Jdk.Result run = Jdk.java("--module-path", out.toString(), "-m", "com.shop.app/com.shop.app.Main");
        assertEquals(0, run.exitCode, run.output);
        assertEquals("running in module: com.shop.app\n"
                + "rules: [ten-percent-off]\n"
                // 1999 - 10% (integer cents) = 1800, rounded to the nearest ten = 1800
                + "final price of 1999: 1800\n"
                + "pricing exports internal: false\n", run.output);
    }

    @Test
    void withoutTheProviderModuleThereAreNoRules(@TempDir Path tmp) throws Exception {
        Path out = compileModules(tmp.resolve("mods"));
        // Put only pricing and app on the module path: the discount module is simply not there.
        Jdk.Result run = Jdk.java("--module-path",
                Jdk.pathList(out.resolve("com.shop.pricing"), out.resolve("com.shop.app")),
                "-m", "com.shop.app/com.shop.app.Main");
        assertEquals(0, run.exitCode, run.output);
        assertTrue(run.output.contains("rules: []"), run.output);
        assertTrue(run.output.contains("final price of 1999: 2000"), run.output);
    }

    @Test
    void importingANonExportedPackageDoesNotCompile(@TempDir Path tmp) throws Exception {
        Path out = compileModules(tmp.resolve("mods"));
        Path hacker = Paths.get("samples", "encapsulation-violation");
        List<String> args = new ArrayList<>(Arrays.asList(
                "--module-source-path", hacker.toString(),
                "--module-path", out.toString(),
                "-d", tmp.resolve("hacker").toString()));
        args.addAll(Jdk.javaFiles(hacker));
        Jdk.Result r = Jdk.javac(args);
        assertNotEquals(0, r.exitCode, "the internal package must be invisible");
        assertTrue(r.output.contains("com.shop.pricing.internal"), r.output);
        assertTrue(r.output.contains("does not export"), r.output);
    }

    @Test
    void launcherListsAndDescribesModules(@TempDir Path tmp) throws Exception {
        Path out = compileModules(tmp.resolve("mods"));
        // --describe-module (-d) prints the descriptor the launcher sees.
        Jdk.Result d = Jdk.java("--module-path", out.toString(), "--describe-module", "com.shop.discount");
        assertEquals(0, d.exitCode, d.output);
        assertTrue(d.output.contains("requires com.shop.pricing"), d.output);
        assertTrue(d.output.contains("provides com.shop.pricing.api.PriceRule with com.shop.discount.TenPercentOff"), d.output);
        Jdk.Result list = Jdk.java("--list-modules");
        assertTrue(list.output.contains("java.base@"), list.output);
    }
}
