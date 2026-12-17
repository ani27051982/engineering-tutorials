package com.tutorials.java26.removals;

import java.io.PrintStream;
import java.util.List;
import java.util.Set;

/**
 * What Java 26 removed, checked by reflection so the code itself compiles anywhere:
 * <ul>
 *   <li><b>JEP 504, remove the Applet API</b>: the {@code java.applet} package
 *       ({@code Applet}, {@code AppletContext}, {@code AppletStub}, {@code AudioClip}),
 *       {@code javax.swing.JApplet} and {@code java.beans.AppletInitializer} are gone. Applets
 *       stopped running in browsers years ago, the {@code appletviewer} tool was removed in
 *       Java 11 and the API was deprecated for removal in Java 17.</li>
 *   <li><b>{@code Thread.stop()}</b> is removed (it threw {@code UnsupportedOperationException}
 *       since Java 20). Code that calls it no longer compiles; old class files get
 *       {@link NoSuchMethodError}.</li>
 *   <li><b>{@code MulticastSocket.setTTL(byte)} / {@code getTTL()}</b>, deprecated since Java 1.2,
 *       are removed: use {@code setTimeToLive(int)} / {@code getTimeToLive()}.</li>
 * </ul>
 * A removal is a source-incompatible change; that is why it is shown with
 * {@link Class#forName(String)} and {@link Class#getMethod(String, Class[])} instead of direct
 * calls, which would simply not compile against Java 26.
 *
 * @author Animesh Kumar Dubey
 */
public final class RemovalsExample {

    /** Class names that JEP 504 removed. */
    public static final List<String> APPLET_CLASSES = List.of(
            "java.applet.Applet", "java.applet.AppletContext", "java.applet.AudioClip",
            "javax.swing.JApplet", "java.beans.AppletInitializer");

    private RemovalsExample() {
    }

    /**
     * Whether a class can still be loaded from the running JDK.
     *
     * @param className fully qualified class name
     * @return true if it exists
     */
    public static boolean classExists(String className) {
        try {
            // initialize=false: we only ask whether the class exists, we do not run its code
            Class.forName(className, false, ClassLoader.getPlatformClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Whether a public method exists.
     *
     * @param type the class to look in
     * @param name the method name
     * @param parameterTypes its parameter types
     * @return true if found
     */
    public static boolean methodExists(Class<?> type, String name, Class<?>... parameterTypes) {
        try {
            type.getMethod(name, parameterTypes);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * The packages of the {@code java.desktop} module, where the applet classes used to live.
     *
     * @return package names
     */
    public static Set<String> desktopPackages() {
        return ModuleLayer.boot().findModule("java.desktop").orElseThrow().getPackages();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Removals in Java 26: Applet API (JEP 504), Thread.stop, MulticastSocket TTL ==");
        for (String className : APPLET_CLASSES) {
            out.println(className + " present: " + classExists(className));
        }
        out.println("java.desktop still has java.awt: " + desktopPackages().contains("java.awt")
                + ", java.applet: " + desktopPackages().contains("java.applet"));
        out.println("Thread.stop() present: " + methodExists(Thread.class, "stop"));
        out.println("MulticastSocket.setTTL(byte) present: " + methodExists(java.net.MulticastSocket.class, "setTTL", byte.class)
                + ", setTimeToLive(int) present: " + methodExists(java.net.MulticastSocket.class, "setTimeToLive", int.class));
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
