package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java14.serial.SerialAnnotationExample;
import com.tutorials.java14.serial.SerialAnnotationExample.Money;
import com.tutorials.java14.serial.SerialAnnotationExample.NoDiscount;
import java.io.InvalidObjectException;
import java.io.Serial;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the {@code @Serial}-annotated serializable classes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SerialAnnotationExampleTest {

    /** Custom writeObject/readObject round-trip the amount. */
    @Test
    void moneyRoundTrip() {
        Money copy = (Money) SerialAnnotationExample.roundTrip(new Money(1050, "USD"));
        assertEquals(1050, copy.cents());
        assertEquals("USD", copy.currency());
        assertEquals("10.50 USD", copy.toString());
    }

    /** The constructor rejects negative amounts. */
    @Test
    void constructorValidates() {
        assertThrows(IllegalArgumentException.class, () -> new Money(-1, "EUR"));
    }

    /**
     * readObject repeats the validation: deserialization bypasses the constructor, so a tampered
     * stream must be caught there. writeObject stores the amount as the text "9999" (writeUTF),
     * so the test patches it in place into the same-length "-999" and expects a rejection.
     */
    @Test
    void readObjectRejectsTamperedStream() {
        byte[] data = SerialAnnotationExample.serialize(new Money(9999, "EUR"));
        String asText = new String(data, StandardCharsets.ISO_8859_1);
        int at = asText.lastIndexOf("9999");
        data[at] = '-';
        assertThrows(InvalidObjectException.class, () -> SerialAnnotationExample.deserialize(data));
    }

    /** readResolve returns the canonical singleton. */
    @Test
    void readResolveKeepsSingleton() {
        assertSame(NoDiscount.INSTANCE, SerialAnnotationExample.roundTrip(NoDiscount.INSTANCE));
    }

    /** The declared serialVersionUID is the one serialization uses. */
    @Test
    void declaredSerialVersionUidIsUsed() {
        assertEquals(1L, SerialAnnotationExample.serialVersionUidOf(Money.class));
    }

    /** @Serial is source-only: it leaves no trace in the class file. */
    @Test
    void serialHasSourceRetention() {
        assertEquals(RetentionPolicy.SOURCE, Serial.class.getAnnotation(Retention.class).value());
    }
}
