package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.strategy.BulkDiscount;
import behavioral.strategy.Checkout;
import behavioral.strategy.PercentageDiscount;
import creational.builder.HttpRequest;
import creational.factorymethod.NotificationFactory;
import creational.factorymethod.Notifier;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.decorator.Beverage;
import structural.decorator.CoffeeShop;

/**
 * Decorator (drink price) + Strategy (promotion) + Factory Method (notification) + Builder
 * (webhook request) composed into one small coffee-ordering flow.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CoffeeOrderFlowTest {

    private record Confirmation(long totalCents, String notification, HttpRequest webhook) {
    }

    private static Confirmation placeOrder(String base, List<String> addons, int quantity, Checkout checkout,
                                           String channel, String recipient) {
        Beverage drink = CoffeeShop.order(base, addons);
        long total = checkout.total(drink.costCents(), quantity);
        Notifier notifier = new NotificationFactory().create(channel);
        String message = quantity + " x " + drink.description() + " = " + total + " cents";
        String sent = notifier.send(recipient, message);
        HttpRequest webhook = HttpRequest.builder()
                .method("POST")
                .url("https://hooks.example.test/orders")
                .header("Content-Type", "text/plain")
                .queryParam("channel", channel)
                .body(message)
                .build();
        return new Confirmation(total, sent, webhook);
    }

    @Test
    void percentagePromotionWithEmail() {
        Confirmation c = placeOrder("espresso", List.of("milk"), 2, new Checkout(new PercentageDiscount(10)),
                "email", "ann@example.com");
        assertEquals(450, c.totalCents()); // (250 * 2) * 0.9
        assertEquals("[EMAIL] to ann@example.com: 2 x Espresso, Milk = 450 cents", c.notification());
        assertEquals("https://hooks.example.test/orders?channel=email", c.webhook().fullUrl());
        assertEquals("2 x Espresso, Milk = 450 cents", c.webhook().body().orElseThrow());
    }

    @Test
    void bulkPromotionWithSms() {
        Confirmation c = placeOrder("house_blend", List.of("sugar", "whip"), 10, new Checkout(new BulkDiscount(10, 40)),
                "sms", "+15550100");
        assertEquals((240 - 40) * 10, c.totalCents());
        assertEquals("[SMS] to +15550100: 10 x House Blend, Sugar, Whip = 2000 cents", c.notification());
    }
}
