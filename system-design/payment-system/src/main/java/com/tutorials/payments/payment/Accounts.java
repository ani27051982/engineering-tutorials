package com.tutorials.payments.payment;

/**
 * The chart of accounts of the payment flow, one set per currency (example 2).
 *
 * <pre>
 *   capture  100.00:  Dr psp_receivable 100.00 / Cr merchant_payable 96.80, Cr fee_revenue 3.20
 *   refund    30.00:  Dr merchant_payable 30.00 / Cr psp_receivable 30.00
 *   settle (charge):  Dr cash 97.80, Dr psp_fees 2.20 / Cr psp_receivable 100.00
 *   settle (refund):  Dr psp_receivable 30.00 / Cr cash 30.00
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class Accounts {

    private Accounts() {
    }

    /**
     * @param currency ISO code
     * @return asset: money the provider owes us for captured payments
     */
    public static String pspReceivable(String currency) {
        return "psp_receivable:" + currency;
    }

    /**
     * @param currency ISO code
     * @return liability: money we owe merchants
     */
    public static String merchantPayable(String currency) {
        return "merchant_payable:" + currency;
    }

    /**
     * One merchant's own payable account, used by the sharded ledger (each merchant is a
     * row with a home shard instead of one pooled account per currency).
     *
     * @param merchantId the merchant
     * @param currency   ISO code
     * @return liability: money we owe this merchant
     */
    public static String merchantPayable(String merchantId, String currency) {
        return "merchant_payable:" + merchantId + ":" + currency;
    }

    /**
     * @param currency ISO code
     * @return revenue: our fees
     */
    public static String feeRevenue(String currency) {
        return "fee_revenue:" + currency;
    }

    /**
     * @param currency ISO code
     * @return asset: our bank account
     */
    public static String cash(String currency) {
        return "cash:" + currency;
    }

    /**
     * @param currency ISO code
     * @return expense: the provider's fees
     */
    public static String pspFees(String currency) {
        return "psp_fees:" + currency;
    }
}
