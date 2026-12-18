package com.tutorials.architectures.modules.payments;

/**
 * Answer to a charge request.
 *
 * @param paymentId the id
 * @param status    {@code APPROVED} or {@code DECLINED} for a fresh charge; for a repeated
 *                  request, whatever the first one left
 * @param duplicate true if this request repeated an earlier one and the provider was not called
 * @author Animesh Kumar Dubey
 */
public record PaymentResult(String paymentId, PaymentStatus status, boolean duplicate) {

    /** @return true if money was taken */
    public boolean approved() {
        return status == PaymentStatus.APPROVED;
    }
}
