package com.tutorials.payments.reconciliation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The daily report of reconciliation breaks: what an operations team reads every morning.
 *
 * <p>Totals per bucket, the money involved per currency, the busiest partition (the
 * working-memory high-water mark of the match phase) and the first few breaks of each kind
 * by id, so a person can start investigating at once.
 *
 * @param ourLines           lines in our ledger
 * @param reportLines        lines in the provider's file
 * @param partitions         partition count
 * @param cutoff             the file's cutoff, seconds of the day
 * @param matched            matched lines
 * @param pending            our lines after the cutoff (not breaks yet)
 * @param breaks             count per kind
 * @param breakMinor         money per kind and currency (the larger side of each break)
 * @param matchedMinor       matched money per currency
 * @param largestPartition   most lines (both sides) in one partition
 * @param samples            first {@link StreamingReconciler#SAMPLES} breaks of each kind, by id
 *
 * @author Animesh Kumar Dubey
 */
public record BreakReport(long ourLines, long reportLines, int partitions, int cutoff, long matched, long pending,
                          Map<Kind, Long> breaks, Map<Kind, Map<String, Long>> breakMinor,
                          Map<String, Long> matchedMinor, long largestPartition, Map<Kind, List<String>> samples) {

    /** Kinds of break. */
    public enum Kind {
        /** We booked it before the cutoff; the provider did not report it. */
        MISSING_FROM_PROVIDER,
        /** The provider reported it; we never booked it (the classic lost-answer charge). */
        UNEXPECTED_IN_REPORT,
        /** Both sides have it but amount, currency or type differ. */
        MISMATCHED,
        /** The provider reported it more than once. */
        DUPLICATE_IN_REPORT
    }

    /** One partition's result (mutable while it is being matched). */
    static final class Partition {
        final int index;
        final long lines;
        long matched;
        long pending;
        final long[] matchedMinor = new long[StreamingReconciler.CURRENCIES.length];
        final Map<Kind, Long> breaks = new EnumMap<>(Kind.class);
        final Map<Kind, long[]> minor = new EnumMap<>(Kind.class);
        final Map<Kind, List<StreamLine>> lines2 = new EnumMap<>(Kind.class);

        Partition(int index, long lines) {
            this.index = index;
            this.lines = lines;
        }

        void addBreak(Kind k, StreamLine line, long ours, long theirs) {
            breaks.merge(k, 1L, Long::sum);
            minor.computeIfAbsent(k, x -> new long[StreamingReconciler.CURRENCIES.length])[line.currency()] +=
                    Math.max(ours, theirs);
            List<StreamLine> l = lines2.computeIfAbsent(k, x -> new ArrayList<>());
            l.add(line);
            l.sort(Comparator.comparingLong(StreamLine::id));
            if (l.size() > StreamingReconciler.SAMPLES) {
                l.remove(l.size() - 1);
            }
        }
    }

    static BreakReport of(long ourLines, long reportLines, int partitions, int cutoff, List<Partition> parts) {
        long matched = 0;
        long pending = 0;
        long largest = 0;
        Map<Kind, Long> breaks = new LinkedHashMap<>();
        Map<Kind, Map<String, Long>> breakMinor = new LinkedHashMap<>();
        Map<Kind, List<StreamLine>> sampleLines = new EnumMap<>(Kind.class);
        long[] matchedMinor = new long[StreamingReconciler.CURRENCIES.length];
        for (Kind k : Kind.values()) {
            breaks.put(k, 0L);
            Map<String, Long> m = new LinkedHashMap<>();
            for (String c : StreamingReconciler.CURRENCIES) {
                m.put(c, 0L);
            }
            breakMinor.put(k, m);
            sampleLines.put(k, new ArrayList<>());
        }
        for (Partition p : parts) {
            matched += p.matched;
            pending += p.pending;
            largest = Math.max(largest, p.lines);
            for (int c = 0; c < matchedMinor.length; c++) {
                matchedMinor[c] += p.matchedMinor[c];
            }
            p.breaks.forEach((k, n) -> breaks.merge(k, n, Long::sum));
            p.minor.forEach((k, arr) -> {
                for (int c = 0; c < arr.length; c++) {
                    breakMinor.get(k).merge(StreamingReconciler.CURRENCIES[c], arr[c], Long::sum);
                }
            });
            p.lines2.forEach((k, l) -> sampleLines.get(k).addAll(l));
        }
        Map<Kind, List<String>> samples = new LinkedHashMap<>();
        sampleLines.forEach((k, l) -> samples.put(k, l.stream().sorted(Comparator.comparingLong(StreamLine::id))
                .limit(StreamingReconciler.SAMPLES).map(StreamLine::externalId).toList()));
        Map<String, Long> mm = new LinkedHashMap<>();
        for (int c = 0; c < matchedMinor.length; c++) {
            mm.put(StreamingReconciler.CURRENCIES[c], matchedMinor[c]);
        }
        return new BreakReport(ourLines, reportLines, partitions, cutoff, matched, pending, breaks, breakMinor, mm,
                largest, samples);
    }

    /** @return every break, all kinds */
    public long totalBreaks() {
        return breaks.values().stream().mapToLong(Long::longValue).sum();
    }

    /** @return the report as the plain text an operations team would get by email */
    public String text() {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "Reconciliation: %,d ledger lines, %,d settlement lines, %d partitions "
                + "(largest %,d lines), cutoff %02d:%02d%n", ourLines, reportLines, partitions, largestPartition,
                cutoff / 3600, cutoff / 60 % 60));
        b.append(String.format(Locale.ROOT, "  matched %,d, pending %,d (after the cutoff), breaks %,d%n", matched,
                pending, totalBreaks()));
        for (Kind k : Kind.values()) {
            if (breaks.get(k) == 0) {
                continue;
            }
            StringBuilder money = new StringBuilder();
            breakMinor.get(k).forEach((c, v) -> {
                if (v > 0) {
                    money.append(money.isEmpty() ? "" : ", ").append(String.format(Locale.ROOT, "%s %,.2f", c, v / 100.0));
                }
            });
            b.append(String.format(Locale.ROOT, "  %-22s %,6d  (%s)  e.g. %s%n", k, breaks.get(k), money,
                    String.join(", ", samples.get(k))));
        }
        return b.toString();
    }
}
