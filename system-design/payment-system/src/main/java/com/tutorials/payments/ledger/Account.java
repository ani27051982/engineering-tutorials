package com.tutorials.payments.ledger;

/**
 * A ledger account. One account holds one currency: a balance in mixed currencies would
 * mean nothing.
 *
 * @param name     unique name, for example {@code psp_receivable:USD}
 * @param type     asset, liability, ...
 * @param currency ISO 4217 code
 *
 * @author Animesh Kumar Dubey
 */
public record Account(String name, AccountType type, String currency) {
}
