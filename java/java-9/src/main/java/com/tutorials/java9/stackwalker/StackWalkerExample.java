package com.tutorials.java9.stackwalker;

import java.io.PrintStream;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The Stack-Walking API (JEP 259, Standard in Java 9): {@link StackWalker}.
 *
 * <p><strong>Problem solved:</strong> {@code new Throwable().getStackTrace()} captures the
 * <em>entire</em> stack eagerly (expensive) just to look at a frame or two, and
 * {@code sun.reflect.Reflection.getCallerClass()} was an unsupported internal API.
 * {@code StackWalker} gives a lazy {@code Stream<StackFrame>}: frames are materialised only as you
 * consume them, so {@code findFirst} or {@code limit(3)} is cheap.
 *
 * <ul>
 *   <li>{@code StackWalker.getInstance()}: method names, line numbers, class names.</li>
 *   <li>{@code Option.RETAIN_CLASS_REFERENCE}: also the {@code Class} objects, needed for
 *       {@code getCallerClass()} (used by loggers and security checks).</li>
 *   <li>{@code Option.SHOW_REFLECT_FRAMES}/{@code SHOW_HIDDEN_FRAMES}: include reflection/lambda frames.</li>
 * </ul>
 * Frames outside this package (JUnit, the launcher) vary, so the lesson filters to its own class.
 *
 * @author Animesh Kumar Dubey
 */
public final class StackWalkerExample {

    private StackWalkerExample() {
    }

    /** A walker that keeps Class references, created once (it is thread-safe and reusable). */
    private static final StackWalker WALKER = StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE));

    /**
     * Who called me? The classic logger use case.
     *
     * @return the simple name of the class that called this method
     */
    public static String callerClassName() {
        return WALKER.getCallerClass().getSimpleName();
    }

    /**
     * Lists the method names of the frames of this class on the current stack, innermost first.
     *
     * @return method names, stopping at the first frame outside this class
     */
    public static List<String> ownFrames() {
        return WALKER.walk(frames -> frames
                .takeWhile(f -> f.getDeclaringClass() == StackWalkerExample.class)
                .map(StackWalker.StackFrame::getMethodName)
                .collect(Collectors.toList()));
    }

    /**
     * Three nested calls, so {@link #ownFrames()} has something to show.
     *
     * @return the frames seen from the innermost call
     */
    public static List<String> level1() {
        return level2();
    }

    private static List<String> level2() {
        return level3();
    }

    private static List<String> level3() {
        return ownFrames();
    }

    /**
     * Finds the first frame whose method name matches, lazily (frames after it are never created).
     *
     * @param methodName the method to look for
     * @return the line number of that frame, if it is on the stack
     */
    public static Optional<Integer> lineOf(String methodName) {
        return WALKER.walk(frames -> frames
                .filter(f -> f.getMethodName().equals(methodName))
                .map(StackWalker.StackFrame::getLineNumber)
                .findFirst());
    }

    /**
     * Caller detection as seen from another class: a nested helper calls callerClassName().
     *
     * @return what callerClassName reports when Helper calls it
     */
    public static String callerSeenFromHelper() {
        return Helper.ask();
    }

    /** A different class, to show getCallerClass reports it. */
    static final class Helper {
        static String ask() {
            return callerClassName();
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Stack-Walking API (JEP 259, Standard in Java 9) ==");
        out.println("frames of this class from level3: " + level1());
        out.println("getCallerClass() called from Helper: " + callerSeenFromHelper());
        out.println("demo frame found lazily: " + lineOf("demo").isPresent() + ", no such frame: " + lineOf("nope").isPresent());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
