package com.tutorials.java22.preview.stringtemplates;

import static java.util.FormatProcessor.FMT;

import java.io.PrintStream;
import java.util.List;

/**
 * String templates (JEP 459, <strong>second PREVIEW in Java 22</strong>; first preview JEP 430 in Java 21): embed expressions in string
 * literals with {@code \{...}} and let a <em>template processor</em> decide how to combine them.
 *
 * <p><strong>Status warning:</strong> this feature was previewed in Java 21 and 22 and then
 * <em>withdrawn</em>: it does not exist in Java 23 or later. The code here only compiles on JDK 22
 * with {@code --enable-preview}. It is kept because it shows how previews work: they can change or
 * disappear, so never ship production code that depends on one.
 *
 * <p>The design separates the <em>template</em> (fragments + values) from the <em>processor</em>:
 * <ul>
 *   <li>{@code STR."Hello \{name}"}: plain interpolation; {@code STR} is imported automatically;</li>
 *   <li>{@code FMT."%05d\{n}"}: format specifiers before each embedded expression
 *       ({@link java.util.FormatProcessor#FMT});</li>
 *   <li>{@code RAW."..."}: no processing, gives the {@link StringTemplate} object itself;</li>
 *   <li>a custom processor via {@link StringTemplate.Processor#of} can validate or escape values,
 *       which plain concatenation can never do (the motivating SQL/JSON injection problem).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class StringTemplatesExample {

    /** Marker printed by the demo so readers know this is not standard Java. */
    public static final String STATUS = "[PREVIEW in Java 22 (second preview), JEP 459; withdrawn in Java 23]";

    /**
     * A custom processor that wraps each embedded value in single quotes and doubles any quote inside
     * it, the classic SQL-literal escaping. The fragments (written by the programmer) are trusted;
     * the values (possibly user input) are escaped.
     */
    public static final StringTemplate.Processor<String, RuntimeException> SQL_QUOTE =
            StringTemplate.Processor.of(template -> {
                StringBuilder sb = new StringBuilder();
                List<String> fragments = template.fragments();
                List<Object> values = template.values();
                // A template always has exactly one more fragment than values.
                for (int i = 0; i < values.size(); i++) {
                    sb.append(fragments.get(i));
                    sb.append('\'').append(String.valueOf(values.get(i)).replace("'", "''")).append('\'');
                }
                sb.append(fragments.get(fragments.size() - 1));
                return sb.toString();
            });

    private StringTemplatesExample() {
    }

    /**
     * Interpolates with {@code STR}; embedded expressions can be any Java expression.
     *
     * @param a first operand
     * @param b second operand
     * @return e.g. "2 + 3 = 5"
     */
    public static String sum(int a, int b) {
        return STR."\{a} + \{b} = \{a + b}";
    }

    /**
     * Formats a table row with {@code FMT}: the format specifier sits right before the expression.
     *
     * @param item item name
     * @param price unit price
     * @param qty quantity
     * @return a fixed-width row
     */
    public static String row(String item, double price, int qty) {
        return FMT."%-8s\{item}|%8.2f\{price}|%3d\{qty}";
    }

    /**
     * Builds a SQL statement with the escaping processor.
     *
     * @param user user-controlled input
     * @return the query with the value safely quoted
     */
    public static String findUser(String user) {
        return SQL_QUOTE."SELECT * FROM users WHERE name = \{user}";
    }

    /**
     * Shows that {@code RAW} keeps fragments and values apart.
     *
     * @param name a value to embed
     * @return the fragments, the values and the interpolated text
     */
    public static String rawParts(String name) {
        StringTemplate template = StringTemplate.RAW."Hi \{name}!";
        return "fragments=" + template.fragments() + " values=" + template.values()
                + " interpolate()=" + template.interpolate();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== String templates " + STATUS + " ==");
        out.println(sum(2, 3));
        out.println(row("apple", 1.5, 3));
        out.println(row("melon", 12.25, 10));
        out.println(findUser("O'Brien"));
        out.println(rawParts("Duke"));
        String name = "Duke";
        // Text blocks can be templates too.
        out.print(STR."""
                Dear \{name},
                  your total is \{3 * 7} EUR.
                """);
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
