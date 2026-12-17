package com.tutorials.java13.jvm;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * The JVM-level features of Java 13, shown by starting real JVMs.
 *
 * <ul>
 *   <li><b>JEP 350, dynamic CDS archives</b>: Class Data Sharing stores parsed classes in an
 *       archive file that later JVMs map into memory, which speeds up start-up. Java 12 shipped a
 *       default archive for JDK classes; archiving <i>application</i> classes used to need three
 *       steps (record a class list, dump, run). Java 13 does it in one: run the app once with
 *       {@code -XX:ArchiveClassesAtExit=app.jsa}, and start it later with
 *       {@code -XX:SharedArchiveFile=app.jsa}. The archive sits on top of the default one.
 *       Classes must come from jar files (not directories) to be archived.</li>
 *   <li><b>JEP 351, ZGC uncommits unused memory</b>: ZGC (still experimental in 13) now returns
 *       memory it no longer needs to the operating system after
 *       {@code -XX:ZUncommitDelay=<seconds>} (default 300); {@code -XX:-ZUncommit} turns it off.</li>
 *   <li><b>JEP 353</b>, the new socket implementation, is shown in the {@code socket} package.</li>
 * </ul>
 *
 * <p>Status: JVM / tooling.
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmFeaturesExample {

    /** The sample application, relative to the java-13 folder. */
    public static final Path CDS_SAMPLE = Path.of("samples", "cds", "CdsApp.java");

    private JvmFeaturesExample() {
    }

    /** Flags that run ZGC (experimental in 13) and uncommit memory after {@code seconds} idle seconds. */
    public static List<String> zgcUncommitFlags(int seconds) {
        if (seconds < 0) {
            throw new IllegalArgumentException("delay must be >= 0, was " + seconds);
        }
        return List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseZGC", "-XX:ZUncommitDelay=" + seconds);
    }

    /** The training run: execute the app and write its loaded classes to {@code archive} at exit. */
    public static List<String> archiveAtExitArgs(Path jar, Path archive) {
        return List.of("-XX:ArchiveClassesAtExit=" + archive, "-cp", jar.toString(), "CdsApp");
    }

    /** The production run: map the archive, and log where each class was loaded from. */
    public static List<String> useArchiveArgs(Path jar, Path archive) {
        return List.of("-XX:SharedArchiveFile=" + archive, "-Xlog:class+load=info", "-cp", jar.toString(), "CdsApp");
    }

    /**
     * Compiles {@code samples/cds/CdsApp.java} with the JDK compiler and packs it into a jar in
     * {@code workDir} (CDS only archives classes that come from jar files).
     *
     * @param moduleDir the java-13 folder
     * @return the jar file
     */
    public static Path buildSampleJar(Path moduleDir, Path workDir) {
        try {
            Path classes = Files.createDirectories(workDir.resolve("classes"));
            JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
            int exit = javac.run(null, null, null, "-d", classes.toString(),
                    moduleDir.resolve(CDS_SAMPLE).toString());
            if (exit != 0) {
                throw new IllegalStateException("javac failed with exit code " + exit);
            }
            Path jar = workDir.resolve("app.jar");
            try (OutputStream file = Files.newOutputStream(jar);
                 JarOutputStream out = new JarOutputStream(file)) {
                out.putNextEntry(new JarEntry("CdsApp.class"));
                out.write(Files.readAllBytes(classes.resolve("CdsApp.class")));
                out.closeEntry();
            }
            return jar;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** True when this JDK ships the default (base) CDS archive that a dynamic archive builds on. */
    public static boolean baseArchivePresent() {
        return Files.isRegularFile(Path.of(System.getProperty("java.home"), "lib", "server", "classes.jsa"));
    }

    /** Prints the walkthrough: the command lines (the real runs are in the integration tests). */
    public static void demo(PrintStream out) {
        out.println("[JVM / tooling] Java 13: dynamic CDS archives (JEP 350), ZGC uncommit (JEP 351)");
        Path jar = Path.of("app.jar");
        Path archive = Path.of("app.jsa");
        out.println("1. training run:   java " + String.join(" ", archiveAtExitArgs(jar, archive)));
        out.println("2. later runs:     java " + String.join(" ", useArchiveArgs(jar, archive)));
        out.println("   class+load log then says: CdsApp source: shared objects file");
        out.println("ZGC returning idle memory after 60s: java " + String.join(" ", zgcUncommitFlags(60)) + " ...");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
