package com.tutorials.java8.parameternames;

import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;

/**
 * Access to parameter names at runtime (JEP 118, Standard in Java 8).
 *
 * <p>Java 8 adds {@link java.lang.reflect.Parameter} and {@code Executable.getParameters()}.
 * By default javac does <em>not</em> store parameter names in class files (to keep them small),
 * so reflection reports {@code arg0, arg1, ...}. Compile with {@code javac -parameters} and the
 * real names are kept; {@link Parameter#isNamePresent()} tells you which case you are in.
 *
 * <p><strong>Who uses it:</strong> frameworks that bind by name: Spring MVC
 * ({@code @RequestParam} without a name), Jackson's {@code ParameterNamesModule} for constructor
 * binding, JAX-RS, dependency injection containers. This module's {@code pom.xml} passes
 * {@code -parameters}, so the names below are real.
 *
 * @author Animesh Kumar Dubey
 */
public final class ParameterNamesExample {

    private ParameterNamesExample() {
    }

    /**
     * A method whose parameter names we read back.
     *
     * @param customerId the customer
     * @param amountCents the amount in cents
     * @param express whether to ship express
     * @return a summary line
     */
    public static String placeOrder(String customerId, long amountCents, boolean express) {
        return customerId + ":" + amountCents + (express ? ":express" : "");
    }

    /**
     * Describes every parameter of {@link #placeOrder}: name, type and whether the real name
     * was compiled in.
     *
     * @return "type name (namePresent=...)" per parameter
     * @throws NoSuchMethodException never (the method exists)
     */
    public static List<String> describePlaceOrder() throws NoSuchMethodException {
        Method m = ParameterNamesExample.class.getMethod("placeOrder", String.class, long.class, boolean.class);
        List<String> out = new ArrayList<>();
        for (Parameter p : m.getParameters()) {
            out.add(p.getType().getSimpleName() + " " + p.getName() + " (namePresent=" + p.isNamePresent() + ")");
        }
        return out;
    }

    /**
     * A tiny "framework" that calls a method by matching argument names, as web frameworks do
     * with query parameters.
     *
     * @param args name=value pairs such as "express=true"
     * @return the result of calling placeOrder with the arguments bound by name
     * @throws ReflectiveOperationException if binding or invocation fails
     */
    public static String invokeByName(String... args) throws ReflectiveOperationException {
        Method m = ParameterNamesExample.class.getMethod("placeOrder", String.class, long.class, boolean.class);
        Parameter[] params = m.getParameters();
        Object[] values = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
            String raw = find(args, params[i].getName());
            Class<?> type = params[i].getType();
            if (type == long.class) {
                values[i] = Long.parseLong(raw);
            } else if (type == boolean.class) {
                values[i] = Boolean.parseBoolean(raw);
            } else {
                values[i] = raw;
            }
        }
        return (String) m.invoke(null, values);
    }

    /** Finds "name=value" in the arguments; the order of the arguments does not matter. */
    private static String find(String[] args, String name) {
        for (String a : args) {
            if (a.startsWith(name + "=")) {
                return a.substring(name.length() + 1);
            }
        }
        throw new IllegalArgumentException("missing argument '" + name + "'");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Parameter names at runtime (JEP 118, Standard in Java 8; compiled with -parameters) ==");
        try {
            for (String line : describePlaceOrder()) {
                out.println("  " + line);
            }
            out.println("bound by name (any order): "
                    + invokeByName("express=true", "amountCents=1999", "customerId=c-7"));
        } catch (ReflectiveOperationException e) {
            out.println("unexpected: " + e);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
