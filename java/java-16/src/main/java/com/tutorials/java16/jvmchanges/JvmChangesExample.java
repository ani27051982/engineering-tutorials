package com.tutorials.java16.jvmchanges;

import java.io.PrintStream;
import java.lang.module.ModuleFinder;
import java.util.Optional;
import java.util.spi.ToolProvider;

/**
 * JVM, tooling and incubator changes in Java 16, checked at run time where that is reliable.
 *
 * <ul>
 *   <li><b>Packaging tool, jpackage (JEP 392)</b>: standard (was incubating in 14/15). Builds native
 *       installers (deb/rpm, msi/exe, pkg/dmg) or an app image with a bundled runtime. It is also
 *       available in-process through {@link ToolProvider#findFirst(String)} as "jpackage".</li>
 *   <li><b>Vector API (JEP 338, first incubator)</b>: module {@code jdk.incubator.vector}, SIMD
 *       computations that compile to vector instructions. Needs {@code --add-modules
 *       jdk.incubator.vector}; its API changed in every incubator round, so no code here.</li>
 *   <li><b>Foreign Linker API (JEP 389, incubator)</b> and <b>Foreign-Memory Access API (JEP 393,
 *       third incubator)</b>: module {@code jdk.incubator.foreign}, precursors of the standard
 *       {@code java.lang.foreign} (Java 22).</li>
 *   <li><b>ZGC concurrent thread-stack processing (JEP 376)</b>: ZGC pauses no longer grow with the
 *       number of threads. JVM internal, no code.</li>
 *   <li><b>Elastic Metaspace (JEP 387)</b>: unused class-metadata memory is returned to the OS
 *       sooner; JVM internal, no code.</li>
 *   <li><b>Alpine Linux (musl) port (JEP 386)</b> and <b>Windows/AArch64 port (JEP 388)</b>: new
 *       platforms; no code impact.</li>
 *   <li><b>C++14 in the JDK source (JEP 347)</b>, <b>Git (JEP 357)</b> and <b>GitHub (JEP 369)</b>
 *       for OpenJDK development: affect JDK contributors only.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmChangesExample {

    private JvmChangesExample() {
    }

    /**
     * Checks whether a module ships with the running JDK image.
     *
     * @param moduleName module name
     * @return true if present (resolved or not)
     */
    public static boolean systemModulePresent(String moduleName) {
        return ModuleFinder.ofSystem().find(moduleName).isPresent();
    }

    /**
     * Looks up a JDK tool that can be run in-process.
     *
     * @param name tool name such as "jpackage" or "javac"
     * @return the tool, if this runtime contains it
     */
    public static Optional<ToolProvider> tool(String name) {
        return ToolProvider.findFirst(name);
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== JVM, tooling and incubator changes in Java 16 ==");
        out.println("module jdk.jpackage present           = " + systemModulePresent("jdk.jpackage"));
        out.println("[INCUBATOR in Java 16, JEP 338] module jdk.incubator.vector present  = "
                + systemModulePresent("jdk.incubator.vector"));
        out.println("[INCUBATOR in Java 16, JEP 389/393] module jdk.incubator.foreign present = "
                + systemModulePresent("jdk.incubator.foreign"));
        out.println("ToolProvider \"javac\" available        = " + tool("javac").isPresent());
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
