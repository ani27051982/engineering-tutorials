package com.tutorials.java8.comparators;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Comparator combinators (JEP 109, Standard in Java 8): building comparators from key extractors
 * instead of writing {@code compare} by hand.
 *
 * <p>Static factories: {@code Comparator.comparing(keyExtractor)}, {@code comparingInt/Long/Double}
 * (no boxing), {@code naturalOrder()}, {@code reverseOrder()}, {@code nullsFirst(c)},
 * {@code nullsLast(c)}. Default methods: {@code thenComparing(...)}, {@code reversed()}. Also
 * {@code Map.Entry.comparingByKey()/comparingByValue()}.
 *
 * <p><strong>Why:</strong> hand-written comparators are a classic source of bugs: subtracting ints
 * ({@code a - b}) overflows, multi-key logic gets nested ifs, and null handling is forgotten.
 * Combinators make the intent readable: "by department, then by salary descending, then by name".
 *
 * <p>Gotcha: {@code reversed()} reverses <em>everything before it</em> in the chain. To reverse
 * only one key, pass a reversed comparator to that key:
 * {@code thenComparing(Employee::getSalary, Comparator.reverseOrder())}.
 *
 * @author Animesh Kumar Dubey
 */
public final class ComparatorExample {

    private ComparatorExample() {
    }

    /** An employee with a department that may be null (not yet assigned). */
    public static final class Employee {
        private final String name;
        private final String department;
        private final int salary;

        /**
         * Creates an employee.
         *
         * @param name name
         * @param department department, or null if unassigned
         * @param salary salary
         */
        public Employee(String name, String department, int salary) {
            this.name = name;
            this.department = department;
            this.salary = salary;
        }

        /** @return the name */
        public String getName() {
            return name;
        }

        /** @return the department, possibly null */
        public String getDepartment() {
            return department;
        }

        /** @return the salary */
        public int getSalary() {
            return salary;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * Sample staff used by the demo and the tests.
     *
     * @return five employees, one without a department
     */
    public static List<Employee> staff() {
        return Arrays.asList(
                new Employee("Mia", "eng", 120),
                new Employee("Ola", "ops", 90),
                new Employee("Ben", "eng", 120),
                new Employee("Zed", null, 70),
                new Employee("Ann", "eng", 150));
    }

    /**
     * Department (nulls last), then salary descending, then name.
     *
     * @param people the employees (not modified)
     * @return a sorted copy
     */
    public static List<Employee> byDeptThenSalaryDescThenName(List<Employee> people) {
        Comparator<Employee> c = Comparator
                .comparing(Employee::getDepartment, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Employee::getSalary, Comparator.reverseOrder()) // only this key reversed
                .thenComparing(Employee::getName);
        List<Employee> copy = new ArrayList<>(people);
        copy.sort(c);
        return copy;
    }

    /**
     * comparingInt avoids boxing; reversed() flips the whole comparator.
     *
     * @param people the employees (not modified)
     * @return names sorted by salary, highest first (ties keep input order: List.sort is stable)
     */
    public static List<Employee> bySalaryDescending(List<Employee> people) {
        List<Employee> copy = new ArrayList<>(people);
        copy.sort(Comparator.comparingInt(Employee::getSalary).reversed());
        return copy;
    }

    /**
     * Why not {@code (a, b) -> a - b}: it overflows for large values of opposite sign.
     *
     * @return the sign of the subtraction comparator and of Integer.compare for MIN_VALUE vs 1
     */
    public static String subtractionOverflow() {
        Comparator<Integer> broken = (a, b) -> a - b;
        Comparator<Integer> correct = Comparator.naturalOrder();
        int brokenSign = Integer.signum(broken.compare(Integer.MIN_VALUE, 1));
        int correctSign = Integer.signum(correct.compare(Integer.MIN_VALUE, 1));
        return "MIN_VALUE vs 1: subtraction says " + brokenSign + " (wrong), naturalOrder says " + correctSign;
    }

    /**
     * Map.Entry.comparingByValue to sort map entries, e.g. a leaderboard.
     *
     * @param scores name to score
     * @return entries ordered by score descending, then name
     */
    public static Map<String, Integer> leaderboard(Map<String, Integer> scores) {
        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (a, b) -> a, LinkedHashMap::new)); // LinkedHashMap keeps the sorted order
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Comparator combinators (JEP 109, Standard in Java 8) ==");
        out.println("dept (nulls last), salary desc, name: " + byDeptThenSalaryDescThenName(staff()));
        out.println("comparingInt(salary).reversed():      " + bySalaryDescending(staff()));
        out.println(subtractionOverflow());
        Map<String, Integer> scores = new LinkedHashMap<>();
        scores.put("dana", 7);
        scores.put("ari", 9);
        scores.put("cy", 7);
        out.println("leaderboard: " + leaderboard(scores));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
