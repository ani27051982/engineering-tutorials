package com.tutorials.java16.proxies;

import java.io.PrintStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link InvocationHandler#invokeDefault(Object, Method, Object...)} (STANDARD API, new in Java 16).
 *
 * <p>A dynamic proxy routes EVERY interface method, default methods included, to its
 * {@link InvocationHandler}. Before Java 16 a handler that wanted the interface's own default
 * implementation had to use fragile tricks ({@code MethodHandles.privateLookupIn} +
 * {@code unreflectSpecial}, which differed between Java 8 and 9+). Java 16 adds the static helper
 * {@code InvocationHandler.invokeDefault(proxy, method, args)}, which simply calls the default
 * method on the proxy instance.
 *
 * <p>Typical use: proxies that implement only the abstract methods (repositories, HTTP clients
 * generated from an interface) while default methods keep their convenience logic.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProxiesExample {

    private ProxiesExample() {
    }

    /** An interface with one abstract method and two default methods. */
    public interface Greeter {
        /**
         * The name to greet; implemented by the proxy's handler.
         *
         * @return a name
         */
        String name();

        /**
         * Default method that builds on the abstract one.
         *
         * @return a greeting
         */
        default String greet() {
            return "Hello, " + name() + "!";
        }

        /**
         * Default method with a parameter.
         *
         * @param times how often
         * @return the greeting repeated
         */
        default String greetTimes(int times) {
            return String.join(" ", java.util.Collections.nCopies(times, greet()));
        }
    }

    /**
     * Creates a Greeter proxy: abstract methods are answered by the handler, default methods run
     * their own code via invokeDefault. Every call is recorded in {@code log}.
     *
     * @param name the name the proxy returns from {@link Greeter#name()}
     * @param log  receives one entry per intercepted call
     * @return the proxy
     */
    public static Greeter loggingGreeter(String name, List<String> log) {
        InvocationHandler handler = (proxy, method, args) -> {
            log.add(method.getName());
            if (method.isDefault()) {
                // New in 16: run the interface's default implementation on this proxy. Calls it
                // makes (here: name()) come back through this handler, so they are logged too.
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            if (method.getName().equals("name")) {
                return name;
            }
            // Object methods (toString, equals, hashCode) also arrive here.
            if (method.getName().equals("toString")) {
                return "GreeterProxy[" + name + "]";
            }
            throw new UnsupportedOperationException(method.getName());
        };
        return (Greeter) Proxy.newProxyInstance(Greeter.class.getClassLoader(), new Class<?>[]{Greeter.class}, handler);
    }

    /**
     * Calls a method that is NOT a default method through invokeDefault, which is an error.
     *
     * @return the exception type thrown
     */
    public static String invokeDefaultOnAbstractMethod() {
        List<String> log = new ArrayList<>();
        Greeter greeter = loggingGreeter("x", log);
        try {
            InvocationHandler.invokeDefault(greeter, Greeter.class.getMethod("name"));
            return "no exception";
        } catch (IllegalArgumentException e) {
            return "IllegalArgumentException";
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== InvocationHandler.invokeDefault (Java 16) ==");
        List<String> log = new ArrayList<>();
        Greeter greeter = loggingGreeter("Duke", log);
        out.println("greeter.greet()          = " + greeter.greet());
        out.println("calls seen by handler    = " + log);
        log.clear();
        out.println("greeter.greetTimes(2)    = " + greeter.greetTimes(2));
        out.println("calls seen by handler    = " + log);
        out.println("greeter.toString()       = " + greeter);
        out.println("invokeDefault on abstract name() -> " + invokeDefaultOnAbstractMethod());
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
