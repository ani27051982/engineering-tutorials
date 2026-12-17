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

    /**
     * Demo of job sequencing with deadlines: jobs are taken by profit, each into the latest free
     * slot before its deadline. Shows a skipped job, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.greedy.jobsequencing.JobSequencing}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Job sequencing ==");
        List<Job> jobs = List.of(new Job("a", 2, 100), new Job("b", 1, 19), new Job("c", 2, 27),
                new Job("d", 1, 25), new Job("e", 3, 15));
        System.out.println("jobs (id, deadline, profit) -> a 2 100, b 1 19, c 2 27, d 1 25, e 3 15");
        // a takes slot 2 (its latest), c then takes slot 1, so d and b (deadline 1) find no slot.
        Schedule s = jobSequencing(jobs);
        System.out.println("jobSequencing -> slots " + s.schedule() + ", " + s.count() + " jobs, profit " + s.profit());
        // Edge case: no jobs.
        Schedule none = jobSequencing(List.of());
        System.out.println("jobSequencing([]) -> slots " + none.schedule() + ", profit " + none.profit());
        try {
            jobSequencing(List.of(new Job("z", 0, 10)));
        } catch (IllegalArgumentException e) {
            System.out.println("jobSequencing([z with deadline 0]) -> error: " + e.getMessage());
        }
    }
}
