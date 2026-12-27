"""Domain errors: the only failure vocabulary that crosses a port.

Adapters translate their own failures into these (a sqlite ``IntegrityError``
becomes :class:`DuplicateCommand`, a legacy response code ``91`` becomes
:class:`PaymentUnavailable`), so the core never sees a library exception
and a driving adapter (HTTP, CLI) maps each one to its own answer.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class DomainError(Exception):
    """Base class. ``code`` is a stable machine-readable name used by every driving adapter."""

    code = "domain_error"

    def __init__(self, message: str = "") -> None:
        super().__init__(message or self.code)
        self.message = message or self.code


class InvalidCommand(DomainError):
    """The command itself is malformed (bad amount, missing field). Never stored under its key."""

    code = "invalid_command"


class AccountNotFound(DomainError):
    """No account with that id."""

    code = "account_not_found"


class AccountExists(DomainError):
    """``open_account`` with an id that is already taken."""

    code = "account_exists"


class CurrencyMismatch(DomainError):
    """The command's currency differs from an account's currency."""

    code = "currency_mismatch"


class InsufficientFunds(DomainError):
    """A debit larger than the balance. A business rejection: stored and replayed under the key."""

    code = "insufficient_funds"


class IdempotencyKeyReused(DomainError):
    """The same idempotency key was sent with a different command."""

    code = "idempotency_key_reused"


class ConcurrencyConflict(DomainError):
    """Optimistic concurrency: the row changed since this unit of work read it (raised by ``commit``)."""

    code = "concurrency_conflict"


class DuplicateCommand(DomainError):
    """Another unit of work stored a result for the same (scope, key) first (raised by ``commit``)."""

    code = "duplicate_command"


class TooMuchContention(DomainError):
    """A command lost the optimistic race ``max_attempts`` times in a row; the caller should back off."""

    code = "too_much_contention"

    def __init__(self, message: str = "", attempts: int = 0) -> None:
        super().__init__(message)
        self.attempts = attempts  # all of them were thrown away; the metric counts them


class PaymentUnavailable(DomainError):
    """The payment port could not give a definitive answer (timeout, outage, circuit open)."""

    code = "payment_unavailable"

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


class PaymentDeclined(DomainError):
    """The payment port gave a definitive no (a business outcome, not a failure of the port)."""

    code = "payment_declined"

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


class NotifierUnavailable(DomainError):
    """The notification port could not deliver now; the event stays in the outbox."""

    code = "notifier_unavailable"
