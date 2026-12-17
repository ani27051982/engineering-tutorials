package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import microservices.cqrs.CatalogProjector;
import microservices.cqrs.CatalogWriteModel;
import microservices.cqrs.ProductListView;
import microservices.cqrs.ProductRow;
import microservices.databaseperservice.CustomerService;
import microservices.databaseperservice.OrderService;
import microservices.deadletterqueue.DeadLetter;
import microservices.deadletterqueue.DeadLetterQueue;
import microservices.deadletterqueue.Delivery;
import microservices.deadletterqueue.QueueMessage;
import microservices.deadletterqueue.RetryingConsumer;
import microservices.deadletterqueue.WorkQueue;
import microservices.eventsourcing.AccountEvent;
import microservices.eventsourcing.AccountService;
import microservices.eventsourcing.EventStore;
import microservices.eventsourcing.MoneyDeposited;
import microservices.idempotentconsumer.IdempotentMessageConsumer;
import microservices.idempotentconsumer.Message;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

/**
 * databaseperservice.json, cqrs.json, eventsourcing.json, idempotentconsumer.json and
 * deadletterqueue.json: every case is an operation script; results are compared as JSON.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MicroservicesDataFixturesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** One fixture op: its arguments in, its result out (null for "returns nothing"). */
    @FunctionalInterface
    private interface Op {
        Object apply(JsonNode args);
    }

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    /** Runs every op of a case; any RuntimeException becomes "error". */
    private static JsonNode run(JsonNode ops, Map<String, Op> table) {
        List<Object> out = new ArrayList<>();
        for (JsonNode op : ops) {
            List<JsonNode> all = new ArrayList<>();
            op.forEach(all::add);
            JsonNode args = MAPPER.valueToTree(all.subList(1, all.size()));
            Op fn = table.get(op.get(0).asText());
            if (fn == null) {
                throw new IllegalArgumentException("unknown op " + op.get(0));
            }
            try {
                out.add(fn.apply(args));
            } catch (RuntimeException e) {
                out.add(Fixtures.ERROR);
            }
        }
        try {
            // Round-trip through text so 5L and 5 compare equal.
            return MAPPER.readTree(MAPPER.writeValueAsString(out));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Op unit(java.util.function.Consumer<JsonNode> action) {
        return args -> {
            action.accept(args);
            return null;
        };
    }

    private static Stream<DynamicTest> scripted(String fixture, Function<JsonNode, Map<String, Op>> tables) {
        return cases(fixture).map(c -> DynamicTest.dynamicTest(c.get("name").asText(),
                () -> assertEquals(c.get("expected"), run(c.get("ops"), tables.apply(c)))));
    }

    @TestFactory
    Stream<DynamicTest> databasePerService() {
        return scripted("databaseperservice", c -> {
            CustomerService customers = new CustomerService();
            OrderService orders = new OrderService(customers);
            Map<String, Op> t = new LinkedHashMap<>();
            t.put("register_customer", unit(a -> customers.registerCustomer(a.get(0).asText(), a.get(1).asLong())));
            t.put("reserve_credit", unit(a -> customers.reserveCredit(a.get(0).asText(), a.get(1).asText(),
                    a.get(2).asLong())));
            t.put("release_credit", a -> customers.releaseCredit(a.get(0).asText(), a.get(1).asText()));
            t.put("available_credit", a -> customers.availableCredit(a.get(0).asText()));
            t.put("place_order", unit(a -> orders.placeOrder(a.get(0).asText(), a.get(1).asText(), a.get(2).asLong())));
            t.put("cancel_order", unit(a -> orders.cancelOrder(a.get(0).asText())));
            t.put("order_status", a -> orders.orderStatus(a.get(0).asText()).name());
            return t;
        });
    }

    private static Map<String, Object> row(ProductRow r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sku", r.sku());
        m.put("name", r.name());
        m.put("price_cents", r.priceCents());
        m.put("in_stock", r.inStock());
        return m;
    }

    @TestFactory
    Stream<DynamicTest> cqrs() {
        return scripted("cqrs", c -> {
            CatalogWriteModel write = new CatalogWriteModel();
            ProductListView view = new ProductListView();
            CatalogProjector projector = new CatalogProjector(write, view);
            Map<String, Op> t = new LinkedHashMap<>();
            t.put("create_product", unit(a -> write.createProduct(a.get(0).asText(), a.get(1).asText(),
                    a.get(2).asText(), a.get(3).asLong())));
            t.put("change_price", unit(a -> write.changePrice(a.get(0).asText(), a.get(1).asLong())));
            t.put("adjust_stock", unit(a -> write.adjustStock(a.get(0).asText(), a.get(1).asLong())));
            t.put("project", a -> projector.project());
            t.put("lag", a -> projector.lag());
            t.put("list_category", a -> view.listCategory(a.get(0).asText()).stream()
                    .map(MicroservicesDataFixturesTest::row).toList());
            t.put("categories", a -> view.categories());
            return t;
        });
    }

    @TestFactory
    Stream<DynamicTest> eventSourcing() {
        return scripted("eventsourcing", c -> {
            EventStore<AccountEvent> store = new EventStore<>();
            AccountService accounts = new AccountService(store);
            Map<String, Op> t = new LinkedHashMap<>();
            t.put("open", a -> accounts.openAccount(a.get(0).asText(), a.get(1).asText()));
            t.put("deposit", a -> accounts.deposit(a.get(0).asText(), a.get(1).asLong()));
            t.put("withdraw", a -> accounts.withdraw(a.get(0).asText(), a.get(1).asLong()));
            t.put("close", a -> accounts.closeAccount(a.get(0).asText()));
            t.put("balance", a -> accounts.balance(a.get(0).asText()));
            t.put("version", a -> store.version(a.get(0).asText()));
            t.put("history", a -> accounts.history(a.get(0).asText()));
            t.put("append_deposit", a -> store.append(a.get(0).asText(), a.get(1).asLong(),
                    List.of(new MoneyDeposited(a.get(2).asLong()))));
            return t;
        });
    }

    @TestFactory
    Stream<DynamicTest> idempotentConsumer() {
        return scripted("idempotentconsumer", c -> {
            AtomicLong now = new AtomicLong();
            AtomicBoolean failNext = new AtomicBoolean();
            IdempotentMessageConsumer consumer = new IdempotentMessageConsumer((m, tx) -> {
                String[] parts = m.body().split(":");
                long amount = Long.parseLong(parts[1]);
                if (amount <= 0) {
                    throw new IllegalArgumentException("amount must be positive");
                }
                tx.put(parts[0], tx.get(parts[0]) + amount);
                // Fails after writing, so a consumer without rollback would leak the write.
                if (failNext.getAndSet(false)) {
                    throw new IllegalStateException("ledger write failed");
                }
            }, now::get, c.get("retention_ms").asLong());
            Map<String, Op> t = new LinkedHashMap<>();
            t.put("handle", a -> consumer.handle(new Message(a.get(0).asText(), a.get(1).asText())));
            t.put("fail_next", unit(a -> failNext.set(true)));
            t.put("balance", a -> consumer.value(a.get(0).asText()));
            t.put("advance", unit(a -> now.addAndGet(a.get(0).asLong())));
            t.put("remembered", a -> consumer.remembered());
            t.put("duplicates", a -> consumer.duplicates());
            return t;
        });
    }

    private static Map<String, Object> delivery(Delivery d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.messageId());
        m.put("outcome", d.outcome().name().toLowerCase(java.util.Locale.ROOT));
        m.put("attempt", d.attempt());
        return m;
    }

    private static Map<String, Object> deadLetter(DeadLetter d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.messageId());
        m.put("body", d.body());
        m.put("reason", d.reason());
        m.put("attempts", d.attempts());
        return m;
    }

    @TestFactory
    Stream<DynamicTest> deadLetterQueue() {
        return scripted("deadletterqueue", c -> {
            WorkQueue queue = new WorkQueue();
            DeadLetterQueue dlq = new DeadLetterQueue();
            AtomicBoolean fixed = new AtomicBoolean();
            java.util.function.Consumer<QueueMessage> handler = m -> {
                if (m.body().startsWith("poison") && !fixed.get()) {
                    throw new IllegalArgumentException("cannot process " + m.body());
                }
                if (m.body().startsWith("flaky:") && m.attempts() <= Integer.parseInt(m.body().substring(6))) {
                    throw new IllegalStateException("temporary failure");
                }
            };
            RetryingConsumer consumer = new RetryingConsumer(queue, dlq, handler, c.get("max_attempts").asInt());
            Map<String, Op> t = new LinkedHashMap<>();
            t.put("publish", unit(a -> queue.publish(a.get(0).asText(), a.get(1).asText())));
            t.put("process", a -> {
                Optional<Delivery> d = consumer.processNext();
                return d.map(MicroservicesDataFixturesTest::delivery).orElse(null);
            });
            t.put("drain", a -> consumer.drain().stream().map(MicroservicesDataFixturesTest::delivery).toList());
            t.put("dead_letters", a -> dlq.entries().stream().map(MicroservicesDataFixturesTest::deadLetter).toList());
            t.put("deploy_fix", unit(a -> fixed.set(true)));
            t.put("redrive", a -> dlq.redrive(queue));
            t.put("depth", a -> queue.depth());
            t.put("processed", a -> consumer.acked());
            return t;
        });
    }

    @TestFactory
    Stream<DynamicTest> deadLetterQueueRejectsInvalidMaxAttempts() {
        return StreamSupport.stream(Fixtures.load("deadletterqueue").get("invalid_max_attempts").spliterator(), false)
                .map(n -> DynamicTest.dynamicTest("max_attempts " + n.asInt(), () -> assertThrows(
                        IllegalArgumentException.class,
                        () -> new RetryingConsumer(new WorkQueue(), new DeadLetterQueue(), m -> { }, n.asInt()))));
    }
}
