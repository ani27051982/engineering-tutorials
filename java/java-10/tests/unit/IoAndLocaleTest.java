package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java10.io.CharsetIoAdditionsExample;
import com.tutorials.java10.localeextensions.UnicodeLocaleExtensionsExample;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the Charset-based I/O overloads and {@code Reader.transferTo} of Java 10, and
 * for the Unicode locale extensions of JEP 314 ({@code cu}, {@code fw}, {@code rg}, {@code tz})
 * with {@code DateTimeFormatter.localizedBy}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IoAndLocaleTest {

    @Test
    void readerTransferToCopiesEverything() throws Exception {
        assertEquals("5 / hello", CharsetIoAdditionsExample.copyChars("hello"));
        assertEquals("0 / ", CharsetIoAdditionsExample.copyChars(""));
    }

    @Test
    void printStreamAndToStringWithCharsetRoundTrip() {
        assertEquals("Grüße (7 UTF-8 bytes)", CharsetIoAdditionsExample.printStreamRoundTrip("Grüße"));
        assertEquals("abc (3 UTF-8 bytes)", CharsetIoAdditionsExample.printStreamRoundTrip("abc"));
    }

    @Test
    void decodingWithTheWrongCharsetProducesMojibake() {
        // ü is C3 BC and ß is C3 9F in UTF-8; read as Latin-1 each byte becomes its own char.
        assertEquals("Gr\u00c3\u00bc\u00c3\u009fe", CharsetIoAdditionsExample.wrongCharset("Gr\u00fc\u00dfe"));
        assertEquals("plain", CharsetIoAdditionsExample.wrongCharset("plain")); // ASCII is safe either way
    }

    @Test
    void byteArrayOutputStreamToStringCharset() {
        var bytes = new ByteArrayOutputStream();
        byte[] encoded = "é".getBytes(StandardCharsets.UTF_8);
        bytes.write(encoded, 0, encoded.length); // (writeBytes(byte[]) only arrived in Java 11)
        assertEquals("é", bytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void scannerFormatterAndUrlCodecs() {
        assertEquals(List.of("naïve", "café"), CharsetIoAdditionsExample.scanWords(" naïve\tcafé "));
        assertEquals("Preis: 9.50 €", CharsetIoAdditionsExample.formatPrice(9.5));
        assertEquals("a+b%26c%3D%C3%BC -> a b&c=ü", CharsetIoAdditionsExample.urlEncoding("a b&c=ü"));
    }

    @Test
    void currencyExtensionOverridesTheCountry() {
        assertEquals("USD", UnicodeLocaleExtensionsExample.currencyOf("en-US"));
        assertEquals("EUR", UnicodeLocaleExtensionsExample.currencyOf("en-US-u-cu-eur"));
        assertEquals("GBP", UnicodeLocaleExtensionsExample.currencyOf("en-US-u-rg-gbzzzz"));
        assertEquals("USD", UnicodeLocaleExtensionsExample.numberFormatCurrency("de-DE-u-cu-usd"));
    }

    @Test
    void firstDayOfWeekExtension() {
        assertEquals(DayOfWeek.SUNDAY, UnicodeLocaleExtensionsExample.firstDayOfWeek("en-US"));
        assertEquals(DayOfWeek.MONDAY, UnicodeLocaleExtensionsExample.firstDayOfWeek("en-US-u-fw-mon"));
        assertEquals(DayOfWeek.FRIDAY, UnicodeLocaleExtensionsExample.firstDayOfWeek("en-US-u-fw-fri"));
    }

    @Test
    void localizedByReadsZoneAndNumberingSystem() {
        assertEquals("America/Los_Angeles", UnicodeLocaleExtensionsExample.zoneOf("en-US-u-tz-uslax"));
        assertEquals("(none)", UnicodeLocaleExtensionsExample.zoneOf("en-US"));
        assertEquals("U+0E50", UnicodeLocaleExtensionsExample.zeroDigitOf("en-u-nu-thai"));
        assertEquals("U+0030", UnicodeLocaleExtensionsExample.zeroDigitOf("en"));
    }

    @Test
    void builderProducesTheSameTag() {
        String tag = UnicodeLocaleExtensionsExample.builtWithBuilder();
        assertEquals("en-US-u-cu-eur-fw-mon", tag);
        assertTrue(tag.contains("-u-"));
    }
}
