package com.tutorials.java20.changedbehaviour;

import java.io.PrintStream;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Java 20 (Standard, behaviour changes): two corrections that can change what existing code does.
 *
 * <ul>
 *   <li><b>{@link IdentityHashMap} compares values by identity everywhere.</b> The map has
 *       always compared <em>keys</em> with {@code ==}, but its {@code remove(key, value)} and
 *       {@code replace(key, oldValue, newValue)} (inherited defaults from {@link Map}) compared
 *       <em>values</em> with {@code equals}. Java 20 overrides them to use {@code ==}, as the
 *       class contract always said. Code that passed an equal-but-different value object now
 *       sees {@code false} and nothing removed / replaced.</li>
 *   <li><b>{@link Thread#stop()} throws {@link UnsupportedOperationException}.</b> Stopping a
 *       thread asynchronously could leave locked objects in a broken state, which is why the
 *       method was deprecated in Java 1.2. In Java 20 it no longer stops anything. Cooperative
 *       cancellation (interrupt + checking {@code isInterrupted()}, or a flag) is the
 *       replacement.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ChangedBehaviour {

    private ChangedBehaviour() {
    }

    /**
     * remove(key, value) with a value that is equal but not the same object.
     *
     * @return whether the entry was removed (false since Java 20)
     */
    public static boolean removeWithEqualValue() {
        Map<String, String> map = new IdentityHashMap<>();
        String key = "k";
        // new String(...) on purpose: equal to "v" but a different object.
        map.put(key, new String("v"));
        return map.remove(key, "v");
    }

    /** remove(key, value) with the very same value object still works. */
    public static boolean removeWithSameValue() {
        Map<String, String> map = new IdentityHashMap<>();
        String key = "k";
        String value = new String("v");
        map.put(key, value);
        return map.remove(key, value);
    }

    /**
     * replace(key, oldValue, newValue) with an equal-but-different old value.
     *
     * @return the value afterwards ("v" since Java 20: nothing was replaced)
     */
    public static String replaceWithEqualValue() {
        Map<String, String> map = new IdentityHashMap<>();
        String key = "k";
        map.put(key, new String("v"));
        map.replace(key, "v", "replaced");
        return map.get(key);
    }

    /** Thread.stop() is refused in Java 20; the thread keeps running until it ends itself. */
    @SuppressWarnings("removal") // Thread.stop is deprecated for removal; calling it is the lesson
    public static String stopThread() throws InterruptedException {
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        worker.start();
        try {
            worker.stop();
            return "stopped?!";
        } catch (UnsupportedOperationException e) {
            return "UnsupportedOperationException";
        } finally {
            // The replacement: ask the thread to stop (interrupt) and wait for it.
            worker.interrupt();
            worker.join();
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 20, behaviour change] IdentityHashMap value identity + Thread.stop()");
        out.println("IdentityHashMap.remove(k, equal value)   -> " + removeWithEqualValue());
        out.println("IdentityHashMap.remove(k, same value)    -> " + removeWithSameValue());
        out.println("IdentityHashMap.replace(k, equal, new)   -> value is still " + replaceWithEqualValue());
        try {
            out.println("Thread.stop() -> " + stopThread());
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
