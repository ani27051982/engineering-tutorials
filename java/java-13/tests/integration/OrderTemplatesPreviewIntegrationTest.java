package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.switchexpressions.SwitchYieldExample;
import com.tutorials.java13.switchexpressions.SwitchYieldExample.Size;
import com.tutorials.java13.xml.NamespaceAwareXmlExample;
import com.tutorials.java13.zipfs.ZipFileSystemExample;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;

/**
 * PREVIEW scenario for Java 13: an order-confirmation job that uses both preview features
 * together with standard APIs.
 *
 * <ul>
 *   <li><b>Text blocks</b> (JEP 355, 1st preview) hold the XML manifest and the e-mail template,
 *       so the markup is readable in the source;</li>
 *   <li><b>switch with {@code yield}</b> (JEP 354, 2nd preview) prices each line and picks the
 *       shipping text;</li>
 *   <li>{@code String.formatted} fills the templates; the zip file system stores the result and the
 *       namespace-aware DOM factory reads it back.</li>
 * </ul>
 * This class compiles only on JDK 13 with {@code --enable-preview} (set in the pom for tests too).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SuppressWarnings("removal") // String.formatted is deprecated for removal in Java 13 (preview-associated API)
class OrderTemplatesPreviewIntegrationTest {

    /** The manifest as a text block: quotes need no escaping, %s slots are filled by formatted(). */
    private static final String MANIFEST_TEMPLATE = """
            <inv:inventory xmlns:inv="%s">
              <inv:item sku="%s">%s</inv:item>
              <inv:item sku="%s">%s</inv:item>
            </inv:inventory>
            """;

    /** Customer e-mail; the closing delimiter on its own line gives a trailing newline. */
    private static final String MAIL_TEMPLATE = """
            Hello %s,
              your order total is %d.%02d EUR.
              %s
            """;

    /** Shipping text chosen with a colon-style switch expression; every group ends in yield. */
    static String shipping(int totalCents) {
        int band = totalCents / 1000; // 0 = under 10 EUR, 1 = 10..19.99, ...
        return switch (band) {
            case 0:
            case 1:
                yield "Shipping costs 4.99 EUR.";
            case 2:
            case 3:
                yield "Shipping costs 1.99 EUR.";
            default:
                if (totalCents < 0) {
                    throw new IllegalArgumentException("negative total");
                }
                yield "Shipping is free.";
        };
    }

    /** Renders the mail for a basket of T-shirt sizes. */
    static String mail(String customer, boolean member, Size... sizes) {
        int total = 0;
        for (Size size : sizes) {
            total += SwitchYieldExample.priceInCents(size, member);
        }
        return String.format(Locale.ROOT, MAIL_TEMPLATE, customer, total / 100, total % 100, shipping(total));
    }

    /** Manifest text block filled, zipped, then read back by namespace. */
    @Test
    void manifestRoundTripThroughZip(@TempDir Path dir) throws Exception {
        String manifest = MANIFEST_TEMPLATE.formatted(NamespaceAwareXmlExample.INVENTORY_NS,
                "S-1", "T-shirt S", "XL-1", "T-shirt XL");
        Path zip = ZipFileSystemExample.create(dir.resolve("order.zip"), Map.of("manifest.xml", manifest));
        Document document = NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newDefaultNSInstance(),
                ZipFileSystemExample.read(zip, "manifest.xml"));
        assertEquals("S-1,XL-1", NamespaceAwareXmlExample.skus(document));
        assertEquals(2, NamespaceAwareXmlExample.countItemsByNamespace(document));
    }

    /** Prices come from the yield switch; the shipping band from the colon-style one. */
    @Test
    void mailForAMember() {
        assertEquals("Hello Ada,\n  your order total is 32.00 EUR.\n  Shipping costs 1.99 EUR.\n",
                mail("Ada", true, Size.M, Size.XL)); // 1500 + (1900 - 200)
    }

    /** A big basket ships free; an empty one pays shipping. */
    @Test
    void shippingBands() {
        assertEquals("Shipping is free.", shipping(4000));
        assertEquals("Shipping costs 4.99 EUR.", shipping(0));
        assertThrows(IllegalArgumentException.class, () -> shipping(-50_000));
    }
}
