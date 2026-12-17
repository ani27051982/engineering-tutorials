package com.tutorials.payments.payment;

/**
 * Our platform fee on each successful payment, in integer arithmetic.
 *
 * @param basisPoints percentage part in hundredths of a percent (290 = 2.90%)
 * @param fixedMinor  fixed part in minor units
 *
 * @author Animesh Kumar Dubey
 */
public record FeeSchedule(long basisPoints, long fixedMinor) {

    /** 2.90% + 30: an illustrative card-processing price. */
    public static final FeeSchedule DEFAULT = new FeeSchedule(290, 30);

    /**
     * @param amountMinor the payment
     * @return the fee, the percentage rounded half up
     */
    public long feeFor(long amountMinor) {
        return (amountMinor * basisPoints + 5_000) / 10_000 + fixedMinor;
    }
}
