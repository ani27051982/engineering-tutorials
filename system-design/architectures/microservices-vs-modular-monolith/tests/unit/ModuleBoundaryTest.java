package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.boundaries.ModuleDependencyChecker;
import com.tutorials.architectures.boundaries.ModuleDependencyChecker.Report;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The boundaries that make the monolith modular, enforced as a test: this lesson's own
 * source tree must pass, and each kind of forbidden import must fail.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ModuleBoundaryTest {

    private static final String P = "package com.tutorials.architectures.modules.";
    private static final String I = "import com.tutorials.architectures.";

    private static List<String> rules(String file, String source) {
        return ModuleDependencyChecker.checkSources(Map.of(file, source)).violations().stream()
                .map(ModuleDependencyChecker.Violation::rule).toList();
    }

    @Test
    void thisLessonsModulesKeepTheirBoundaries() {
        Report r = ModuleDependencyChecker.check(Path.of("src", "main", "java"));
        assertTrue(r.files() > 50, "it really read the tree: " + r.files());
        assertEquals(List.of(), r.violations());
        assertEquals(Set.of("cart", "catalog", "inventory", "payments"), r.edges().get("orders"));
        assertEquals(Set.of("catalog"), r.edges().get("cart"));
        assertEquals(List.of(), ModuleDependencyChecker.cycles(r.edges()));
    }

    @Test
    void importingAnotherModulesInternalsFails() {
        assertEquals(List.of("internal-access"), rules("a.java", P + "orders.internal;\n" + I
                + "modules.inventory.internal.InventoryModule;\nclass A {}\n"));
    }

    @Test
    void callingAModuleThatIsNotADeclaredDependencyFails() {
        assertEquals(List.of("undeclared-dependency"), rules("a.java", P + "payments.internal;\n" + I
                + "modules.orders.OrdersApi;\nclass A {}\n"), "payments must not call orders (that would be a cycle)");
    }

    @Test
    void touchingTheDatabaseObjectInsteadOfTheOwnSchemaFails() {
        assertEquals(List.of("database-handle"), rules("a.java", P + "cart.internal;\n" + I
                + "db.Database;\nclass A {}\n"));
        assertEquals(List.of("database-handle"), rules("w.java", P + "cart.internal;\n" + I
                + "db.*;\nclass W {}\n"), "a wildcard import brings in Database too");
        assertEquals(List.of(), rules("b.java", P + "cart.internal;\n" + I + "db.Schema;\nclass B {}\n"));
    }

    @Test
    void modulesMayNotDependOnThePlatform() {
        assertEquals(List.of("platform-dependency"), rules("a.java", P + "catalog.internal;\n" + I
                + "http.Json;\nclass A {}\n"));
    }

    @Test
    void fullyQualifiedNamesInCodeCountButCommentsAndStringsDoNot() {
        String src = P + "cart.internal;\nclass A {\n  // com.tutorials.architectures.modules.orders.internal.X\n"
                + "  String s = \"com.tutorials.architectures.modules.orders.internal.X\";\n"
                + "  Object o = com.tutorials.architectures.modules.inventory.internal.InventoryModule.class;\n}\n";
        assertEquals(List.of("internal-access"), rules("a.java", src));
    }

    @Test
    void cyclesAreFound() {
        List<List<String>> c = ModuleDependencyChecker.cycles(Map.of("a", Set.of("b"), "b", Set.of("a"), "c",
                Set.of()));
        assertEquals(1, c.size(), c.toString());
    }
}
