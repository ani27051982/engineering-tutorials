package com.tutorials.java15.helpfulnpe;

import java.io.PrintStream;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Helpful NullPointerException messages, ON BY DEFAULT since Java 15 (JVM behaviour).
 *
 * <p>JEP 358 (Java 14) taught the JVM to describe <em>which</em> reference was null, for example
 * {@code Cannot invoke "String.length()" because "name" is null}, instead of an NPE with no
 * message. In Java 14 you had to opt in with {@code -XX:+ShowCodeDetailsInExceptionMessages};
 * Java 15 turned the flag on by default (JDK-8233014), so every application gets the better messages.
 *
 * <p>Things worth knowing:
 * <ul>
 *   <li>Only NPEs created <b>by the JVM</b> get a computed message. {@code new NullPointerException()}
 *       and {@code Objects.requireNonNull(x)} keep a null message (pass your own text instead).</li>
 *   <li>Local variable and parameter names appear only if the class was compiled with debug
 *       information ({@code javac -g}, Maven's default); otherwise you see
 *       {@code "<local1>"} or {@code "<parameter1>"}.</li>
 *   <li>The message is computed lazily, when {@code getMessage()} is first called, so the feature
 *       costs nothing for NPEs that are caught and ignored.</li>
 *   <li>Messages can include names of local variables, which is why some teams disable it
 *       ({@code -XX:-ShowCodeDetailsInExceptionMessages}) for security-sensitive logs.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class HelpfulNpeExample {

    /** A tiny object graph used to show field-chain messages. */
    public static final class Customer {
        /** May be null on purpose. */
        public String name;
    }

    /** An order whose customer may be null. */
    public static final class Order {
        /** May be null on purpose. */
        public Customer customer;
    }

    private HelpfulNpeExample() {
    }

    /**
     * Runs {@code action} and returns the message of the NPE it throws.
     *
     * @param action code that is expected to throw a NullPointerException
     * @return the exception message (possibly null)
     * @throws AssertionError if no NPE is thrown
     */
    public static String messageOf(Supplier<?> action) {
        try {
            action.get();
        } catch (NullPointerException e) {
            return e.getMessage();
        }
        throw new AssertionError("expected a NullPointerException");
    }

    /**
     * Calls a method on a null parameter.
     *
     * @param text may be null
     * @return the length
     */
    public static int lengthOf(String text) {
        return text.length(); // NPE message names the parameter "text"
    }

    /**
     * Reads an element of a null array.
     *
     * @param values may be null
     * @return the first element
     */
    public static int firstOf(int[] values) {
        return values[0]; // "Cannot load from int array because "values" is null"
    }

    /**
     * Walks a chain of fields where a middle link may be null.
     *
     * @param order an order, possibly without customer
     * @return the customer's name length
     */
    public static int customerNameLength(Order order) {
        // If order.customer is null the message says exactly that, which a plain NPE on this
        // line never could (there are three dereferences on it).
        return order.customer.name.length();
    }

    /**
     * Unboxes a null Integer.
     *
     * @param boxed may be null
     * @return the int value
     */
    public static int unbox(Integer boxed) {
        int value = boxed; // auto-unboxing calls boxed.intValue()
        return value;
    }

    /**
     * A method that returns null, to show the "return value of" message.
     *
     * @return always null
     */
    public static String findNickname() {
        return null;
    }

    /**
     * Uses the result of {@link #findNickname()} without a null check.
     *
     * @return never returns normally
     */
    public static int nicknameLength() {
        return findNickname().length();
    }

    /**
     * Prints a deterministic walkthrough of the JVM-generated messages.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Helpful NullPointerException messages (on by default since Java 15) ==");
        out.println("parameter:    " + messageOf(() -> lengthOf(null)));
        out.println("array:        " + messageOf(() -> firstOf(null)));
        out.println("field chain:  " + messageOf(() -> customerNameLength(new Order())));
        Order withNamelessCustomer = new Order();
        withNamelessCustomer.customer = new Customer();
        out.println("field chain:  " + messageOf(() -> customerNameLength(withNamelessCustomer)));
        out.println("unboxing:     " + messageOf(() -> unbox(null)));
        out.println("return value: " + messageOf(HelpfulNpeExample::nicknameLength));
        out.println("explicit new NullPointerException(): " + messageOf(() -> {
            throw new NullPointerException();
        }));
        out.println("Objects.requireNonNull(null):        " + messageOf(() -> Objects.requireNonNull(null)));
        out.println("Objects.requireNonNull(null, \"id\"):  " + messageOf(() -> Objects.requireNonNull(null, "id")));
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
