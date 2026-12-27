package com.tutorials.java17.patternswitch;

import com.tutorials.java17.sealedclasses.SealedClassesExample.Circle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Rectangle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Shape;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Square;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Pattern matching for {@code switch} (JEP 406, PREVIEW in Java 17, first preview).
 *
 * <p>{@code switch} learns to test TYPES, not just constants:
 * <pre>{@code
 * return switch (obj) {
 *     case null              -> "null";
 *     case Integer i && i > 9 -> "big " + i;      // guarded pattern (Java 17 syntax)
 *     case Integer i         -> "int " + i;
 *     case String s          -> "text " + s;
 *     default                -> "other";
 * };
 * }</pre>
 * Key ideas of this first preview:
 * <ul>
 *   <li><b>type patterns</b> in case labels, with a binding variable;</li>
 *   <li><b>guarded patterns</b> {@code case T t && condition} and <b>parenthesized patterns</b>
 *       {@code case (T t && condition)}. (Java 19 replaced {@code &&} with the keyword
 *       {@code when}, so this exact syntax only compiles on JDK 17/18 with preview.);</li>
 *   <li><b>{@code case null}</b>: a switch may handle null instead of throwing
 *       NullPointerException; {@code case null, default} combines both;</li>
 *   <li><b>exhaustiveness</b>: a pattern switch must cover every possible value. Over a sealed
 *       type, listing every permitted subtype is enough and no {@code default} is needed; the
 *       compiler re-checks this when the hierarchy changes;</li>
 *   <li><b>dominance</b>: a case that can never match because an earlier one catches all its values
 *       (e.g. {@code CharSequence} before {@code String}) is a compile-time error.</li>
 * </ul>
 * Standard in Java 21 (JEP 441), after previews in 17, 18, 19, 20.
 *
 * <p><b>PREVIEW in Java 17:</b> compile and run with {@code --enable-preview} on JDK 17 exactly.
 *
 * @author Animesh Kumar Dubey
 */
public final class PatternSwitchExample {

    private PatternSwitchExample() {
    }

    /**
     * Classifies any value, including null, with type patterns and guards.
     *
     * @param value anything
     * @return a description
     */
    public static String classify(Object value) {
        return switch (value) {
            case null -> "null";                                // no NPE: null has its own case
            case Integer i && i > 100 -> "large integer " + i;   // guard: only when the condition holds
            case Integer i -> "integer " + i;                    // must come AFTER the guarded case
            case Long l -> "long " + l;
            case (String s && s.isBlank()) -> "blank string";     // parenthesized guarded pattern
            case String s -> "string \"" + s + "\"";
            case int[] array -> "int array of length " + array.length;  // array type patterns work too
            case List<?> list -> "list of " + list.size();
            default -> "other " + value.getClass().getSimpleName();
        };
    }

    /**
     * Exhaustive switch over a sealed interface: no default branch, and adding a new permitted
     * subtype would make this method fail to compile until it is handled.
     *
     * @param shape a shape (null throws NullPointerException, as in every switch without case null)
     * @return the perimeter
     */
    public static double perimeter(Shape shape) {
        return switch (shape) {
            case Circle c -> 2 * Math.PI * c.radius();
            case Square s -> 4 * s.side();
            case Rectangle r -> 2 * (r.width() + r.height());
        };
    }

    /**
     * Guarded patterns that refine one type into several cases.
     *
     * @param shape a shape
     * @return a size category
     */
    public static String sizeOf(Shape shape) {
        return switch (shape) {
            case Circle c && c.radius() > 10 -> "big circle";
            case Circle c -> "circle";
            case Square s && s.side() > 10 -> "big square";
            case Square s -> "square";
            case Rectangle r && r.width() == r.height() -> "rectangle that is really a square";
            case Rectangle r -> "rectangle";
        };
    }

    /**
     * {@code case null, default} handles "anything else, including null" in one label.
     *
     * @param command a command name, possibly null
     * @return the action
     */
    public static String action(String command) {
        return switch (command) {
            case "start", "run" -> "starting";     // classic constant labels still work
            case "stop" -> "stopping";
            case null, default -> "ignored";       // new: null joins the default branch
        };
    }

    /**
     * A switch STATEMENT with patterns must be exhaustive too (here thanks to the total
     * {@code Object o} case, which matches everything that is left, null included).
     *
     * @param values mixed values
     * @return a short summary per value
     */
    public static List<String> summarize(Object... values) {
        String[] result = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            switch (values[i]) {
                case String s -> result[i] = "S:" + s.length();
                case Number n -> result[i] = "N:" + n.intValue();
                // total pattern: in Java 17 and 18 it matches null too (since 19 only case null does)
                case Object o -> result[i] = "O:" + (o == null ? "null" : o.getClass().getSimpleName());
            }
        }
        return Arrays.asList(result);
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Pattern matching for switch [PREVIEW in Java 17, JEP 406] ==");
        Object[] values = {null, 7, 1000, 5L, "  ", "hi", new int[3], List.of(1, 2), 2.5};
        for (Object value : values) {
            String shown = value instanceof String s ? "\"" + s + "\""
                    : value instanceof int[] a ? "int[" + a.length + "]"
                    : value instanceof Long l ? l + "L" : String.valueOf(value);
            out.println("classify(" + shown + ") = " + classify(value));
        }
        for (Shape shape : List.of(new Circle(1), new Square(2), new Rectangle(1, 2), new Rectangle(3, 3), new Circle(11))) {
            out.println(shape + ": perimeter " + String.format(Locale.ROOT, "%.2f", perimeter(shape))
                    + ", " + sizeOf(shape));
        }
        out.println("action(\"run\") = " + action("run") + ", action(null) = " + action(null)
                + ", action(\"jump\") = " + action("jump"));
        out.println("summarize(\"abc\", 4.9, 'c') = " + summarize("abc", 4.9, 'c'));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
