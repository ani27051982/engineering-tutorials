package com.tutorials.java14.records;

import java.io.PrintStream;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Records, FIRST PREVIEW (JEP 359, Java 14). Compile and run with {@code --enable-preview} on
 * JDK 14 exactly.
 *
 * <p>A record is a transparent carrier for a fixed set of values. From the header
 * {@code record Point(int x, int y)} the compiler generates:
 * <ul>
 *   <li>a {@code private final} field per component,</li>
 *   <li>a public <i>canonical constructor</i> {@code Point(int x, int y)} that assigns them,</li>
 *   <li>a public accessor per component, named like the component: {@code x()}, not
 *       {@code getX()},</li>
 *   <li>{@code equals}, {@code hashCode} and {@code toString} based on ALL components
 *       ({@code Point[x=1, y=2]}).</li>
 * </ul>
 * Rules (JEP 359): a record is implicitly final and extends {@code java.lang.Record} (it cannot
 * extend anything else); it may implement interfaces; it cannot declare instance fields other
 * than its components (static fields and any methods are fine); a nested record is implicitly
 * static; records may also be declared locally inside a method. The <i>compact canonical
 * constructor</i> {@code public Range { ... }} has no parameter list: it validates or normalises
 * the parameters, and the fields are assigned from them automatically at the end.
 *
 * <p>Status: Preview (JEP 359, 1st preview in Java 14; 2nd preview in 15 (JEP 384); standard in
 * 16 (JEP 395)). The reflection methods {@code Class.isRecord()} and
 * {@code Class.getRecordComponents()} belong to the preview and are marked deprecated for removal
 * in 14, hence the {@code @SuppressWarnings("removal")} below.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordsExample {

    private RecordsExample() {
    }

    /**
     * The minimal record: the header is the whole declaration.
     *
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @author Animesh Kumar Dubey
     */
    public record Point(int x, int y) {

        /** Static fields are allowed (instance fields other than components are not). */
        public static final Point ORIGIN = new Point(0, 0);

        /** Ordinary methods can use the component fields directly. */
        public int manhattanDistance(Point other) {
            return Math.abs(x - other.x) + Math.abs(y - other.y);
        }
    }

    /**
     * A compact canonical constructor that validates and normalises.
     *
     * @param lo lower bound (inclusive)
     * @param hi upper bound (inclusive)
     * @author Animesh Kumar Dubey
     */
    public record Range(int lo, int hi) {

        /**
         * Compact constructor: no parameter list, no field assignments. It runs before the
         * implicit {@code this.lo = lo; this.hi = hi;}.
         *
         * @throws IllegalArgumentException when lo is greater than hi
         */
        public Range {
            if (lo > hi) {
                throw new IllegalArgumentException(String.format("(%d,%d)", lo, hi));
            }
        }

        /** Number of integers in the range. */
        public int length() {
            return hi - lo + 1;
        }
    }

    /**
     * Defensive copying in the compact constructor: reassigning the PARAMETER changes what the
     * field receives, so the record holds an unmodifiable copy and stays immutable.
     *
     * @param owner who the basket belongs to
     * @param items the items (copied)
     * @author Animesh Kumar Dubey
     */
    public record Basket(String owner, List<String> items) {

        /** Copies the list; {@code List.copyOf} also rejects null elements. */
        public Basket {
            items = List.copyOf(items);
        }
    }

    /**
     * A record implementing an interface, with an explicit accessor. An explicitly declared
     * accessor must be public and return exactly the component type.
     *
     * @param name employee name
     * @param salary yearly salary
     * @author Animesh Kumar Dubey
     */
    public record Employee(String name, int salary) implements Comparable<Employee> {

        /**
         * Explicit accessor: here it only documents, it returns the field unchanged (keep it that
         * way: callers expect an accessor to return exactly the component). No {@code @Override}:
         * the JEP 359 rules of Java 14 do not mention it for accessors, so it is left out to stay
         * within the first preview's rules.
         */
        public String name() {
            return name;
        }

        /** Natural order: by salary, then name. */
        @Override
        public int compareTo(Employee other) {
            return Comparator.comparingInt(Employee::salary).thenComparing(Employee::name).compare(this, other);
        }
    }

    /**
     * A LOCAL record: declared inside the method that needs it, as a named tuple for an
     * intermediate result (here: department and its headcount). Local records are implicitly static,
     * so they cannot use the method's local variables.
     */
    public static List<String> headcounts(Map<String, List<String>> departments) {
        record Headcount(String department, int people) {
        }
        List<Headcount> counts = new ArrayList<>();
        new TreeMap<>(departments).forEach((dept, names) -> counts.add(new Headcount(dept, names.size())));
        counts.sort(Comparator.comparingInt(Headcount::people).reversed().thenComparing(Headcount::department));
        List<String> lines = new ArrayList<>();
        for (Headcount count : counts) {
            lines.add(count.toString());
        }
        return lines;
    }

    /** Lists a record class's components as "name:type" via the reflection API added with records. */
    @SuppressWarnings("removal") // isRecord/getRecordComponents are preview APIs, deprecated for removal in 14
    public static List<String> components(Class<?> type) {
        List<String> result = new ArrayList<>();
        if (!type.isRecord()) {
            return result;
        }
        for (RecordComponent component : type.getRecordComponents()) {
            result.add(component.getName() + ":" + component.getType().getSimpleName());
        }
        return result;
    }

    /** True when {@code type} was declared as a record. */
    @SuppressWarnings("removal") // Class.isRecord is a preview API in 14
    public static boolean isRecord(Class<?> type) {
        return type.isRecord();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 14, JEP 359] records (1st preview)");
        Point p = new Point(3, 4);
        out.println("p = " + p + ", p.x() = " + p.x() + ", distance to ORIGIN = " + p.manhattanDistance(Point.ORIGIN));
        out.println("equals by value: " + p.equals(new Point(3, 4)) + ", same hashCode: "
                + (p.hashCode() == new Point(3, 4).hashCode()));
        out.println("new Range(2, 5).length() = " + new Range(2, 5).length());
        try {
            new Range(5, 2);
        } catch (IllegalArgumentException e) {
            out.println("new Range(5, 2) rejected by the compact constructor: " + e.getMessage());
        }
        List<String> source = new ArrayList<>(List.of("tea", "milk"));
        Basket basket = new Basket("Ada", source);
        source.add("sugar"); // does not leak into the record: it holds a copy
        out.println("basket after changing the source list: " + basket);
        List<Employee> staff = new ArrayList<>(List.of(new Employee("Lin", 70), new Employee("Ana", 70), new Employee("Bo", 50)));
        staff.sort(null); // natural order from Comparable
        out.println("sorted employees: " + staff);
        out.println("local records: " + headcounts(Map.of("dev", List.of("a", "b", "c"), "ops", List.of("d"), "qa", List.of("e"))));
        out.println("Point is a record: " + isRecord(Point.class) + ", components = " + components(Point.class)
                + ", superclass = " + Point.class.getSuperclass().getName());
        out.println("String is a record: " + isRecord(String.class));
    }

    /** Runs the demo on the console: {@code java --enable-preview -cp target/classes ...}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
