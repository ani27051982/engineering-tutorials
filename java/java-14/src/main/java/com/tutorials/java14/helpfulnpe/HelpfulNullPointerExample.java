package com.tutorials.java14.helpfulnpe;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;

/**
 * Helpful NullPointerExceptions (JEP 358, Java 14): the JVM explains WHICH reference was null.
 *
 * <p>Before Java 14 an NPE in {@code a.b.c.d = 1;} said only "NullPointerException" plus a line
 * number, and you had to guess whether {@code a}, {@code a.b} or {@code a.b.c} was null. JEP 358
 * makes the JVM analyse the bytecode that failed and produce a message such as
 * <pre>Cannot read field "name" because "order.customer" is null</pre>
 * The message has two parts: the action that failed ("Cannot read field", "Cannot invoke",
 * "Cannot load from int array", "Cannot assign field", ...) and the null expression ("because
 * ... is null").
 *
 * <p><b>Off by default in Java 14.</b> Turn it on with
 * {@code -XX:+ShowCodeDetailsInExceptionMessages} (this module's surefire configuration does).
 * Java 15 switched it on by default. A few more details:
 * <ul>
 *   <li>The message is computed lazily, only when {@code getMessage()} is called, so there is no
 *       cost for NPEs that are caught and ignored.</li>
 *   <li>Local variable and parameter names appear only if the class was compiled with debug
 *       information ({@code javac -g}, which Maven does by default); otherwise the message says
 *       {@code "<local1>"}.</li>
 *   <li>NPEs created by code ({@code new NullPointerException()},
 *       {@code Objects.requireNonNull}) keep their own message; only JVM-raised NPEs are explained.</li>
 * </ul>
 *
 * <p>Status: JVM feature (JEP 358), no new API; flag-controlled in Java 14.
 *
 * @author Animesh Kumar Dubey
 */
public final class HelpfulNullPointerExample {

    /** The JVM flag that switches the detailed messages on or off. */
    public static final String FLAG = "ShowCodeDetailsInExceptionMessages";

    private HelpfulNullPointerExample() {
    }

    /**
     * A customer whose fields may be null, to produce NPEs on purpose.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Customer {
        /** Display name; may be null. */
        public String name;

        /** Creates a customer with the given (possibly null) name. */
        public Customer(String name) {
            this.name = name;
        }

        /** Returns a nickname; always null here, to show "the return value of ... is null". */
        public String nickname() {
            return null;
        }
    }

    /**
     * An order that may have no customer.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Order {
        /** The customer; may be null. */
        public Customer customer;

        /** Creates an order for the given (possibly null) customer. */
        public Order(Customer customer) {
            this.customer = customer;
        }
    }

    /** Reads a field through a chain: the message names the null link {@code order.customer}. */
    public static String customerName(Order order) {
        return order.customer.name;
    }

    /** Calls a method on a method's null result: the message names the method that returned null. */
    public static int nicknameLength(Customer customer) {
        return customer.nickname().length();
    }

    /** Reads from a null array: "Cannot load from int array". */
    public static int first(int[] values) {
        return values[0];
    }

    /** Writes a field of a null object: "Cannot assign field". */
    public static void rename(Customer customer, String name) {
        customer.name = name;
    }

    /** Auto-unboxing a null Integer: the hidden call to intValue() is named. */
    public static int unbox(Integer boxed) {
        return boxed; // compiles to boxed.intValue()
    }

    /**
     * Runs {@code action} and returns the message of the NullPointerException it throws.
     *
     * @return the message, or the text "null message" when the JVM gave none (flag off)
     * @throws IllegalStateException if the action did not throw an NPE
     */
    public static String messageOf(Runnable action) {
        try {
            action.run();
        } catch (NullPointerException e) {
            String message = e.getMessage(); // computed lazily, right here
            return message == null ? "null message" : message;
        }
        throw new IllegalStateException("expected a NullPointerException");
    }

    /**
     * Whether this JVM runs with helpful NPE messages, read through the HotSpot diagnostic MXBean
     * (the same value {@code -XX:+PrintFlagsFinal} would show).
     */
    public static boolean helpfulMessagesEnabled() {
        HotSpotDiagnosticMXBean hotspot = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        return Boolean.parseBoolean(hotspot.getVMOption(FLAG).getValue());
    }

    /**
     * Prints the walkthrough. Deterministic for a given flag setting: the regression suite runs
     * with the flag on (see pom.xml), so the golden file holds the detailed messages.
     */
    public static void demo(PrintStream out) {
        out.println("[JVM feature in Java 14, JEP 358] helpful NullPointerException messages");
        out.println(FLAG + " = " + helpfulMessagesEnabled() + " (off by default in 14, on from 15)");
        out.println("order.customer.name       -> " + messageOf(() -> customerName(new Order(null))));
        out.println("customer.nickname().length() -> " + messageOf(() -> nicknameLength(new Customer("Ada"))));
        out.println("values[0]                 -> " + messageOf(() -> first(null)));
        out.println("customer.name = ...       -> " + messageOf(() -> rename(null, "Bob")));
        out.println("int i = (Integer) null    -> " + messageOf(() -> unbox(null)));
        out.println("explicit requireNonNull   -> " + messageOf(() -> java.util.Objects.requireNonNull(null, "order id")));
    }

    /** Runs the demo; start it with {@code java -XX:+ShowCodeDetailsInExceptionMessages ...} on JDK 14. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
