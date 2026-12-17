package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java10.localvariabletypeinference.VarExample;
import com.tutorials.java10.localvariabletypeinference.VarNonDenotableTypesExample;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code var} (JEP 286): the examples' results, plus checks written with
 * {@code var} in the test itself, showing that inference keeps full static types.
 *
 * <p>What javac refuses (var fields, var without initializer, {@code var x = null}...) is
 * tested by compiling snippets in {@code integration.CompilerRulesIntegrationTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VarTest {

    @Test
    void totalsPerCustomerMergesAmounts() {
        assertEquals(Map.of("ann", 8, "bob", 7), VarExample.totalsPerCustomer(List.of("ann:5", "bob:7", "ann:3")));
        assertEquals(Map.of(), VarExample.totalsPerCustomer(List.of()));
    }

    @Test
    void badInputStillFailsAtRunTime() {
        // var changes nothing about run-time checks: parseInt still throws.
        assertThrows(NumberFormatException.class, () -> VarExample.totalsPerCustomer(List.of("ann:x")));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> VarExample.totalsPerCustomer(List.of("ann")));
    }

    @Test
    void varInForLoopAndTryWithResources() throws Exception {
        assertEquals(List.of("1: a", "2: b", "3: c"), VarExample.numberLines("a\nb\nc"));
        assertEquals(List.of(), VarExample.numberLines(""));
    }

    @Test
    void literalTypesFollowTheLiteral() {
        assertEquals(List.of("Integer", "Long", "Double", "Float", "Character", "Byte", "Integer"),
                VarExample.literalTypes());
    }

    @Test
    void diamondWithVarInfersObject() {
        assertEquals("new HashMap<>() with var holds 2 mixed entries; typed map holds 1", VarExample.diamondPitfall());
    }

    @Test
    void inferredTypeIsTheInitializersType() {
        var list = new ArrayList<String>();
        list.ensureCapacity(10); // an ArrayList method: proves the static type is ArrayList
        assertTrue(VarExample.inferredIsTheConcreteType().startsWith("var list: ArrayList"));
    }

    @Test
    void varIsAReservedTypeNameNotAKeyword() {
        assertEquals("a variable called var", VarExample.varIsNotAKeyword());
    }

    @Test
    void anonymousClassMembersReachableThroughVar() {
        assertEquals("go/kotlin", VarNonDenotableTypesExample.adHocTuple(List.of("kotlin", "go", "java")));
        assertEquals("null/null", VarNonDenotableTypesExample.adHocTuple(List.of()));
        assertEquals(42, VarNonDenotableTypesExample.anonymousMethod(41));
    }

    @Test
    void intersectionTypeKeepsBothInterfaces() {
        assertEquals("Integer is Serializable and Comparable: true", VarNonDenotableTypesExample.intersection(true));
        assertEquals("String is Serializable and Comparable: true", VarNonDenotableTypesExample.intersection(false));
    }

    @Test
    void groupingIsSortedByLetter() {
        assertEquals("{a=[ant], b=[bee, bug]}",
                VarNonDenotableTypesExample.groupByFirstLetter(List.of("bee", "ant", "bug")).toString());
        assertThrows(StringIndexOutOfBoundsException.class,
                () -> VarNonDenotableTypesExample.groupByFirstLetter(List.of("")));
    }
}
