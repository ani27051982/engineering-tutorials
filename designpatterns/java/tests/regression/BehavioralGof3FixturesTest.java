package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.interpreter.Expression;
import behavioral.interpreter.ExpressionException;
import behavioral.interpreter.ExpressionSyntaxException;
import behavioral.interpreter.Parser;
import behavioral.templatemethod.DataExporters;
import behavioral.templatemethod.ExportException;
import behavioral.templatemethod.ExportResult;
import behavioral.visitor.CartItems;
import behavioral.visitor.InvalidItemException;
import behavioral.visitor.ShippingVisitor;
import behavioral.visitor.ShoppingCart;
import behavioral.visitor.TaxVisitor;
import behavioral.visitor.WeightVisitor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * templatemethod.json, visitor.json and interpreter.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehavioralGof3FixturesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Round-trips through text, so 5L and the fixture's 5 compare equal (valueToTree would give a
     * LongNode, and LongNode(5) is not equal to IntNode(5)).
     */
    private static JsonNode json(Object value) throws Exception {
        return MAPPER.readTree(MAPPER.writeValueAsString(value));
    }

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    @TestFactory
    Stream<DynamicTest> templatemethod() {
        return cases("templatemethod").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            List<List<String>> rows = new ArrayList<>();
            c.get("rows").forEach(r -> rows.add(Fixtures.strings(r)));
            Object actual;
            try {
                ExportResult result = DataExporters.create(c.get("format").asText(), Fixtures.strings(c.get("columns")))
                        .export(rows);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("lines", result.lines());
                out.put("steps", result.steps());
                actual = out;
            } catch (ExportException e) {
                actual = Fixtures.ERROR;
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    @Test
    void visitorTaxRatesMatchFixture() throws Exception {
        assertEquals(Fixtures.load("visitor").get("tax_percent"), json(TaxVisitor.TAX_PERCENT));
    }

    @TestFactory
    Stream<DynamicTest> visitor() {
        return cases("visitor").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Object actual;
            try {
                ShoppingCart cart = new ShoppingCart();
                for (JsonNode item : c.get("items")) {
                    cart.add(CartItems.create(item.get("kind").asText(), item.get("name").asText(),
                            item.get("price_cents").asLong(), item.get("weight_grams").asLong()));
                }
                TaxVisitor tax = new TaxVisitor();
                ShippingVisitor shipping = new ShippingVisitor();
                WeightVisitor weight = new WeightVisitor();
                cart.accept(tax);
                cart.accept(shipping);
                cart.accept(weight);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("tax_cents", tax.perItemCents());
                out.put("tax_total_cents", tax.totalCents());
                out.put("shipping_cents", shipping.perItemCents());
                out.put("shipping_total_cents", shipping.totalCents());
                out.put("weight_total_grams", weight.totalGrams());
                actual = out;
            } catch (InvalidItemException e) {
                actual = Fixtures.ERROR;
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }

    private static Object interpret(String source, Map<String, Long> variables) {
        Expression tree;
        try {
            tree = Parser.parse(source);
        } catch (ExpressionSyntaxException e) {
            return Fixtures.ERROR;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("canonical", tree.toString());
        try {
            out.put("value", tree.evaluate(variables));
        } catch (ExpressionException e) {
            out.put("value", Fixtures.ERROR);
        }
        return out;
    }

    @TestFactory
    Stream<DynamicTest> interpreter() {
        return cases("interpreter").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Map<String, Long> variables = new HashMap<>();
            c.get("variables").fields().forEachRemaining(e -> variables.put(e.getKey(), e.getValue().asLong()));
            List<Object> actual = new ArrayList<>();
            for (JsonNode source : c.get("inputs")) {
                actual.add(interpret(source.asText(), variables));
            }
            assertEquals(c.get("expected"), json(actual));
        }));
    }
}
