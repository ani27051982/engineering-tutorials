package com.tutorials.java8.annotations;

import java.io.PrintStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.List;

/**
 * Repeating annotations (JEP 120, Standard in Java 8): the same annotation may appear several
 * times on one element.
 *
 * <p><strong>Problem solved:</strong> before Java 8 you had to wrap repeats in a container by
 * hand: {@code @Schedules({@Schedule(...), @Schedule(...)})}. Now you write
 * {@code @Schedule(...)} twice, and the compiler builds the container for you. Two declarations
 * are needed:
 * <ol>
 *   <li>the repeatable annotation, marked {@code @Repeatable(Container.class)};</li>
 *   <li>the container annotation, whose {@code value()} is an array of the repeatable one.</li>
 * </ol>
 *
 * <p><strong>Reading them</strong> (a common surprise): {@code getAnnotation(Schedule.class)}
 * returns {@code null} when there are two or more, because the class file really stores the
 * container. Use the new {@code getAnnotationsByType(Schedule.class)}, which looks through the
 * container and also works when there is just one.
 *
 * @author Animesh Kumar Dubey
 */
public final class RepeatingAnnotationsExample {

    private RepeatingAnnotationsExample() {
    }

    /** A repeatable annotation: one entry of a cron-like schedule. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    @Repeatable(Schedules.class)
    public @interface Schedule {
        /**
         * Day of the week.
         *
         * @return the day, e.g. "MON"
         */
        String day();

        /**
         * Hour of the day.
         *
         * @return the hour, 0-23
         */
        int hour() default 9;
    }

    /** The container the compiler uses behind the scenes when {@link Schedule} is repeated. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    public @interface Schedules {
        /**
         * The repeated entries.
         *
         * @return all schedules, in source order
         */
        Schedule[] value();
    }

    /** A job annotated twice: the Java 8 way. */
    @Schedule(day = "MON")
    @Schedule(day = "FRI", hour = 17)
    public static final class WeeklyReport {
    }

    /** A job annotated once: getAnnotationsByType still works. */
    @Schedule(day = "SUN", hour = 3)
    public static final class Backup {
    }

    /**
     * Reads the schedules with getAnnotationsByType (the right way).
     *
     * @param job the annotated class
     * @return "DAY@HOUR" entries in source order
     */
    public static List<String> schedulesOf(Class<?> job) {
        List<String> out = new ArrayList<>();
        for (Schedule s : job.getAnnotationsByType(Schedule.class)) {
            out.add(s.day() + "@" + s.hour());
        }
        return out;
    }

    /**
     * Shows what getAnnotation returns for repeated vs single use, and what the container holds.
     *
     * @return a description of the three lookups for WeeklyReport and Backup
     */
    public static String lookupDifferences() {
        Schedule singleOnRepeated = WeeklyReport.class.getAnnotation(Schedule.class);
        Schedules container = WeeklyReport.class.getAnnotation(Schedules.class);
        Schedule singleOnBackup = Backup.class.getAnnotation(Schedule.class);
        return "WeeklyReport.getAnnotation(Schedule)=" + (singleOnRepeated == null ? "null" : "found")
                + ", WeeklyReport.getAnnotation(Schedules).value().length=" + container.value().length
                + ", Backup.getAnnotation(Schedule)=" + (singleOnBackup == null ? "null" : "found");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Repeating annotations (JEP 120, Standard in Java 8) ==");
        out.println("WeeklyReport schedules: " + schedulesOf(WeeklyReport.class));
        out.println("Backup schedules: " + schedulesOf(Backup.class));
        out.println(lookupDifferences());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
