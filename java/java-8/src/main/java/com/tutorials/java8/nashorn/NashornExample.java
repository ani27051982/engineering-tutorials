package com.tutorials.java8.nashorn;

import java.io.PrintStream;
import java.util.function.Function;
import javax.script.Invocable;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;

/**
 * Nashorn JavaScript engine (JEP 174, Standard in Java 8; deprecated in Java 11 by JEP 335 and
 * removed in Java 15 by JEP 372).
 *
 * <p>Nashorn replaced the old Rhino engine behind the standard {@code javax.script} (JSR 223) API.
 * You ask {@link ScriptEngineManager} for an engine by name, evaluate scripts, pass Java objects
 * in, and can even make a script implement a Java interface via {@link Invocable#getInterface}.
 *
 * <p><strong>Today:</strong> do not start new work on Nashorn. On Java 15+ the engine is gone
 * ({@code getEngineByName("nashorn")} returns {@code null}); the standalone
 * {@code org.openjdk.nashorn:nashorn-core} library or GraalJS are the replacements. This class is
 * therefore written defensively: every method copes with a missing engine, and the tests only
 * run the script parts when the engine is present (it always is on JDK 8).
 *
 * @author Animesh Kumar Dubey
 */
public final class NashornExample {

    private NashornExample() {
    }

    /**
     * Looks up the engine; null when this JDK has no Nashorn.
     *
     * @return the engine or null
     */
    public static ScriptEngine engine() {
        return new ScriptEngineManager().getEngineByName("nashorn");
    }

    /**
     * Whether the engine exists on this JDK.
     *
     * @return true on JDK 8 to 14
     */
    public static boolean isAvailable() {
        return engine() != null;
    }

    /**
     * Evaluates an arithmetic script and returns the number as a long.
     *
     * @param script JavaScript source producing a number
     * @return the numeric result
     * @throws ScriptException if the script is invalid
     * @throws IllegalStateException if Nashorn is not available
     */
    public static long evalNumber(String script) throws ScriptException {
        ScriptEngine js = requireEngine();
        // Nashorn may return Integer or Double depending on the value; Number covers both.
        Object result = js.eval(script);
        return ((Number) result).longValue();
    }

    /**
     * Passes a Java value into the script through a binding.
     *
     * @param name a name to greet
     * @return the script's greeting
     * @throws ScriptException if the script is invalid
     */
    public static String greetFromScript(String name) throws ScriptException {
        ScriptEngine js = requireEngine();
        js.put("who", name); // visible to the script as a global variable
        return String.valueOf(js.eval("'Hello, ' + who.toUpperCase() + ' from JavaScript'"));
    }

    /**
     * Makes a JavaScript function implement a Java functional interface.
     *
     * @return a Function implemented in JavaScript that doubles its input
     * @throws ScriptException if the script is invalid
     */
    @SuppressWarnings("unchecked")
    public static Function<Object, Object> scriptFunction() throws ScriptException {
        ScriptEngine js = requireEngine();
        js.eval("function apply(x) { return x * 2; }");
        return ((Invocable) js).getInterface(Function.class);
    }

    private static ScriptEngine requireEngine() {
        ScriptEngine js = engine();
        if (js == null) {
            throw new IllegalStateException("Nashorn is not available on this JDK (removed in Java 15)");
        }
        return js;
    }

    /** Prints the walkthrough; deterministic on JDK 8 (the version this module is built for). */
    public static void demo(PrintStream out) {
        out.println("== Nashorn JavaScript engine (JEP 174, Java 8; deprecated 11, removed 15) ==");
        if (!isAvailable()) {
            out.println("Nashorn not available on this JDK");
            return;
        }
        try {
            out.println("eval(\"6 * 7\") = " + evalNumber("6 * 7"));
            out.println(greetFromScript("duke"));
            Object doubled = scriptFunction().apply(21);
            out.println("JavaScript implementing java.util.function.Function: apply(21) = " + ((Number) doubled).longValue());
        } catch (ScriptException e) {
            out.println("script error: " + e.getMessage());
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
