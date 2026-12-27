"""The rows this lesson stores: accounts, transfers and idempotency keys.

All three are frozen dataclasses. A transaction never changes a stored row in
place; it writes a new version with :func:`dataclasses.replace`, so a crash
in the middle of a transaction (an exception before commit) cannot leave a
half-changed row behind.

An idempotency key row (:class:`KeyRecord`) holds everything needed to
answer a retry or to finish the work after a crash:

* ``fingerprint`` of the request, to refuse a key reused for another request;
* ``request``, the parameters, so the recovery worker can finish the work
  without the client;
* ``status`` (``in_progress``, ``completed``, ``failed``) and
  ``recovery_point`` (``started``, ``transfer_created``, ``rail_sent``,
  ``finished``): how far the work got;
* ``response``: status code and the exact body bytes, replayed byte for byte;
* ``token`` and ``locked_until``: the lease. Whoever holds the current token
  may advance the record; a takeover after the lease expired bumps the token,
  so the old holder is fenced off if it wakes up;
* ``expires_at``: when a finished key may be forgotten (finished + TTL).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

IN_PROGRESS = "in_progress"
COMPLETED = "completed"
FAILED = "failed"

#: Recovery points in order. A record moves only forward along this list.
STARTED = "started"
TRANSFER_CREATED = "transfer_created"
RAIL_SENT = "rail_sent"
FINISHED = "finished"
RECOVERY_POINTS = (STARTED, TRANSFER_CREATED, RAIL_SENT, FINISHED)

#: Bytes per key row besides the variable parts: status, recovery point,
#: token, four timestamps, transfer id and index overhead (a fair estimate of
#: what a PostgreSQL or DynamoDB row costs on top of its columns).
KEY_ROW_OVERHEAD = 96


@dataclass(frozen=True)
class Account:
    """A balance in integer minor units (cents), owned by one client."""

    client_id: str
    account_id: str
    balance: int
    currency: str
    version: int = 0


@dataclass(frozen=True)
class Transfer:
    """Money leaving an account for an external destination through the rail."""

    transfer_id: str
    client_id: str
    from_account: str
    to: str
    amount: int
    currency: str
    reference: str
    status: str  # pending, sent, succeeded, failed, settled
    created_at: float
    rail_ref: str | None = None
    error: str | None = None

    def view(self) -> dict[str, Any]:
        """The public JSON shape of a transfer."""
        return {
            "id": self.transfer_id,
            "status": self.status,
            "from_account": self.from_account,
            "to": self.to,
            "amount": self.amount,
            "currency": self.currency,
            "reference": self.reference,
            "rail_ref": self.rail_ref,
            "created_at": int(self.created_at),
        }


@dataclass(frozen=True)
class StoredResponse:
    """What was sent the first time: replayed exactly, never rebuilt."""

    status: int
    body: bytes


@dataclass(frozen=True)
class KeyRecord:
    """One idempotency key of one client."""

    client_id: str
    key: str
    fingerprint: str
    request: dict = field(hash=False)
    request_size: int
    status: str
    recovery_point: str
    token: int
    locked_until: float
    created_at: float
    updated_at: float
    expires_at: float
    transfer_id: str | None = None
    rail_result: tuple | None = None  # (ref, accepted, reason)
    response: StoredResponse | None = None

    @property
    def ident(self) -> tuple[str, str]:
        """Primary key of the row: keys are scoped per client."""
        return (self.client_id, self.key)

    def size_bytes(self) -> int:
        """Approximate stored size: key, client, fingerprint, request, response, overhead."""
        response = len(self.response.body) if self.response else 0
        return (len(self.key) + len(self.client_id) + len(self.fingerprint) + self.request_size + response
                + KEY_ROW_OVERHEAD)
