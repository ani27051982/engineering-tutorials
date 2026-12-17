package com.tutorials.springboot3.virtualthreads;

/**
 * What kind of thread served a piece of work.
 *
 * @param virtual    {@code Thread.isVirtual()}
 * @param threadName the thread's name (Tomcat names its virtual threads "tomcat-handler-N")
 * @author Animesh Kumar Dubey
 */
public record ThreadReport(boolean virtual, String threadName) {

    /** @return a report about the calling thread */
    public static ThreadReport current() {
        Thread thread = Thread.currentThread();
        return new ThreadReport(thread.isVirtual(), thread.getName());
    }
}
