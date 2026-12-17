package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a tiny bean-validation style framework built from three Java 8
 * reflection features: repeating annotations (several rules per parameter), parameter names
 * (messages say "quantity", not "arg1"; needs -parameters, which the pom sets) and lambdas
 * (each rule kind maps to a Predicate).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AnnotationValidatorIntegrationTest {

    /** One rule; repeatable so a parameter can carry several. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PARAMETER)
    @Repeatable(Rules.class)
    @interface Rule {
        String value();
    }

    /** Container for repeated {@link Rule}s. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PARAMETER)
    @interface Rules {
        Rule[] value();
    }

    /** The "service" being validated. */
    static final class OrderService {
        @SuppressWarnings("unused")
        static void order(@Rule("notBlank") @Rule("lowercase") String sku,
                          @Rule("positive") @Rule("max100") Integer quantity) {
            // the body is irrelevant; the validator only reads the signature
        }
    }

    /** Maps a rule name to its check. */
    private static Predicate<Object> check(String rule) {
        switch (rule) {
            case "notBlank":
                return v -> v != null && !v.toString().trim().isEmpty();
            case "lowercase":
                return v -> v != null && v.toString().equals(v.toString().toLowerCase());
            case "positive":
                return v -> v instanceof Integer && (Integer) v > 0;
            case "max100":
                return v -> v instanceof Integer && (Integer) v <= 100;
            default:
                throw new IllegalArgumentException("unknown rule " + rule);
        }
    }

    /** Validates arguments against the method's parameter rules, returning "param: rule" violations. */
    private static List<String> validate(Method m, Object... args) {
        Parameter[] params = m.getParameters();
        return IntStream.range(0, params.length).boxed()
                .flatMap(i -> Arrays.stream(params[i].getAnnotationsByType(Rule.class))
                        .filter(r -> !check(r.value()).test(args[i]))
                        .map(r -> params[i].getName() + ": " + r.value()))
                .collect(Collectors.toList());
    }

    private static Method orderMethod() throws NoSuchMethodException {
        return OrderService.class.getDeclaredMethod("order", String.class, Integer.class);
    }

    @Test
    void validArgumentsHaveNoViolations() throws Exception {
        assertTrue(validate(orderMethod(), "pen-01", 3).isEmpty());
    }

    @Test
    void violationsNameTheParameterAndEveryFailedRule() throws Exception {
        assertEquals(Arrays.asList("sku: lowercase", "quantity: max100"), validate(orderMethod(), "PEN", 500));
        assertEquals(Arrays.asList("sku: notBlank", "sku: lowercase", "quantity: positive", "quantity: max100"),
                validate(orderMethod(), null, null));
    }

    @Test
    void repeatedRulesAreReadInSourceOrder() throws Exception {
        List<String> names = new ArrayList<>();
        for (Rule r : orderMethod().getParameters()[1].getAnnotationsByType(Rule.class)) {
            names.add(r.value());
        }
        assertEquals(Arrays.asList("positive", "max100"), names);
    }
}
