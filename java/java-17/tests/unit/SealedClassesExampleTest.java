package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.sealedclasses.SealedClassesExample;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Account;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Checking;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Circle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.CryptoFund;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Investment;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Rectangle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Savings;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Shape;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Square;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SealedClassesExample}: the sealed hierarchy itself (as reflection sees it)
 * and the code written against it.
 *
 * <p>The interesting part of sealed classes happens at compile time (an unlisted subclass does not
 * compile); those negative cases are in {@code integration.CompilerIntegrationTest}. Here we check
 * what a running program can observe: {@code isSealed()}, {@code getPermittedSubclasses()} and the
 * three kinds of permitted subclasses.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SealedClassesExampleTest {

    /** Each record leaf of the sealed Shape interface gets the right area. */
    @Test
    void areaOfEveryPermittedShape() {
        assertEquals(Math.PI, SealedClassesExample.area(new Circle(1)), 1e-12);
        assertEquals(4.0, SealedClassesExample.area(new Square(2)), 0.0);
        assertEquals(6.0, SealedClassesExample.area(new Rectangle(2, 3)), 0.0);
    }

    /** A null shape matches no instanceof test, so the "unreachable" guard fires. */
    @Test
    void areaOfNullHitsTheGuard() {
        assertThrows(IllegalStateException.class, () -> SealedClassesExample.area(null));
    }

    /** getPermittedSubclasses() returns the classes in the order of the permits clause. */
    @Test
    void permittedSubclassesFollowThePermitsClause() {
        assertArrayEquals(new Class<?>[] {Circle.class, Square.class, Rectangle.class},
                Shape.class.getPermittedSubclasses());
        assertArrayEquals(new Class<?>[] {Checking.class, Savings.class, Investment.class},
                Account.class.getPermittedSubclasses());
    }

    /** For a class that is not sealed, getPermittedSubclasses() returns null (not an empty array). */
    @Test
    void permittedSubclassesOfNonSealedClassIsNull() {
        assertNull(Investment.class.getPermittedSubclasses());
        assertNull(Circle.class.getPermittedSubclasses());
    }

    /** The recursive description shows final, sealed and non-sealed subclasses. */
    @Test
    void hierarchyDescribesAllThreeKinds() {
        assertEquals("Shape{Circle, Square, Rectangle}", SealedClassesExample.hierarchy(Shape.class));
        assertEquals("Account{Checking, Savings{YouthSavings}, Investment(non-sealed)}",
                SealedClassesExample.hierarchy(Account.class));
        // a plain final class (String) prints just its name
        assertEquals("String", SealedClassesExample.hierarchy(String.class));
    }

    /** Records are implicitly final, sealed types are not final, non-sealed ones are open. */
    @Test
    void modifiersOfTheLeaves() {
        assertTrue(java.lang.reflect.Modifier.isFinal(Circle.class.getModifiers()));
        assertTrue(Savings.class.isSealed());
        assertFalse(Investment.class.isSealed());
        // CryptoFund was never listed anywhere: it is allowed because Investment is non-sealed.
        Account fund = new CryptoFund("c-9");
        assertTrue(fund instanceof Investment);
        assertEquals("c-9", fund.id());
    }

    /** Every permitted subclass is an Account that keeps its id; YouthSavings is also a Savings. */
    @Test
    void permittedSubclassesKeepTheirId() {
        Account checking = new Checking("c-1");
        Savings savings = new Savings("s-1");
        Savings youth = new SealedClassesExample.YouthSavings("y-1");
        assertEquals("c-1", checking.id());
        assertEquals("s-1", savings.id());
        assertEquals("y-1", youth.id());
        assertTrue(youth instanceof Account);
    }
}
