package com.tutorials.java9.modules;

import java.io.PrintStream;
import java.lang.module.ModuleDescriptor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The Java Platform Module System, JPMS (JEP 261 "Module System" and JEP 200 "The Modular JDK",
 * Standard in Java 9).
 *
 * <p>A <em>module</em> is a named set of packages with a {@code module-info.java} that says
 * <ul>
 *   <li>which other modules it {@code requires} (checked at startup: no more missing-jar surprises
 *       at runtime),</li>
 *   <li>which of its packages it {@code exports} (everything else is strongly encapsulated, even
 *       {@code public} classes),</li>
 *   <li>which packages it {@code opens} for deep reflection (frameworks such as JPA, Jackson),</li>
 *   <li>which services it {@code uses} or {@code provides ... with ...} for {@link java.util.ServiceLoader}.</li>
 * </ul>
 * The JDK itself was split into about 75 modules ({@code java.base}, {@code java.sql}, ...), which is
 * what makes {@code jlink} custom runtimes possible.
 *
 * <p>This tutorial module is a plain class-path project (code on the class path lives in the
 * <em>unnamed module</em>), so a real multi-module application lives in
 * {@code samples/modules/} and is compiled with {@code --module-source-path} and launched with
 * {@code --module-path ... -m module/class} by {@code ModulesIntegrationTest}. This class shows
 * the runtime side: the {@link Module} and {@link ModuleDescriptor} APIs that every class can use.
 *
 * @author Animesh Kumar Dubey
 */
public final class ModulesExample {

    private ModulesExample() {
    }

    /**
     * Every class belongs to a module; JDK classes to named modules.
     *
     * @param type the class to inspect
     * @return the module name, or "(unnamed)" for class-path code
     */
    public static String moduleOf(Class<?> type) {
        Module m = type.getModule();
        return m.isNamed() ? m.getName() : "(unnamed)";
    }

    /**
     * Whether a module exports a package to everyone.
     *
     * @param type any class of the module to ask
     * @param pkg the package name
     * @return true if exported unconditionally
     */
    public static boolean exports(Class<?> type, String pkg) {
        return type.getModule().isExported(pkg);
    }

    /**
     * Reads the requires clauses of a JDK module's descriptor.
     *
     * @param type any class of the module
     * @return the required module names (without the implicit java.base), sorted
     */
    public static List<String> requiresOf(Class<?> type) {
        ModuleDescriptor d = type.getModule().getDescriptor();
        return d.requires().stream()
                .map(ModuleDescriptor.Requires::name)
                .filter(n -> !n.equals("java.base"))
                .sorted()
                .collect(Collectors.toList());
    }

    /**
     * Builds a module descriptor in code, which is exactly what module-info.class contains.
     *
     * @return a human-readable summary of the built descriptor
     */
    public static String buildDescriptor() {
        ModuleDescriptor d = ModuleDescriptor.newModule("com.shop.orders")
                .requires("java.sql")
                .exports("com.shop.orders.api")
                .opens("com.shop.orders.model")
                .uses("com.shop.orders.spi.PricingService")
                .packages(Set.of("com.shop.orders.internal"))
                .build();
        return d.name() + " requires " + d.requires().stream().map(ModuleDescriptor.Requires::name)
                .sorted().collect(Collectors.toList())
                + ", exports " + d.exports().stream().map(ModuleDescriptor.Exports::source).collect(Collectors.toList())
                + ", opens " + d.opens().stream().map(ModuleDescriptor.Opens::source).collect(Collectors.toList())
                + ", uses " + d.uses()
                + ", packages " + new TreeSet<>(d.packages());
    }

    /**
     * Looks up modules in the boot layer, the set resolved at startup.
     *
     * @param names module names to look for
     * @return "name=present/absent" for each
     */
    public static List<String> bootLayerContains(String... names) {
        List<String> out = new ArrayList<>();
        for (String n : names) {
            Optional<Module> m = ModuleLayer.boot().findModule(n);
            out.add(n + "=" + (m.isPresent() ? "present" : "absent"));
        }
        return out;
    }

    /**
     * Strong encapsulation: java.base does not export its internal packages.
     *
     * @return whether jdk.internal.misc is exported, and whether java.lang is
     */
    public static String encapsulation() {
        return "java.base exports java.lang: " + exports(String.class, "java.lang")
                + ", exports jdk.internal.misc: " + exports(String.class, "jdk.internal.misc");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Module system (JEP 261 / JEP 200, Standard in Java 9) ==");
        out.println("String lives in module: " + moduleOf(String.class));
        out.println("java.sql.Connection lives in module: " + moduleOf(java.sql.Connection.class));
        out.println("this tutorial class lives in module: " + moduleOf(ModulesExample.class));
        out.println(encapsulation());
        // Print two stable entries rather than the whole list: JDK 11 added java.transaction.xa to it.
        List<String> sqlRequires = requiresOf(java.sql.Connection.class);
        out.println("java.sql requires java.logging: " + sqlRequires.contains("java.logging")
                + ", java.xml: " + sqlRequires.contains("java.xml"));
        out.println("built descriptor: " + buildDescriptor());
        out.println("boot layer: " + bootLayerContains("java.base", "java.sql", "no.such.module"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
