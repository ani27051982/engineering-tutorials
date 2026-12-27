"""Commands: the input of each use case, the same for every driving adapter.

The HTTP adapter builds a command from a JSON body, the CLI from a CSV line;
both call the same use case with the same command, so they cannot drift.
Each command validates itself and computes a **fingerprint** (SHA-256 of its
canonical JSON, without the idempotency key and the request id) so a retry
with the same key and the same content replays, and the same key with other
content is refused.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import json
from dataclasses import asdict, dataclass
from typing import Any

from bank.domain.errors import InvalidCommand
from bank.domain.model import MAX_AMOUNT, validate_amount, validate_currency

_NOT_FINGERPRINTED = ("idempotency_key", "request_id")


def _require_text(name: str, value: Any, max_len: int = 64) -> str:
    if not isinstance(value, str) or not value or len(value) > max_len or not value.isprintable():
        raise InvalidCommand(f"{name} must be 1 to {max_len} printable characters")
    return value


@dataclass(frozen=True)
class _Command:
    def fingerprint(self) -> str:
        """SHA-256 of the canonical JSON of the command's content."""
        content = {k: v for k, v in asdict(self).items() if k not in _NOT_FINGERPRINTED}
        content["command"] = type(self).__name__
        raw = json.dumps(content, sort_keys=True, separators=(",", ":"))
        return hashlib.sha256(raw.encode()).hexdigest()


@dataclass(frozen=True)
class OpenAccount(_Command):
    """Open an account with an opening balance (a deposit, for the lesson's demos)."""

    account_id: str
    owner: str
    currency: str
    opening_balance: int = 0
    request_id: str | None = None

    def validate(self) -> None:
        """Raise :class:`InvalidCommand` if anything is malformed."""
        _require_text("account_id", self.account_id)
        _require_text("owner", self.owner, 128)
        validate_currency(self.currency)
        if not isinstance(self.opening_balance, int) or isinstance(self.opening_balance, bool) \
                or not 0 <= self.opening_balance <= MAX_AMOUNT:
            raise InvalidCommand(f"opening_balance must be an integer from 0 to {MAX_AMOUNT}")


@dataclass(frozen=True)
class TransferMoney(_Command):
    """Move ``amount`` from one account to another, once per idempotency key."""

    from_account: str
    to_account: str
    amount: int
    currency: str
    idempotency_key: str
    request_id: str | None = None

    def validate(self) -> None:
        """Raise :class:`InvalidCommand` if anything is malformed."""
        _require_text("from_account", self.from_account)
        _require_text("to_account", self.to_account)
        _require_text("idempotency_key", self.idempotency_key, 255)
        validate_amount(self.amount)
        validate_currency(self.currency)
        if self.from_account == self.to_account:
            raise InvalidCommand("from_account and to_account must differ")


@dataclass(frozen=True)
class RequestPayout(_Command):
    """Send ``amount`` from an account to an external beneficiary through the payment port."""

    account_id: str
    beneficiary: str
    amount: int
    currency: str
    idempotency_key: str
    request_id: str | None = None

    def validate(self) -> None:
        """Raise :class:`InvalidCommand` if anything is malformed."""
        _require_text("account_id", self.account_id)
        _require_text("beneficiary", self.beneficiary)
        _require_text("idempotency_key", self.idempotency_key, 255)
        validate_amount(self.amount)
        validate_currency(self.currency)
