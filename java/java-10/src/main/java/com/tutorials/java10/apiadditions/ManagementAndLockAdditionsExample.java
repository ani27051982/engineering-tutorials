package com.tutorials.java10.apiadditions;

import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.util.concurrent.locks.StampedLock;

/**
 * Two small Java 10 API additions (Standard): {@code RuntimeMXBean.getPid()} and the
 * stamp-inspection methods of {@link StampedLock}.
 *
 * <ul>
 *   <li>{@code ManagementFactory.getRuntimeMXBean().getPid()}: the JVM's process id through JMX.
 *       Before Java 9/10 people parsed {@code getName()}, which merely <em>happened</em> to be
 *       {@code "pid@hostname"} on HotSpot. (Java 9 added {@code ProcessHandle.current().pid()};
 *       Java 10 brings the same number to the management API that monitoring tools use.)</li>
 *   <li>{@code StampedLock.isWriteLockStamp}, {@code isReadLockStamp},
 *       {@code isOptimisticReadStamp}, {@code isLockStamp}: static checks of what kind of stamp
 *       a {@code long} is, useful in assertions and in code that receives a stamp from elsewhere
 *       and must release it correctly.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ManagementAndLockAdditionsExample {

    private ManagementAndLockAdditionsExample() {
    }

    /**
     * Compares the JMX pid with ProcessHandle's pid (never prints the number itself: it changes per run).
     *
     * @return whether both APIs agree and the pid is positive
     */
    public static boolean jmxPidMatchesProcessHandle() {
        long jmx = ManagementFactory.getRuntimeMXBean().getPid(); // Java 10
        return jmx > 0 && jmx == ProcessHandle.current().pid();
    }

    /**
     * Classifies a stamp with the Java 10 static helpers.
     *
     * @param stamp a stamp from a StampedLock (0 = failed tryXxx)
     * @return "write", "read", "optimistic" or "none"
     */
    public static String kindOf(long stamp) {
        if (StampedLock.isWriteLockStamp(stamp)) {
            return "write";
        }
        if (StampedLock.isReadLockStamp(stamp)) {
            return "read";
        }
        if (StampedLock.isOptimisticReadStamp(stamp)) {
            return "optimistic";
        }
        return "none";
    }

    /**
     * Takes each kind of stamp from one lock and classifies it, releasing every real lock.
     *
     * @return the classification of an optimistic, a read, a write and a failed stamp
     */
    public static String classifyStamps() {
        var lock = new StampedLock();
        long optimistic = lock.tryOptimisticRead();
        long read = lock.readLock();
        String readKind = kindOf(read) + " (isLockStamp=" + StampedLock.isLockStamp(read) + ")";
        lock.unlockRead(read);
        long write = lock.writeLock();
        String writeKind = kindOf(write);
        long failed = lock.tryReadLock(); // a writer holds the lock, so this returns 0
        lock.unlockWrite(write);
        return "optimistic=" + kindOf(optimistic) + ", read=" + readKind + ", write=" + writeKind
                + ", failed tryReadLock=" + kindOf(failed);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== RuntimeMXBean.getPid and StampedLock stamp checks (Standard in Java 10) ==");
        out.println("RuntimeMXBean.getPid() == ProcessHandle pid: " + jmxPidMatchesProcessHandle());
        out.println(classifyStamps());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
