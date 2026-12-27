"""Transfers with idempotency keys: atomic phases, recovery points, leases.

``POST /transfers`` with ``Idempotency-Key: k`` moves money from one of the
client's accounts to an external destination through the rail. A retry with
the same key must never move it twice, whatever failed in between. The
design follows the one Stripe describes for its API (see Further reading):

1. **Claim** (one transaction on the client's shard). Look the key up by
   ``(client, key)``. Absent: insert it ``in_progress`` at recovery point
   ``started`` with a lease. Present with another fingerprint: 422. Finished:
   replay the stored response byte for byte. In progress and leased: 409
   (or wait, with ``conflict_policy="wait"``). In progress but the lease
   expired: the holder died; take it over (new token) and resume.
2. **Local transaction** ``started -> transfer_created``: check the balance,
   debit the account, insert the transfer row, all in one commit with the
   new recovery point. Not enough money: store a 402 and finish here.
3. **External call** ``transfer_created -> rail_sent``: call the rail with
   the transfer id as the downstream idempotency key, then record its answer
   in a transaction. A transient failure (the rail client raises
   ``RailUnavailable``: the rail is down, or the client's own timeout ran
   out) releases the lease and answers 503 *without* storing it, so the
   retry, or the recovery worker, resumes at ``transfer_created``.
4. **Finish** ``rail_sent -> finished``: mark the transfer succeeded (or
   refund the debit if the rail declined), store the response, release.

Each step checks the lease token in the same transaction that advances the
record. A request that stalls past its lease, and wakes up after a retry or
the worker took the key over, fails that check (``LeaseLost``) and changes
nothing: the token is a fencing token.

A crash between any two steps leaves the record ``in_progress`` at the last
recovery point. :meth:`TransferService.recover` (the recovery worker) takes
over records whose lease expired and drives them to the end, so the money
is never left debited but unsent, even if the client never retries.

Keys expire ``ttl_ms`` after they *finished* (24 h by default). An unfinished
key never expires, however old it is, and its TTL starts only when there is
an answer: a request that was stuck for longer than the TTL (a long rail
outage) must still be able to replay that answer. An expired key is
forgotten, so a retry that comes later than the TTL is a *new* request. Keep
the TTL longer than any client's retry horizon.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import json
import logging
import re
import threading
import time
import uuid
from collections.abc import Callable
from dataclasses import dataclass, replace
from typing import Any

from idempotency.clock import Clock, SystemClock
from idempotency.cluster import Cluster
from idempotency.fingerprint import canonical_json, fingerprint
from idempotency.metrics import Registry, log_event
from idempotency.model import (
    COMPLETED,
    FAILED,
    FINISHED,
    IN_PROGRESS,
    RAIL_SENT,
    STARTED,
    TRANSFER_CREATED,
    Account,
    KeyRecord,
    StoredResponse,
    Transfer,
)
from idempotency.rail import ExternalRail, RailResult, RailUnavailable

DAY_MS = 86_400_000
LOGGER = logging.getLogger("idempotency.service")
KEY_PATTERN = re.compile(r"[\x21-\x7e]{1,255}")
_FIELDS = {"from_account", "to", "amount", "currency", "reference"}


class Crash(Exception):
    """Injected process death between two steps (tests and the simulation)."""


class LeaseLost(Exception):
    """This request no longer holds the key: someone took it over after the lease expired."""


class ValidationError(ValueError):
    """The request is malformed; nothing was claimed, so the key is not used up."""


@dataclass(frozen=True)
class Response:
    """An HTTP-shaped answer: status, exact body bytes, extra headers."""

    status: int
    body: bytes
    replayed: bool = False
    headers: tuple[tuple[str, str], ...] = ()

    def json(self) -> Any:
        """The body parsed as JSON."""
        return json.loads(self.body)


@dataclass(frozen=True)
class Handle:
    """Proof of holding a key: whoever has the current token may advance it.

    ``created_at`` says *which* row with this key: after the TTL the same key
    may start again as a new request at token 1, and the token of a holder
    that stalled for that long must not fit the new row.
    """

    client_id: str
    key: str
    token: int
    created_at: float

    @classmethod
    def of(cls, rec: KeyRecord) -> Handle:
        """The handle of whoever holds ``rec`` now."""
        return cls(rec.client_id, rec.key, rec.token, rec.created_at)

    def holds(self, rec: KeyRecord | None) -> bool:
        """Is ``rec`` still in progress and still ours?"""
        return (rec is not None and rec.status == IN_PROGRESS and rec.token == self.token
                and rec.created_at == self.created_at)


@dataclass(frozen=True)
class Begin:
    """Outcome of the claim step."""

    kind: str  # new, resume, replay, mismatch, in_progress
    handle: Handle | None = None
    response: Response | None = None


def _error(status: int, code: str, **extra: Any) -> Response:
    return Response(status, canonical_json({"error": code, **extra}))


def _in_progress() -> Response:
    return Response(409, canonical_json({"error": "request_in_progress"}), headers=(("Retry-After", "1"),))


def _is_text(value: str) -> bool:
    """False for a lone surrogate (JSON can spell one, ``"\\ud800"``): it has no UTF-8 form to store or hash."""
    try:
        value.encode("utf-8")
    except UnicodeEncodeError:
        return False
    return True


def validate(body: Any) -> dict:
    """Check the transfer request; raises :class:`ValidationError`."""
    if not isinstance(body, dict):
        raise ValidationError("body must be a JSON object")
    unknown = sorted(set(body) - _FIELDS)
    if unknown:
        raise ValidationError(f"unknown fields {unknown}")
    for name in ("from_account", "to"):
        value = body.get(name)
        if not isinstance(value, str) or not 1 <= len(value) <= 64 or not _is_text(value):
            raise ValidationError(f"{name} must be a string of 1 to 64 characters")
    amount = body.get("amount")
    if not isinstance(amount, int) or isinstance(amount, bool) or amount <= 0:
        raise ValidationError("amount must be a positive integer (minor units)")
    currency = body.get("currency")
    if not isinstance(currency, str) or not re.fullmatch(r"[A-Z]{3}", currency):
        raise ValidationError("currency must be three capital letters")
    reference = body.get("reference", "")
    if not isinstance(reference, str) or len(reference) > 64 or not _is_text(reference):
        raise ValidationError("reference must be a string of at most 64 characters")
    return {**body, "reference": reference}


class TransferService:
    """The idempotent transfer API on a sharded store, with a recovery worker."""

    def __init__(
        self,
        cluster: Cluster | None = None,
        rail: ExternalRail | None = None,
        clock: Clock | None = None,
        *,
        ttl_ms: float = DAY_MS,
        lease_ms: float = 30_000,
        conflict_policy: str = "reject",
        wait_s: float = 5.0,
        registry: Registry | None = None,
        fault: Callable[[str], None] | None = None,
    ) -> None:
        """Create the service; ``fault(point)`` may raise :class:`Crash` between steps."""
        if conflict_policy not in ("reject", "wait"):
            raise ValueError("conflict_policy is 'reject' or 'wait'")
        self.cluster = cluster or Cluster()
        self.rail = rail or ExternalRail()
        self.clock = clock or SystemClock()
        self.ttl_ms = ttl_ms
        self.lease_ms = lease_ms
        self.conflict_policy = conflict_policy
        self.wait_s = wait_s
        self.fault = fault
        self._ids = itertools.count(1)
        self._id_lock = threading.Lock()
        self._changed = threading.Condition()
        self.registry = registry or Registry()
        r = self.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route template and status",
                                    ("method", "route", "status"))
        self.m_latency = r.histogram("http_request_duration_seconds", "HTTP request latency in seconds")
        self.m_outcomes = r.counter("idempotency_requests_total", "Claim outcomes: new, resume, replay, "
                                    "mismatch, in_progress", ("outcome",))
        self.m_replays = r.counter("idempotency_replays_total", "Retries answered with the stored response")
        self.m_conflicts = r.counter("idempotency_conflicts_total", "Requests refused: key in progress (409) "
                                     "or reused with another body (422)", ("reason",))
        self.m_created = r.counter("idempotency_keys_created_total", "Keys claimed for the first time")
        self.m_takeovers = r.counter("idempotency_lease_takeovers_total", "Keys taken over after their lease "
                                     "expired", ("by",))
        self.m_fenced = r.counter("idempotency_fenced_total", "Steps refused because the lease token changed")
        self.m_recovered = r.counter("idempotency_recovered_total", "Keys the recovery worker drove to the end")
        self.m_expired = r.counter("idempotency_keys_expired_total", "Finished keys forgotten after the TTL")
        self.m_transfers = r.counter("transfers_total", "Finished transfers by result", ("result",))
        self.m_rail = r.counter("rail_calls_total", "Calls to the external rail by outcome", ("outcome",))
        r.counter("rail_payouts_total", "Money really moved by the rail", fn=lambda: len(self.rail.movements))
        r.counter("rail_duplicates_deduped_total", "Repeated rail calls answered from the rail's own key",
                  fn=lambda: self.rail.deduped)
        r.gauge("idempotency_keys_stored", "Keys currently stored", fn=lambda: self.cluster.count("keys"))
        r.gauge("idempotency_keys_in_progress", "Keys not finished yet",
                fn=lambda: sum(len(s.in_progress_keys()) for s in self.cluster.shards))
        r.gauge("idempotency_key_store_bytes", "Approximate bytes used by stored keys", fn=self.key_store_bytes)

    # -- small helpers -----------------------------------------------------------
    def _now(self) -> float:
        return self.clock.now_ms()

    def _next_transfer_id(self) -> str:
        with self._id_lock:
            return f"tr_{next(self._ids):08d}"

    def _notify(self) -> None:
        with self._changed:
            self._changed.notify_all()

    def key_store_bytes(self) -> int:
        """Approximate bytes of every stored key (see :meth:`KeyRecord.size_bytes`)."""
        return sum(rec.size_bytes() for s in self.cluster.shards for rec in s.rows("keys"))

    def _owned(self, tx, handle: Handle) -> KeyRecord:
        rec = tx.get("keys", (handle.client_id, handle.key))
        if not handle.holds(rec):
            self.m_fenced.inc()
            raise LeaseLost(f"key {handle.key!r} is no longer held by token {handle.token}")
        return rec

    # -- accounts and reads ------------------------------------------------------
    def put_account(self, client_id: str, account_id: str, balance: int, currency: str = "USD") -> Account:
        """Create or overwrite an account (demo and test setup)."""
        account = Account(client_id, account_id, balance, currency)
        with self.cluster.transaction(client_id) as tx:
            old = tx.get("accounts", (client_id, account_id))
            if old is not None:
                account = replace(account, version=old.version + 1)
            tx.put("accounts", (client_id, account_id), account)
        return account

    def get_account(self, client_id: str, account_id: str) -> Account | None:
        """Read an account from its primary shard (read-your-writes)."""
        return self.cluster.get(client_id, "accounts", (client_id, account_id))

    def get_transfer(self, client_id: str, transfer_id: str) -> Transfer | None:
        """Read a transfer; another client's transfer reads as absent."""
        transfer = self.cluster.get(client_id, "transfers", transfer_id)
        return transfer if transfer is not None and transfer.client_id == client_id else None

    def get_key(self, client_id: str, key: str) -> KeyRecord | None:
        """Read a key row (tests and the simulation)."""
        return self.cluster.get(client_id, "keys", (client_id, key))

    def settle(self, client_id: str, transfer_id: str) -> Transfer:
        """The rail reported settlement later: the transfer row changes, stored responses do not."""
        with self.cluster.transaction(client_id) as tx:
            transfer = tx.get("transfers", transfer_id)
            if transfer is None or transfer.client_id != client_id:
                raise KeyError(transfer_id)
            transfer = replace(transfer, status="settled")
            tx.put("transfers", transfer_id, transfer)
        return transfer

    # -- step 1: claim -------------------------------------------------------------
    def begin(self, client_id: str, key: str | None, body: Any) -> Begin:
        """Claim ``key`` for this request, or say why not. ``key=None`` means "no key" (a fresh one each time)."""
        request = validate(body)
        if key is None:
            # The spaces keep it apart from every key a client can send (KEY_PATTERN refuses them), and the
            # UUID from the made-up keys of other processes: a request without a key is never a retry.
            key = f"no key {uuid.uuid4()}"
        elif not KEY_PATTERN.fullmatch(key):
            raise ValidationError("Idempotency-Key must be 1 to 255 printable ASCII characters")
        if not isinstance(client_id, str) or not 1 <= len(client_id) <= 64:
            raise ValidationError("client id must be 1 to 64 characters")
        fp = fingerprint("POST", "/transfers", request)
        ident = (client_id, key)
        with self.cluster.transaction(client_id) as tx:
            now = self._now()
            rec = tx.get("keys", ident)
            if rec is not None and rec.status != IN_PROGRESS and now >= rec.expires_at:
                tx.delete("keys", ident)  # lazily forget an expired key: this is a new request
                self.m_expired.inc()
                rec = None
            if rec is None:
                rec = KeyRecord(client_id, key, fp, request, len(canonical_json(request)), IN_PROGRESS, STARTED,
                                token=1, locked_until=now + self.lease_ms, created_at=now, updated_at=now,
                                expires_at=now + self.ttl_ms)
                tx.put("keys", ident, rec)
                self.m_created.inc()
                return self._outcome(Begin("new", Handle.of(rec)))
            if rec.fingerprint != fp:
                self.m_conflicts.inc(reason="fingerprint_mismatch")
                return self._outcome(Begin("mismatch", response=_error(
                    422, "idempotency_key_reused", message="this key was used with a different request")))
            if rec.status != IN_PROGRESS:
                self.m_replays.inc()
                stored = rec.response
                return self._outcome(Begin("replay", response=Response(
                    stored.status, stored.body, replayed=True, headers=(("Idempotent-Replayed", "true"),))))
            if rec.locked_until > now:
                begin = Begin("in_progress", response=_in_progress())
                # A waiter looks again and again: _wait_for counts it once, and only if it gives up.
                return begin if self.conflict_policy == "wait" else self._refused(begin)
            rec = replace(rec, token=rec.token + 1, locked_until=now + self.lease_ms, updated_at=now)
            tx.put("keys", ident, rec)
            self.m_takeovers.inc(by="request")
            return self._outcome(Begin("resume", Handle.of(rec)))

    def _outcome(self, begin: Begin) -> Begin:
        self.m_outcomes.inc(outcome=begin.kind)
        return begin

    def _refused(self, begin: Begin) -> Begin:
        self.m_conflicts.inc(reason="in_progress")
        return self._outcome(begin)

    # -- steps 2 to 4 ----------------------------------------------------------------
    def next_step(self, handle: Handle) -> str:
        """``local`` (a transaction), ``rail`` (the external call) or ``done``."""
        rec = self.get_key(handle.client_id, handle.key)
        if not handle.holds(rec):
            return "done"
        return "rail" if rec.recovery_point == TRANSFER_CREATED else "local"

    def run_local(self, handle: Handle) -> Response | None:
        """Run the local transaction for the current recovery point; a final response when it finished."""
        with self.cluster.transaction(handle.client_id) as tx:
            rec = self._owned(tx, handle)
            now = self._now()
            if rec.recovery_point == STARTED:
                return self._create_transfer(tx, rec, now)
            if rec.recovery_point == RAIL_SENT:
                return self._finish_transfer(tx, rec, now)
            raise RuntimeError(f"no local step at {rec.recovery_point}")

    def _create_transfer(self, tx, rec: KeyRecord, now: float) -> Response | None:
        body = rec.request
        account = tx.get("accounts", (rec.client_id, body["from_account"]))
        if account is None:
            return self._store_final(tx, rec, now, FAILED, _error(404, "account_not_found"), "account_not_found")
        if account.currency != body["currency"]:
            return self._store_final(tx, rec, now, FAILED, _error(400, "currency_mismatch"), "currency_mismatch")
        if account.balance < body["amount"]:
            return self._store_final(tx, rec, now, FAILED, _error(402, "insufficient_funds"), "insufficient_funds")
        transfer = Transfer(self._next_transfer_id(), rec.client_id, body["from_account"], body["to"],
                            body["amount"], body["currency"], body["reference"], "pending", now)
        tx.put("accounts", (rec.client_id, account.account_id),
               replace(account, balance=account.balance - body["amount"], version=account.version + 1))
        tx.put("transfers", transfer.transfer_id, transfer)
        tx.put("keys", rec.ident, replace(rec, recovery_point=TRANSFER_CREATED, transfer_id=transfer.transfer_id,
                                          locked_until=now + self.lease_ms, updated_at=now))
        return None

    def call_rail(self, handle: Handle) -> RailResult:
        """The external call (no transaction is open while it runs)."""
        rec = self.get_key(handle.client_id, handle.key)
        if not handle.holds(rec):
            self.m_fenced.inc()
            raise LeaseLost(f"key {handle.key!r} is no longer held by token {handle.token}")
        transfer = self.get_transfer(handle.client_id, rec.transfer_id)
        try:
            result = self.rail.send(transfer.transfer_id, transfer.to, transfer.amount, transfer.currency)
        except RailUnavailable:
            self.m_rail.inc(outcome="unavailable")
            raise
        self.m_rail.inc(outcome="ok")
        return result

    def record_rail(self, handle: Handle, result: RailResult) -> None:
        """Record the rail's answer: ``transfer_created -> rail_sent``."""
        with self.cluster.transaction(handle.client_id) as tx:
            rec = self._owned(tx, handle)
            now = self._now()
            transfer = tx.get("transfers", rec.transfer_id)
            tx.put("transfers", transfer.transfer_id, replace(transfer, status="sent", rail_ref=result.ref))
            tx.put("keys", rec.ident, replace(rec, recovery_point=RAIL_SENT, rail_result=result.as_tuple(),
                                              locked_until=now + self.lease_ms, updated_at=now))

    def _finish_transfer(self, tx, rec: KeyRecord, now: float) -> Response:
        transfer = tx.get("transfers", rec.transfer_id)
        ref, accepted, reason = rec.rail_result
        if accepted:
            transfer = replace(transfer, status="succeeded", rail_ref=ref)
            tx.put("transfers", transfer.transfer_id, transfer)
            return self._store_final(tx, rec, now, COMPLETED, Response(201, canonical_json(transfer.view())),
                                     "succeeded")
        account = tx.get("accounts", (rec.client_id, transfer.from_account))
        tx.put("accounts", (account.client_id, account.account_id),
               replace(account, balance=account.balance + transfer.amount, version=account.version + 1))
        transfer = replace(transfer, status="failed", rail_ref=ref, error=reason)
        tx.put("transfers", transfer.transfer_id, transfer)
        return self._store_final(tx, rec, now, FAILED,
                                 _error(402, "declined", reason=reason, transfer=transfer.view()), "declined")

    def _store_final(self, tx, rec: KeyRecord, now: float, status: str, response: Response, result: str) -> Response:
        tx.put("keys", rec.ident, replace(rec, status=status, recovery_point=FINISHED, locked_until=0,
                                          updated_at=now, expires_at=now + self.ttl_ms,
                                          response=StoredResponse(response.status, response.body)))
        self.m_transfers.inc(result=result)
        return response

    def release(self, handle: Handle) -> bool:
        """Give the key up after a transient failure, so a retry or the worker resumes at once."""
        with self.cluster.transaction(handle.client_id) as tx:
            rec = tx.get("keys", (handle.client_id, handle.key))
            if not handle.holds(rec):
                return False
            tx.put("keys", rec.ident, replace(rec, locked_until=0, updated_at=self._now()))
        self._notify()
        return True

    # -- the synchronous path (HTTP) -----------------------------------------------
    def drive(self, handle: Handle) -> Response:
        """Run the remaining steps; a transient rail failure releases the key and answers 503."""
        fault = self.fault or (lambda point: None)
        try:
            while True:
                step = self.next_step(handle)
                if step == "done":
                    return self._final_or_conflict(handle)
                rec = self.get_key(handle.client_id, handle.key)
                if step == "rail":
                    fault("before_rail_call")
                    try:
                        result = self.call_rail(handle)
                    except RailUnavailable:
                        self.release(handle)
                        return Response(503, canonical_json({"error": "rail_unavailable"}),
                                        headers=(("Retry-After", "1"),))
                    fault("before_rail_sent")
                    self.record_rail(handle, result)
                else:
                    fault("before_" + (TRANSFER_CREATED if rec.recovery_point == STARTED else FINISHED))
                    response = self.run_local(handle)
                    if response is not None:
                        self._notify()
                        return response
        except LeaseLost:
            return self._final_or_conflict(handle)

    def _final_or_conflict(self, handle: Handle) -> Response:
        rec = self.get_key(handle.client_id, handle.key)
        if rec is not None and rec.created_at == handle.created_at and rec.status != IN_PROGRESS:
            stored = rec.response
            return Response(stored.status, stored.body, replayed=True, headers=(("Idempotent-Replayed", "true"),))
        return _in_progress()

    def submit(self, client_id: str, key: str | None, body: Any, request_id: str | None = None) -> Response:
        """Everything for one ``POST /transfers``: claim, then drive, or replay, or refuse."""
        try:
            begin = self.begin(client_id, key, body)
        except ValidationError as err:
            return _error(400, "invalid_request", message=str(err))
        if begin.kind == "in_progress" and self.conflict_policy == "wait":
            begin = self._wait_for(client_id, key, body, begin)
        if begin.handle is None:
            response = begin.response
        else:
            response = self.drive(begin.handle)
            if response.replayed:  # we lost the lease, and the new holder had finished
                self.m_replays.inc()
            elif response.status == 409:  # we lost the lease, and the new holder is still at it
                self.m_conflicts.inc(reason="in_progress")
        log_event(LOGGER, "transfer_request", request_id, client=client_id, key=key, outcome=begin.kind,
                  status=response.status, replayed=response.replayed)
        return response

    def _wait_for(self, client_id: str, key: str, body: Any, begin: Begin) -> Begin:
        """``conflict_policy="wait"``: block until the holder finishes (then replay) or ``wait_s`` passes."""
        deadline = time.monotonic() + self.wait_s
        with self._changed:
            while begin.kind == "in_progress":
                left = deadline - time.monotonic()
                if left <= 0:
                    return self._refused(begin)
                self._changed.wait(min(left, 0.05))
                begin = self.begin(client_id, key, body)
        return begin

    # -- background work -------------------------------------------------------------
    def take_over_stale(self, now: float | None = None, limit: int | None = None) -> list[Handle]:
        """Claim in-progress keys whose lease expired (the worker's first step), at most ``limit``.

        With more stale keys than that, the ones nobody has touched for the
        longest time are taken, over all shards. Every try updates
        ``updated_at``, so keys that keep failing (their bank is down) go to
        the back and cannot keep the others out.

        The limit matters under overload: a key whose holder is only *queued*
        behind other work also has an expired lease, and a worker that took
        over all of them at once would add its own work to the same queue.
        """
        now = self._now() if now is None else now
        handles: list[Handle] = []
        stale = [key for shard in self.cluster.shards for key in shard.stale_keys(now)]
        if limit is not None and len(stale) > limit:
            stale = sorted(stale, key=lambda key: key[0])[:limit]
        for _, ident in stale:
            with self.cluster.transaction(ident[0]) as tx:
                rec = tx.get("keys", ident)  # it may have been finished or taken over since we listed it
                if rec is None or rec.status != IN_PROGRESS or rec.locked_until > now:
                    continue
                rec = replace(rec, token=rec.token + 1, locked_until=now + self.lease_ms, updated_at=now)
                tx.put("keys", ident, rec)
            self.m_takeovers.inc(by="worker")
            handles.append(Handle.of(rec))
        return handles

    def recover(self, limit: int | None = 100) -> list[dict]:
        """The recovery worker: finish abandoned requests (``limit`` per run). Returns what it did.

        One key that fails in a way nobody expected must not stop the others:
        it is logged and stays leased, so a later run tries it again.
        """
        done = []
        for handle in self.take_over_stale(limit=limit):
            try:
                point = self.get_key(handle.client_id, handle.key).recovery_point
                response = self.drive(handle)
            except Crash:
                raise  # the worker itself "died"
            except Exception as err:
                log_event(LOGGER, "recovery_failed", None, client=handle.client_id, key=handle.key, error=repr(err))
                continue
            if response.status not in (409, 503) and not response.replayed:
                self.m_recovered.inc()  # not if somebody else took the key from us
            done.append({"key": handle.key, "from": point, "status": response.status})
        return done

    def purge_expired(self) -> int:
        """Delete finished keys past their TTL. In-progress keys are never purged."""
        now = self._now()
        purged = 0
        for shard in self.cluster.shards:
            with shard.transaction() as tx:
                for rec in shard.rows("keys"):
                    if rec.status != IN_PROGRESS and rec.expires_at <= now:
                        tx.delete("keys", rec.ident)
                        purged += 1
        self.m_expired.inc(purged)
        return purged

    def start_workers(self, interval_s: float = 1.0) -> threading.Event:
        """Run recover + purge on a daemon thread every ``interval_s``; set the returned event to stop."""
        stop = threading.Event()

        def loop() -> None:
            while not stop.wait(interval_s):
                try:
                    self.recover()
                    self.purge_expired()
                except Exception as err:  # the thread must live: without it nobody finishes a crashed request
                    log_event(LOGGER, "worker_run_failed", None, error=repr(err))

        threading.Thread(target=loop, daemon=True, name="recovery-worker").start()
        return stop
