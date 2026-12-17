package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.templatemethod.CsvExporter;
import behavioral.templatemethod.ExportResult;
import behavioral.templatemethod.MarkdownTableExporter;
import behavioral.visitor.Book;
import behavioral.visitor.CartItem;
import behavioral.visitor.Electronics;
import behavioral.visitor.Food;
import behavioral.visitor.ShippingVisitor;
import behavioral.visitor.ShoppingCart;
import behavioral.visitor.TaxVisitor;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Visitor totals exported through the Template Method exporters: the tax and shipping visitors
 * produce one amount per item, the amounts become table rows, and the same rows go out as CSV and
 * as a Markdown table. Neither pattern knows about the other.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CartReportExportTest {

    private static final List<String> COLUMNS = List.of("item", "price_cents", "tax_cents", "shipping_cents");

    private static List<List<String>> cartReportRows(ShoppingCart cart) {
        TaxVisitor tax = new TaxVisitor();
        ShippingVisitor shipping = new ShippingVisitor();
        cart.accept(tax);
        cart.accept(shipping);
        List<CartItem> items = cart.items();
        List<List<String>> rows = new ArrayList<>();
        long totalPrice = 0;
        for (int i = 0; i < items.size(); i++) {
            CartItem item = items.get(i);
            totalPrice += item.priceCents();
            rows.add(List.of(item.name(), String.valueOf(item.priceCents()), String.valueOf(tax.perItemCents().get(i)),
                    String.valueOf(shipping.perItemCents().get(i))));
        }
        rows.add(List.of("TOTAL", String.valueOf(totalPrice), String.valueOf(tax.totalCents()),
                String.valueOf(shipping.totalCents())));
        return rows;
    }

    private static ShoppingCart sampleCart() {
        return new ShoppingCart().add(new Book("Dune", 1999, 400)).add(new Electronics("Headphones", 4999, 250))
                .add(new Food("Coffee beans", 1250, 1000));
    }

    @Test
    void cartReportAsCsv() {
        assertEquals(List.of("item,price_cents,tax_cents,shipping_cents", "Dune,1999,0,199", "Headphones,4999,900,599",
                        "Coffee beans,1250,63,250", "TOTAL,8248,963,1048"),
                new CsvExporter(COLUMNS).export(cartReportRows(sampleCart())).lines());
    }

    @Test
    void cartReportAsMarkdown() {
        ExportResult result = new MarkdownTableExporter(COLUMNS).export(cartReportRows(sampleCart()));
        assertEquals(List.of("| item | price_cents | tax_cents | shipping_cents |", "| --- | --- | --- | --- |",
                "| Dune | 1999 | 0 | 199 |", "| Headphones | 4999 | 900 | 599 |", "| Coffee beans | 1250 | 63 | 250 |",
                "| TOTAL | 8248 | 963 | 1048 |", "", "_4 rows_"), result.lines());
        assertEquals(List.of("footer", "close"), result.steps().subList(result.steps().size() - 2, result.steps().size()));
    }

    @Test
    void itemNamesWithCommasSurviveTheCsvExport() {
        ShoppingCart cart = new ShoppingCart().add(new Food("Nuts, salted", 400, 200));
        assertEquals(List.of("\"Nuts, salted\",400,20,150", "TOTAL,400,20,150"),
                new CsvExporter(COLUMNS, false).export(cartReportRows(cart)).lines());
    }
}
