package com.tutorials.java11.removals;

import java.io.PrintStream;
import java.util.List;
import java.util.Optional;

/**
 * What Java 11 took away or put on notice, checked at run time.
 *
 * <ul>
 *   <li><b>JEP 320, Java EE and CORBA modules removed</b>: {@code java.xml.ws} (JAX-WS),
 *       {@code java.xml.bind} (JAXB), {@code java.activation}, {@code java.xml.ws.annotation}
 *       ({@code javax.annotation.*}), {@code java.corba}, {@code java.transaction} and the
 *       aggregator {@code java.se.ee}. They were deprecated in Java 9. Code that used them must
 *       now add the libraries from Maven (Jakarta EE artifacts such as
 *       {@code jakarta.xml.bind:jakarta.xml.bind-api}; versions 2.3.x keep the {@code javax}
 *       package names, 3.0 and later use {@code jakarta}). The tools {@code wsgen}, {@code wsimport},
 *       {@code xjc}, {@code schemagen}, {@code idlj}, {@code orbd} went too.
 *       Note: {@code javax.transaction.xa} stayed, in the new {@code java.transaction.xa} module.</li>
 *   <li><b>JEP 335, Nashorn deprecated for removal</b>: the JavaScript engine module
 *       {@code jdk.scripting.nashorn} still works in 11 but is {@code @Deprecated(forRemoval=true)}
 *       (it was removed in Java 15).</li>
 *   <li><b>JEP 336, Pack200 deprecated for removal</b>: {@code java.util.jar.Pack200} and the
 *       {@code pack200}/{@code unpack200} tools (removed in Java 14).</li>
 * </ul>
 * Also gone in 11: {@code Thread.destroy()} and {@code Thread.stop(Throwable)}, the JavaFX that
 * Oracle JDK 8 bundled (now the separate OpenJFX project) and the Java Web Start / applet support.
 *
 * <p>Status: removals and deprecations (JEP 320, 335, 336).
 *
 * @author Animesh Kumar Dubey
 */
public final class RemovalsExample {

    /** Classes that lived in the removed Java EE / CORBA modules. */
    public static final List<String> REMOVED_CLASSES = List.of(
            "javax.xml.bind.JAXBContext",    // java.xml.bind
            "javax.xml.ws.Service",          // java.xml.ws
            "javax.activation.DataHandler",  // java.activation
            "javax.annotation.PostConstruct", // java.xml.ws.annotation
            "org.omg.CORBA.ORB",             // java.corba
            "javax.transaction.UserTransaction"); // java.transaction

    private RemovalsExample() {
    }

    /** True when the class can be loaded by the platform (no extra jars on the class path). */
    public static boolean isAvailable(String className) {
        try {
            Class.forName(className, false, ClassLoader.getPlatformClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** True when a module with this name is part of the running JDK image. */
    public static boolean hasModule(String moduleName) {
        return ModuleLayer.boot().findModule(moduleName).isPresent()
                || java.lang.module.ModuleFinder.ofSystem().find(moduleName).isPresent();
    }

    /**
     * Reads {@code @Deprecated(forRemoval=...)} from a JDK module, e.g. Nashorn's.
     *
     * @return the annotation's forRemoval flag, or empty when the module is missing or not deprecated
     */
    public static Optional<Boolean> moduleDeprecatedForRemoval(String moduleName) {
        return ModuleLayer.boot().findModule(moduleName)
                .map(module -> module.getAnnotation(Deprecated.class))
                .map(Deprecated::forRemoval);
    }

    /** Reads {@code @Deprecated(forRemoval=...)} from a JDK class, e.g. Pack200. */
    public static Optional<Boolean> classDeprecatedForRemoval(String className) {
        try {
            Deprecated deprecated = Class.forName(className).getAnnotation(Deprecated.class);
            return Optional.ofNullable(deprecated).map(Deprecated::forRemoval);
        } catch (ClassNotFoundException e) {
            return Optional.empty();
        }
    }

    /** Prints the walkthrough; deterministic for a given JDK version. */
    public static void demo(PrintStream out) {
        out.println("[REMOVED / DEPRECATED in Java 11, JEP 320/335/336]");
        for (String name : REMOVED_CLASSES) {
            out.println(name + " available: " + isAvailable(name));
        }
        out.println("javax.transaction.xa.XAResource available: " + isAvailable("javax.transaction.xa.XAResource")
                + " (kept, module java.transaction.xa)");
        out.println("module java.xml.bind present: " + hasModule("java.xml.bind"));
        out.println("module jdk.scripting.nashorn deprecated forRemoval: "
                + moduleDeprecatedForRemoval("jdk.scripting.nashorn").map(String::valueOf).orElse("module missing"));
        out.println("java.util.jar.Pack200 deprecated forRemoval: "
                + classDeprecatedForRemoval("java.util.jar.Pack200").map(String::valueOf).orElse("class missing"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
