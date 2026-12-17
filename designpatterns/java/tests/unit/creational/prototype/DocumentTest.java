package unit.creational.prototype;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import creational.prototype.Document;
import creational.prototype.PrototypeRegistry;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Document.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DocumentTest {

    private static Document template() {
        Document d = new Document("Invoice");
        d.tags().add("finance");
        d.metadata().put("currency", "EUR");
        d.addSection("Items", "1 x Widget");
        return d;
    }

    @Test
    void copyHasEqualContent() {
        Document copy = template().deepCopy();
        assertEquals("Invoice", copy.title());
        assertEquals(List.of("finance"), copy.tags());
        assertEquals("EUR", copy.metadata().get("currency"));
        assertEquals(List.of("1 x Widget"), copy.sections().get(0).paragraphs());
    }

    @Test
    void mutatingTheCloneLeavesTheOriginalUntouched() {
        Document original = template();
        Document copy = original.deepCopy();

        copy.setTitle("Invoice #2");
        copy.tags().add("urgent");
        copy.metadata().put("currency", "USD");
        copy.sections().get(0).paragraphs().add("2 x Gadget"); // nested list: the classic shallow-copy trap
        copy.sections().get(0).setHeading("Lines");
        copy.addSection("Notes");

        assertEquals("Invoice", original.title());
        assertEquals(List.of("finance"), original.tags());
        assertEquals("EUR", original.metadata().get("currency"));
        assertEquals(1, original.sections().size());
        assertEquals("Items", original.sections().get(0).heading());
        assertEquals(List.of("1 x Widget"), original.sections().get(0).paragraphs());
    }

    @Test
    void noNestedObjectIsShared() {
        Document original = template();
        Document copy = original.deepCopy();
        assertNotSame(original.tags(), copy.tags());
        assertNotSame(original.sections().get(0), copy.sections().get(0));
        assertNotSame(original.sections().get(0).paragraphs(), copy.sections().get(0).paragraphs());
    }

    @Test
    void registryHandsOutIndependentCopies() {
        PrototypeRegistry registry = new PrototypeRegistry();
        Document t = template();
        registry.register("invoice", t);
        t.setTitle("changed after registering"); // must not affect the stored template

        Document a = registry.create("invoice");
        Document b = registry.create("invoice");
        a.tags().add("a-only");

        assertEquals("Invoice", b.title());
        assertEquals(List.of("finance"), b.tags());
        assertEquals(List.of("invoice"), registry.names());
    }

    @Test
    void registryRejectsUnknownAndInvalid() {
        PrototypeRegistry registry = new PrototypeRegistry();
        assertThrows(IllegalArgumentException.class, () -> registry.create("nope"));
        assertThrows(IllegalArgumentException.class, () -> registry.register("", template()));
        assertThrows(IllegalArgumentException.class, () -> registry.register("x", null));
    }
}
