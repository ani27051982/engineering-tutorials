package unit.microservices.apicomposition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import microservices.apicomposition.ApiComposer;
import microservices.apicomposition.Composition;
import microservices.apicomposition.CompositionException;
import microservices.apicomposition.Order;
import microservices.apicomposition.OrderDetails;
import microservices.apicomposition.OrderDetailsComposer;
import microservices.apicomposition.OrderLine;
import microservices.apicomposition.OrderService;
import microservices.apicomposition.PartFailure;
import microservices.apicomposition.RecommendationService;
import microservices.apicomposition.User;
import microservices.apicomposition.UserService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for OrderDetailsComposer.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class OrderDetailsComposerTest {

    private final AtomicInteger calls = new AtomicInteger();

    private final UserService users = id -> {
        calls.incrementAndGet();
        return new User(id, "Ada");
    };
    private final UserService usersDown = id -> {
        calls.incrementAndGet();
        throw new IllegalStateException("users timed out");
    };
    private final OrderService orders = id -> {
        calls.incrementAndGet();
        if (!id.equals("o-1")) {
            throw new IllegalArgumentException("order " + id + " not found");
        }
        return new Order("o-1", "u-1", List.of(new OrderLine("book", 2, 1500), new OrderLine("pen", 1, 250)));
    };
    private final RecommendationService recs = id -> {
        calls.incrementAndGet();
        return List.of("lamp");
    };
    private final RecommendationService recsDown = id -> {
        calls.incrementAndGet();
        throw new IllegalStateException("recommendations down");
    };

    @Test
    void composesAllThreeParts() {
        OrderDetails d = new OrderDetailsComposer(users, orders, recs).getOrderDetails("u-1", "o-1");
        assertEquals("o-1", d.orderId());
        assertEquals("Ada", d.userName());
        assertEquals(3250, d.totalCents());
        assertEquals(3, d.itemCount());
        assertEquals(List.of("lamp"), d.recommendations());
        assertEquals(List.of(), d.errors());
        assertEquals(2, d.items().size());
    }

    @Test
    void optionalFailureGivesAPartialResponse() {
        OrderDetails d = new OrderDetailsComposer(users, orders, recsDown).getOrderDetails("u-1", "o-1");
        assertNull(d.recommendations());
        assertEquals(List.of("recommendations"), d.errors());
        assertEquals(3250, d.totalCents());
    }

    @Test
    void requiredFailureFailsTheRequestButEveryPartIsStillCalled() {
        OrderService ordersDown = id -> {
            calls.incrementAndGet();
            throw new IllegalStateException("orders down");
        };
        CompositionException e = assertThrows(CompositionException.class,
                () -> new OrderDetailsComposer(usersDown, ordersDown, recs).getOrderDetails("u-1", "o-1"));
        assertEquals("user", e.part()); // first failed required part
        assertEquals("users timed out", e.getCause().getMessage());
        assertEquals(3, calls.get());
    }

    @Test
    void unknownOrderIsARequiredFailure() {
        CompositionException e = assertThrows(CompositionException.class,
                () -> new OrderDetailsComposer(users, orders, recs).getOrderDetails("u-1", "o-404"));
        assertEquals("order", e.part());
    }

    @Test
    void emptyRecommendationsAreASuccess() {
        OrderDetails d = new OrderDetailsComposer(users, orders, id -> List.of()).getOrderDetails("u-1", "o-1");
        assertEquals(List.of(), d.recommendations());
        assertEquals(List.of(), d.errors());
    }

    @Test
    void genericComposerKeepsPartOrderAndFailureMessages() {
        Composition c = new ApiComposer()
                .addPart("a", true, () -> 1)
                .addPart("b", false, () -> {
                    throw new IllegalStateException("b broke");
                })
                .addPart("c", false, () -> 3)
                .compose();
        assertEquals(Map.of("a", 1, "c", 3), c.values());
        assertEquals(List.of(new PartFailure("b", "b broke")), c.errors());
        assertTrue(c.has("a"));
        assertFalse(c.has("b"));
        assertEquals(3, c.value("c", Integer.class));
    }

    @Test
    void duplicatePartNamesAreRejected() {
        ApiComposer composer = new ApiComposer().addPart("a", true, () -> 1);
        assertThrows(IllegalArgumentException.class, () -> composer.addPart("a", false, () -> 2));
    }

    @Test
    void composerWithNoPartsIsEmpty() {
        Composition c = new ApiComposer().compose();
        assertTrue(c.values().isEmpty());
        assertTrue(c.errors().isEmpty());
    }
}
