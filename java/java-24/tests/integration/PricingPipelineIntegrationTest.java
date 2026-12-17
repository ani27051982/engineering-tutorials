package integration;

import static java.lang.constant.ConstantDescs.CD_int;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.classfile.ClassFileApiExample;
import com.tutorials.java24.gatherers.GatherersExample;
import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample.SynchronizedCounter;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small, realistic scenario that combines three Java 24 features:
 * <ol>
 *   <li>the Class-File API (JEP 484) generates a pricing rule class at run time from
 *       configuration (here: "price in cents times percent / 100"), as a rule engine or a
 *       proxy generator would;</li>
 *   <li>stream gatherers (JEP 485) batch the orders ({@code windowFixed}), price each batch on
 *       virtual threads with bounded concurrency ({@code mapConcurrent}) and keep a running
 *       revenue total ({@code scan});</li>
 *   <li>the pricing threads update a {@code synchronized} audit counter: with JEP 491 that no
 *       longer pins the virtual threads' carriers.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class PricingPipelineIntegrationTest {

    /** One order line: quantity and unit price in cents. */
    private record Order(String sku, int quantity, int unitCents) {
    }

    /**
     * Generates {@code pricing.Discount<percent>} with {@code static int apply(int cents)} that
     * returns {@code cents * percent / 100} (integer division, like the bytecode {@code idiv}).
     */
    private static MethodHandle generateDiscountRule(int percent) throws Exception {
        String name = "pricing.Discount" + percent;
        byte[] bytes = ClassFile.of().build(ClassDesc.of(name), cb -> cb
                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL)
                .withMethodBody("apply", MethodTypeDesc.of(CD_int, CD_int), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .iload(0)          // cents
                        .ldc(percent)      // constant from the configuration
                        .imul()
                        .ldc(100)
                        .idiv()
                        .ireturn()));
        // Define the class in a throw-away loader and look the method up as a MethodHandle.
        Class<?> rule = new ClassLoader(PricingPipelineIntegrationTest.class.getClassLoader()) {
            Class<?> define() {
                return defineClass(name, bytes, 0, bytes.length);
            }
        }.define();
        return MethodHandles.publicLookup().findStatic(rule, "apply", MethodType.methodType(int.class, int.class));
    }

    private static int price(MethodHandle rule, Order order) {
        try {
            return (int) rule.invokeExact(order.quantity() * order.unitCents());
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    @Test
    void generatedRuleBatchesAndRunningTotals() throws Exception {
        MethodHandle ninetyPercent = generateDiscountRule(90); // 10 % off
        SynchronizedCounter audited = new SynchronizedCounter();
        List<Order> orders = List.of(
                new Order("pen", 10, 100), new Order("book", 1, 2_000), new Order("bag", 2, 3_000),
                new Order("ink", 5, 200), new Order("lamp", 1, 5_000));

        List<Integer> runningRevenue = orders.stream()
                .gather(Gatherers.windowFixed(2))                       // batches of 2 orders
                .gather(Gatherers.mapConcurrent(2, batch -> {           // price batches on virtual threads
                    audited.increment();                                // synchronized, no pinning (JEP 491)
                    return batch.stream().mapToInt(o -> price(ninetyPercent, o)).sum();
                }))
                .gather(Gatherers.scan(() -> 0, Integer::sum))          // revenue so far, per batch
                .toList();

        // batch 1: (1000 + 2000) * 0.9 = 2700; batch 2: (6000 + 1000) * 0.9 = 6300; batch 3: 4500
        assertEquals(List.of(2_700, 9_000, 13_500), runningRevenue);
        assertEquals(3, audited.value(), "one audit entry per batch");
    }

    @Test
    void customGatherersCleanTheInputBeforePricing() throws Exception {
        MethodHandle half = generateDiscountRule(50);
        // A feed with a duplicate SKU and an END marker followed by garbage.
        Stream<Order> feed = Stream.of(
                new Order("pen", 1, 100), new Order("pen", 9, 999), new Order("cup", 2, 400),
                new Order("END", 0, 0), new Order("junk", 1, 1));
        Map<String, Integer> priced = new TreeMap<>();
        feed.gather(GatherersExample.takeUntilInclusive(o -> !o.sku().equals("END")))
                .gather(GatherersExample.distinctBy(Order::sku))
                .filter(o -> !o.sku().equals("END"))
                .forEach(o -> priced.put(o.sku(), price(half, o)));
        assertEquals(Map.of("cup", 400, "pen", 50), priced);
    }

    @Test
    void generatedClassCanBeInspectedAndTrimmedLikeAnyOther() {
        // The same API reads what it wrote: useful in build tools that post-process classes.
        byte[] calculator = ClassFileApiExample.buildCalculatorClass();
        List<String> before = ClassFileApiExample.methodsOf(calculator);
        List<String> after = ClassFileApiExample.methodsOf(ClassFileApiExample.dropMethod(calculator, "add"));
        assertEquals(before.size() - 1, after.size());
        assertTrue(after.stream().noneMatch(m -> m.startsWith("add ")));
    }
}
