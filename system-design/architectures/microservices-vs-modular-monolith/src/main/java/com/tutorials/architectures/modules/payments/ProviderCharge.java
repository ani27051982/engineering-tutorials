package com.tutorials.architectures.modules.payments;

/**
 * The provider's answer to a charge.
 *
 * @param approved  true if the money was taken
 * @param reference the provider's reference
 * @param reason    why it was declined, or null
 * @author Animesh Kumar Dubey
 */
public record ProviderCharge(boolean approved, String reference, String reason) {
}
