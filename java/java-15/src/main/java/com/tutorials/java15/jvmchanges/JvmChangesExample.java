package com.tutorials.java15.jvmchanges;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.script.ScriptEngineManager;

/**
 * JVM and platform changes in Java 15 that have no new language syntax, checked at run time where
 * that is reliable.
 *
 * <ul>
 *   <li><b>ZGC production ready (JEP 377)</b> and <b>Shenandoah production ready (JEP 379)</b>:
 *       {@code -XX:+UseZGC} / {@code -XX:+UseShenandoahGC} no longer need
 *       {@code -XX:+UnlockExperimentalVMOptions}. (Shenandoah is not in every vendor's build.)
 *       The integration tests launch {@code java -XX:+UseZGC -version} to prove it.</li>
 *   <li><b>Biased locking disabled and deprecated (JEP 374)</b>: {@code UseBiasedLocking} now
 *       defaults to false; turning it on prints a deprecation warning.</li>
 *   <li><b>Helpful NPE messages on by default</b>: {@code ShowCodeDetailsInExceptionMessages}
 *       defaults to true (see the {@code helpfulnpe} lesson).</li>
 *   <li><b>Nashorn removed (JEP 372)</b>: the {@code jdk.scripting.nashorn} module and the
 *       {@code jjs} tool are gone; asking {@code javax.script} for "nashorn" returns null.
 *       (Nashorn lives on as a standalone library, org.openjdk.nashorn.)</li>
 *   <li><b>Foreign-Memory Access API, second incubator (JEP 383)</b>: shipped as the incubator
 *       module {@code jdk.incubator.foreign}; it is not used here because incubator APIs change
 *       incompatibly between releases (it became the standard {@code java.lang.foreign} in 22).</li>
 *   <li><b>RMI Activation deprecated for removal (JEP 385)</b>, removed in 17.</li>
 *   <li><b>Solaris and SPARC ports removed (JEP 381)</b>: no code impact on other platforms.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmChangesExample {

    private JvmChangesExample() {
    }

    /**
     * Reads the current value of a HotSpot VM flag through the platform MXBean.
     *
     * @param name flag name without -XX:
     * @return its value as text, e.g. "true"
     * @throws IllegalArgumentException if this JVM has no such flag
     */
    public static String vmOption(String name) {
        // HotSpotDiagnosticMXBean (module jdk.management) is the supported way to read -XX flags
        // from inside the running JVM.
        HotSpotDiagnosticMXBean bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        return bean.getVMOption(name).getValue();
    }

    /**
     * Asks the scripting API for an engine by name.
     *
     * @param name engine name, e.g. "nashorn" or "js"
     * @return true if an engine with that name is installed
     */
    public static boolean scriptEngineAvailable(String name) {
        return new ScriptEngineManager().getEngineByName(name) != null;
    }

    /**
     * Checks whether a module ships with the running JDK (resolved or not).
     *
     * @param moduleName module name
     * @return true if the system image contains the module
     */
    public static boolean systemModulePresent(String moduleName) {
        // ModuleFinder.ofSystem() sees every module in the runtime image, including incubator
        // modules that are only resolved with --add-modules.
        return ModuleFinder.ofSystem().find(moduleName).isPresent();
    }

    /**
     * Builds the command line to start the JVM that is running this code with extra arguments.
     *
     * @param args JVM arguments, e.g. "-XX:+UseZGC", "-version"
     * @return the full command
     */
    public static List<String> javaCommand(String... args) {
        // java.home is the JDK/JRE in use, so the child JVM is the same version as the parent.
        Path java = Paths.get(System.getProperty("java.home"), "bin", "java");
        List<String> command = new ArrayList<>();
        command.add(java.toString());
        command.addAll(Arrays.asList(args));
        return command;
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== JVM changes in Java 15 ==");
        out.println("UseBiasedLocking (JEP 374, now off by default)       = " + vmOption("UseBiasedLocking"));
        out.println("ShowCodeDetailsInExceptionMessages (now on)          = " + vmOption("ShowCodeDetailsInExceptionMessages"));
        out.println("script engine \"nashorn\" available (JEP 372 removed) = " + scriptEngineAvailable("nashorn"));
        out.println("module jdk.scripting.nashorn present               = " + systemModulePresent("jdk.scripting.nashorn"));
        out.println("incubator module jdk.incubator.foreign present     = " + systemModulePresent("jdk.incubator.foreign"));
        out.println("ZGC without UnlockExperimentalVMOptions: see `" + String.join(" ",
                List.of("java", "-XX:+UseZGC", "-version")) + "` (checked by the integration tests)");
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
