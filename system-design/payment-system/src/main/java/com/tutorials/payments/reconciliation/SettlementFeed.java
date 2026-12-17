package com.tutorials.payments.reconciliation;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.SplittableRandom;

/**
 * A deterministic day of payments as two streams, our ledger and the provider's
 * settlement file, with a few injected breaks. Each stream is regenerated from the seed
 * when read, so millions of lines never sit in memory as a list.
 *
 * <p>Per line, drawn in a fixed order from the seed (so both sides agree): 5% are refunds;
 * 80% USD, 15% EUR, 5% GBP; amounts from 1.00 to 500.00. Then, per line: posted in the last
 * {@code pendingShare} of the day (after the file's cutoff: the provider has not reported it
 * yet), missing from the file, reported with a different amount, reported twice, or
 * followed by a line the provider reported and we never booked.
 *
 * @param seed          random seed
 * @param lines         lines in our ledger
 * @param missingRate   share of our lines absent from the file
 * @param mismatchRate  share reported with another amount
 * @param duplicateRate share reported twice
 * @param unexpectedRate share followed by a line only the provider has
 * @param pendingShare  share posted after the cutoff
 *
 * @author Animesh Kumar Dubey
 */
public record SettlementFeed(long seed, int lines, double missingRate, double mismatchRate, double duplicateRate,
                             double unexpectedRate, double pendingShare) {

    /** Seconds in a day. */
    public static final int DAY = 86_400;

    /**
     * @param seed  random seed
     * @param lines ledger lines
     * @return a feed with about one break per 10,000 lines of each kind and 1% pending
     */
    public static SettlementFeed standard(long seed, int lines) {
        return new SettlementFeed(seed, lines, 0.0001, 0.0001, 0.00005, 0.0001, 0.01);
    }

    /** @return the cutoff: lines posted at or after it are pending, in seconds of the day */
    public int cutoff() {
        return (int) Math.round(DAY * (1 - pendingShare));
    }

    private record Draw(StreamLine ours, boolean pending, boolean missing, long reportedAmount, boolean duplicate,
                        StreamLine unexpected) {
    }

    private Draw draw(SplittableRandom r, long i) {
        boolean refund = r.nextDouble() < 0.05;
        double c = r.nextDouble();
        int currency = c < 0.80 ? 0 : c < 0.95 ? 1 : 2;
        long amount = 100 + r.nextLong(49_901);
        boolean pending = r.nextDouble() < pendingShare;
        int posted = pending ? cutoff() + r.nextInt(DAY - cutoff()) : r.nextInt(cutoff());
        StreamLine ours = new StreamLine(i, refund, currency, amount, posted);
        double b = r.nextDouble();
        boolean missing = !pending && b < missingRate;
        boolean mismatch = !pending && !missing && b < missingRate + mismatchRate;
        boolean duplicate = !pending && !missing && !mismatch && b < missingRate + mismatchRate + duplicateRate;
        long reported = mismatch ? amount - 1 - r.nextLong(99) : amount;
        StreamLine unexpected = r.nextDouble() < unexpectedRate
                ? new StreamLine(1_000_000_000L + i, false, currency, 100 + r.nextLong(9_901), 0) : null;
        return new Draw(ours, pending, missing, reported, duplicate, unexpected);
    }

    /** @return our ledger's lines, in posting-id order */
    public Iterator<StreamLine> ledger() {
        return new Gen(false);
    }

    /** @return the provider's settlement file (its own order is irrelevant to the reconciler) */
    public Iterator<StreamLine> report() {
        return new Gen(true);
    }

    private final class Gen implements Iterator<StreamLine> {
        private final boolean report;
        private final SplittableRandom r = new SplittableRandom(seed);
        private final StreamLine[] buffer = new StreamLine[3];
        private int buffered;
        private int next;
        private long i;

        Gen(boolean report) {
            this.report = report;
        }

        @Override
        public boolean hasNext() {
            while (next == buffered && i < lines) {
                next = 0;
                buffered = 0;
                Draw d = draw(r, ++i);
                if (!report) {
                    buffer[buffered++] = d.ours();
                    continue;
                }
                if (!d.pending() && !d.missing()) {
                    StreamLine o = d.ours();
                    StreamLine line = new StreamLine(o.id(), o.refund(), o.currency(), d.reportedAmount(), 0);
                    buffer[buffered++] = line;
                    if (d.duplicate()) {
                        buffer[buffered++] = line;
                    }
                }
                if (d.unexpected() != null) {
                    buffer[buffered++] = d.unexpected();
                }
            }
            return next < buffered;
        }

        @Override
        public StreamLine next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            return buffer[next++];
        }
    }
}
