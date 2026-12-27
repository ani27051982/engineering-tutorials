package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: an inventory report built only with Java 10 additions working together.
 *
 * <ol>
 *   <li>the CSV arrives as a {@link Reader} and is slurped with {@code Reader.transferTo};</li>
 *   <li>every local variable is declared with {@code var};</li>
 *   <li>the parsed stock is kept as an immutable snapshot ({@code List.copyOf}) and indexed with
 *       {@code Collectors.toUnmodifiableMap};</li>
 *   <li>a lookup that must succeed uses {@code Optional.orElseThrow()};</li>
 *   <li>the report is printed through {@code PrintStream(OutputStream, boolean, Charset)} and
 *       read back with {@code ByteArrayOutputStream.toString(Charset)}, with prices formatted for a
 *       locale whose currency comes from the {@code -u-cu-} extension (JEP 314).</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class InventoryReportIntegrationTest {

    /** One stock line: sku, name, quantity, unit price in cents. */
    static final class Item {
        final String sku;
        final String name;
        final int quantity;
        final long cents;

        Item(String sku, String name, int quantity, long cents) {
            this.sku = sku;
            this.name = name;
            this.quantity = quantity;
            this.cents = cents;
        }
    }

    /** Parses the CSV from a Reader; returns an immutable list. */
    static List<Item> parse(Reader csv) throws IOException {
        var text = new StringWriter();
        csv.transferTo(text); // Java 10
        var items = new ArrayList<Item>();
        for (var line : text.toString().split("\n")) {
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            var f = line.split(",");
            items.add(new Item(f[0], f[1], Integer.parseInt(f[2]), Long.parseLong(f[3])));
        }
        return List.copyOf(items); // snapshot: later changes to 'items' cannot leak in
    }

    /** Builds the report text for the given locale tag. */
    static String report(List<Item> stock, String localeTag) {
        Map<String, Item> bySku = stock.stream().collect(Collectors.toUnmodifiableMap(i -> i.sku, i -> i));
        var money = NumberFormat.getCurrencyInstance(Locale.forLanguageTag(localeTag));
        var bytes = new ByteArrayOutputStream();
        try (var out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            for (var sku : new TreeMap<>(bySku).keySet()) {
                var item = stock.stream().filter(i -> i.sku.equals(sku)).findFirst().orElseThrow();
                // '\n', not println: the expected text is the same on every operating system.
                out.print(sku + " " + item.name + " x" + item.quantity + " = "
                        + money.format(item.quantity * item.cents / 100.0) + "\n");
            }
            var total = stock.stream().mapToLong(i -> i.quantity * i.cents).sum();
            out.print("total " + money.format(total / 100.0) + " (" + money.getCurrency().getCurrencyCode() + ")");
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private static final String CSV = "# sku,name,qty,cents\nB2,Bolt,10,25\nA1,Anchor,2,1999\n";

    @Test
    void reportInEurosFromTheLocaleExtension() throws IOException {
        var stock = parse(new StringReader(CSV));
        // en-US formatting rules, but the -u-cu-eur extension switches the currency to euro.
        String text = report(stock, "en-US-u-cu-eur");
        assertEquals("A1 Anchor x2 = \u20ac39.98\nB2 Bolt x10 = \u20ac2.50\ntotal \u20ac42.48 (EUR)", text);
    }

    @Test
    void sameReportInDollarsWithoutTheExtension() throws IOException {
        String text = report(parse(new StringReader(CSV)), "en-US");
        assertEquals("A1 Anchor x2 = $39.98\nB2 Bolt x10 = $2.50\ntotal $42.48 (USD)", text);
    }

    @Test
    void parsedStockIsImmutable() throws IOException {
        var stock = parse(new StringReader(CSV));
        assertThrows(UnsupportedOperationException.class, () -> stock.add(new Item("C3", "Cog", 1, 1)));
    }

    @Test
    void duplicateSkusAreRejectedByTheUnmodifiableMapCollector() throws IOException {
        var stock = parse(new StringReader(CSV + "A1,Again,1,1\n"));
        assertThrows(IllegalStateException.class, () -> report(stock, "en-US"));
    }

    @Test
    void missingItemLookupFailsLoudly() throws IOException {
        var stock = parse(new StringReader(CSV));
        assertThrows(NoSuchElementException.class,
                () -> stock.stream().filter(i -> i.sku.equals("Z9")).findFirst().orElseThrow());
    }
}
