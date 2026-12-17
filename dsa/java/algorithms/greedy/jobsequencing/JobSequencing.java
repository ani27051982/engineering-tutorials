package algorithms.greedy.jobsequencing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Job sequencing with deadlines: unit-time jobs, each with a deadline and a profit; schedule a
 * subset to maximise profit. Greedy by profit, each job in the latest free slot before its
 * deadline. O(n log n + n * D) time with a simple slot scan.
 *
 * @author Animesh Kumar Dubey
 */
public final class JobSequencing {

    private JobSequencing() {
        // static helpers only
    }

    /**
     * One job.
     *
     * @param id       name of the job
     * @param deadline last slot the job may use, {@code >= 1}
     * @param profit   earned if the job is scheduled, {@code >= 0}
     */
    public record Job(String id, int deadline, long profit) {
    }

    /**
     * The chosen schedule.
     *
     * @param profit   total profit of the scheduled jobs (the maximum possible)
     * @param count    number of scheduled jobs
     * @param schedule job ids in slot order (empty slots omitted)
     */
    public record Schedule(long profit, int count, List<String> schedule) {
    }

    /**
     * Schedules jobs for maximum profit.
     *
     * <p>Slot {@code t} (t = 1..max deadline) runs during {@code (t-1, t]} and may hold a job
     * with {@code deadline >= t}. Jobs are taken by profit descending (ties by input index);
     * each goes into the LATEST free slot {@code t <= deadline}, or is skipped if all those
     * slots are taken. Using the latest slot keeps early slots free for jobs with tighter
     * deadlines; the earliest free slot would block them. Zero-profit jobs are scheduled when a
     * slot is free.
     *
     * <p>O(n log n) for the sort plus O(n * D) for the slot scans (D = max deadline). A
     * disjoint-set over slots ("next free slot to the left") brings the scans to nearly O(n).
     *
     * @param jobs the jobs (not modified)
     * @return profit, count and the slot-ordered ids; all zero/empty for no jobs
     * @throws IllegalArgumentException if a deadline is {@code < 1} or a profit is {@code < 0}
     */
    public static Schedule jobSequencing(List<Job> jobs) {
        int maxDeadline = 0;
        for (Job job : jobs) {
            if (job.deadline() < 1 || job.profit() < 0) {
                throw new IllegalArgumentException("deadline must be >= 1 and profit >= 0: " + job);
            }
            maxDeadline = Math.max(maxDeadline, job.deadline());
        }
        Integer[] order = IntStream.range(0, jobs.size()).boxed().toArray(Integer[]::new);
        Arrays.sort(order, Comparator.<Integer>comparingLong(i -> -jobs.get(i).profit()).thenComparingInt(i -> i));
        Job[] slots = new Job[maxDeadline + 1]; // slots[1..maxDeadline]; index 0 unused
        for (int i : order) {
            Job job = jobs.get(i);
            for (int t = job.deadline(); t >= 1; t--) {
                if (slots[t] == null) {
                    slots[t] = job;
                    break;
                }
            }
        }
        long profit = 0;
        List<String> schedule = new ArrayList<>();
        for (int t = 1; t <= maxDeadline; t++) {
            if (slots[t] != null) {
                profit += slots[t].profit();
                schedule.add(slots[t].id());
            }
        }
        return new Schedule(profit, schedule.size(), schedule);
    }
}
