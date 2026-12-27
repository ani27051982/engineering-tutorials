"""The use cases (the driving port): open an account, transfer, pay out, resume, notify.

Everything here talks only to ports. It does not know whether accounts live
in a dict, in sqlite, or on sixteen shards; whether the payment port is a
fake or an anti-corruption layer around a 1990s API; or whether it was
called by HTTP or by a nightly batch file. That is the whole point: the
import-boundary test in ``tests/unit/test_import_boundary.py`` fails if this
package ever imports an adapter, a database driver, ``time`` or ``random``.

Three rules shape the code:

1. **One unit of work per attempt.** A command reads, decides, and commits
   once. If ``commit`` reports a :class:`ConcurrencyConflict` (someone
   changed an account since we read it) or a :class:`DuplicateCommand` (a
   concurrent duplicate stored its result first), the attempt is thrown away
   and the command runs again on fresh data, up to ``max_attempts``.
2. **Idempotent commands.** A transfer or payout carries an idempotency key.
   Its result is stored in the same transaction as its effect, so a retry
   with the same key and content replays the stored answer, and the same key
   with other content is refused.
3. **No remote call inside a transaction.** A unit of work cannot include
   the payment API or the notifier. A payout commits its debit first
   (status pending), then calls the payment port, then commits the outcome
   in a second unit of work. Notifications go through the outbox: the event
   is committed with the change and sent after commit.

4. **Claim before you pay.** The payment port may not be called twice at the
   same time for one payout: both calls could find "not paid yet" and both
   pay. So whoever wants to resume a payout first writes ``updated_ms = now``
   with the usual version check. One writer wins; the others see a young
   claim and leave the payout alone until the claim has run out.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.domain.errors import (AccountNotFound, ConcurrencyConflict, CurrencyMismatch, DuplicateCommand,
                                IdempotencyKeyReused, InvalidCommand, NotifierUnavailable, PaymentDeclined,
                                PaymentUnavailable, TooMuchContention)
from bank.domain.model import (FAILED, MAX_AMOUNT, PENDING, SUCCEEDED, Account, CommandRecord, Event, Notification,
                               Outcome, Payout, PayoutRequest)
from bank.domain.ports import Clock, IdGenerator, Notifier, PaymentGateway, UnitOfWorkFactory

COMPLETED = "completed"
REJECTED = "rejected"


class BankService:
    """The application core. Construct it with ports; every adapter is chosen by the caller."""

    def __init__(self, uow: UnitOfWorkFactory, payments: PaymentGateway, notifier: Notifier, clock: Clock,
                 ids: IdGenerator, max_attempts: int = 8, retry_pending_after_ms: float = 3_000) -> None:
        """``max_attempts`` bounds the optimistic retries of one command.

        ``retry_pending_after_ms`` is how long a claim on a payout lasts: nobody
        (client retry, worker, admin) calls the payment port again for a payout
        whose last call was claimed less than this long ago. A younger client
        retry gets "pending, in progress" instead. It must be longer than the
        longest call: a resumed one asks for the status and then pays, so two
        payment timeouts; the composition root uses three.
        """
        self._uow = uow
        self.payments = payments
        self.notifier = notifier
        self.clock = clock
        self.ids = ids
        self.max_attempts = max_attempts
        self.retry_pending_after_ms = retry_pending_after_ms

    # -- accounts ---------------------------------------------------------------
    def open_account(self, cmd: OpenAccount) -> Outcome:
        """Open an account (raises AccountExists if the id is taken)."""
        cmd.validate()
        now = self.clock.now_ms()
        account = Account(cmd.account_id, cmd.owner, cmd.currency)
        with self._uow() as uow:
            if cmd.opening_balance:
                uow.accounts.append_entry(account.apply(cmd.opening_balance, "opening", now))
            uow.accounts.add(account)
            uow.outbox.add(Event(self.ids.next_id("ev"), account.id, "account.opened",
                                 {"balance": account.balance, "currency": account.currency}, int(now)))
            uow.commit()
        return Outcome(COMPLETED, None, account.view())

    def get_account(self, account_id: str) -> dict[str, Any]:
        """The committed account, or AccountNotFound."""
        with self._uow() as uow:
            account = uow.accounts.get(account_id)
        if account is None:
            raise AccountNotFound(account_id)
        return account.view()

    def statement(self, account_id: str) -> list[dict[str, Any]]:
        """The ledger of one account, oldest first."""
        with self._uow() as uow:
            if uow.accounts.get(account_id) is None:
                raise AccountNotFound(account_id)
            entries = uow.accounts.entries(account_id)
        return [{"n": e.n, "ref": e.ref, "amount": e.amount, "balance_after": e.balance_after} for e in entries]

    # -- transfers --------------------------------------------------------------
    def transfer(self, cmd: TransferMoney) -> Outcome:
        """Move money between two accounts of this bank, once per idempotency key."""
        cmd.validate()
        fingerprint = cmd.fingerprint()
        for attempt in range(1, self.max_attempts + 1):
            with self._uow() as uow:
                record = uow.commands.get(cmd.from_account, cmd.idempotency_key)
                if record is not None:
                    return self._replay(record, fingerprint, attempt)
                src, dst = uow.accounts.get(cmd.from_account), uow.accounts.get(cmd.to_account)
                for account_id, account in ((cmd.from_account, src), (cmd.to_account, dst)):
                    if account is None:
                        raise AccountNotFound(account_id)
                    if account.currency != cmd.currency:
                        raise CurrencyMismatch(f"{account_id} holds {account.currency}, not {cmd.currency}")
                if src.balance < cmd.amount:
                    body = {"error": "insufficient_funds", "from": src.id, "amount": cmd.amount}
                    uow.commands.add(CommandRecord(cmd.from_account, cmd.idempotency_key, fingerprint, REJECTED,
                                                   "insufficient_funds", body))
                    if self._committed(uow):
                        return Outcome(REJECTED, "insufficient_funds", body, attempts=attempt)
                    continue
                if dst.balance + cmd.amount > MAX_AMOUNT:
                    raise InvalidCommand(f"{dst.id} may not hold more than {MAX_AMOUNT}")
                now = self.clock.now_ms()
                transfer_id = self.ids.next_id("tr")
                uow.accounts.append_entry(src.apply(-cmd.amount, transfer_id, now))
                uow.accounts.append_entry(dst.apply(cmd.amount, transfer_id, now))
                uow.accounts.save(src)
                uow.accounts.save(dst)
                body = {"id": transfer_id, "from": src.id, "to": dst.id, "amount": cmd.amount,
                        "currency": cmd.currency, "status": COMPLETED}
                uow.commands.add(CommandRecord(cmd.from_account, cmd.idempotency_key, fingerprint, COMPLETED,
                                               None, body))
                uow.outbox.add(Event(self.ids.next_id("ev"), src.id, "transfer.sent",
                                     {"transfer": transfer_id, "to": dst.id, "amount": cmd.amount,
                                      "balance": src.balance}, int(now)))
                uow.outbox.add(Event(self.ids.next_id("ev"), dst.id, "transfer.received",
                                     {"transfer": transfer_id, "from": src.id, "amount": cmd.amount,
                                      "balance": dst.balance}, int(now)))
                if self._committed(uow):
                    return Outcome(COMPLETED, None, body, attempts=attempt)
        raise TooMuchContention(f"{cmd.from_account}: {self.max_attempts} attempts lost the optimistic race",
                                self.max_attempts)

    # -- payouts ----------------------------------------------------------------
    def payout(self, cmd: RequestPayout) -> Outcome:
        """Pay an external beneficiary: debit (tx 1), call the payment port, record the outcome (tx 2)."""
        cmd.validate()
        fingerprint = cmd.fingerprint()
        for attempt in range(1, self.max_attempts + 1):
            with self._uow() as uow:
                record = uow.commands.get(cmd.account_id, cmd.idempotency_key)
                if record is not None:
                    if record.fingerprint != fingerprint:
                        raise IdempotencyKeyReused(cmd.idempotency_key)
                    if record.status != PENDING:
                        return self._replay(record, fingerprint, attempt)
                    # A retry of a payout without a definitive answer yet: resume it, unless another
                    # call may still be in flight (then both could pay).
                    payout_id = record.body["payout_id"]
                    payout = self._claim_payout(cmd.account_id, payout_id)
                    if payout is None:
                        body = {"payout_id": payout_id, "status": PENDING, "reason": "in_progress"}
                        return Outcome(PENDING, "in_progress", body, replayed=True, attempts=attempt)
                    if payout.status != PENDING:
                        continue  # finished since the record was read: replay the final answer
                    return self._send_payout(payout, True, attempt)
                account = uow.accounts.get(cmd.account_id)
                if account is None:
                    raise AccountNotFound(cmd.account_id)
                if account.currency != cmd.currency:
                    raise CurrencyMismatch(f"{account.id} holds {account.currency}, not {cmd.currency}")
                if account.balance < cmd.amount:
                    body = {"error": "insufficient_funds", "from": account.id, "amount": cmd.amount}
                    uow.commands.add(CommandRecord(cmd.account_id, cmd.idempotency_key, fingerprint, REJECTED,
                                                   "insufficient_funds", body))
                    if self._committed(uow):
                        return Outcome(REJECTED, "insufficient_funds", body, attempts=attempt)
                    continue
                now = self.clock.now_ms()
                payout_id = self.ids.next_id("po")
                uow.accounts.append_entry(account.apply(-cmd.amount, payout_id, now))
                uow.accounts.save(account)
                payout = Payout(payout_id, account.id, cmd.beneficiary, cmd.amount, cmd.currency, attempts=1,
                                updated_ms=int(now), key=cmd.idempotency_key)
                uow.payouts.add(payout)
                uow.commands.add(CommandRecord(cmd.account_id, cmd.idempotency_key, fingerprint, PENDING, None,
                                               {"payout_id": payout_id, "status": PENDING}))
                if self._committed(uow):  # this commit is also the claim on the first call
                    return self._send_payout(payout, False, attempt)
        raise TooMuchContention(f"{cmd.account_id}: {self.max_attempts} attempts lost the optimistic race",
                                self.max_attempts)

    def resume_payouts(self, min_age_ms: float = 0, limit: int = 100) -> dict[str, int]:
        """Finish pending payouts whose last claim has run out (a worker or a batch job calls this).

        ``min_age_ms`` can only make it wait longer than ``retry_pending_after_ms``, never less.
        """
        min_age_ms = max(min_age_ms, self.retry_pending_after_ms)
        with self._uow() as uow:
            pending = uow.payouts.pending(limit)
        now = self.clock.now_ms()
        counts = {"resumed": 0, COMPLETED: 0, REJECTED: 0, PENDING: 0}
        for payout in pending:
            if now - payout.updated_ms < min_age_ms:
                continue
            claimed = self._claim_payout(payout.account_id, payout.id, min_age_ms)
            if claimed is None or claimed.status != PENDING:
                continue  # somebody else claimed or finished it since the list was read
            counts["resumed"] += 1
            counts[self._send_payout(claimed, True).kind] += 1
        return counts

    def _claim_payout(self, account_id: str, payout_id: str, min_age_ms: float = 0) -> Payout | None:
        """Claim the next call of the payment port for a pending payout, in a transaction of its own.

        Returns the claimed payout; the payout as it is if it is finished; or None if an earlier claim
        still runs. Two resumers may both read an old claim, but the version check lets only one write
        the new one; the loser reads again and finds a young claim.
        """
        min_age_ms = max(min_age_ms, self.retry_pending_after_ms)
        for _ in range(self.max_attempts):
            with self._uow() as uow:
                payout = uow.payouts.get(account_id, payout_id)
                now = self.clock.now_ms()
                if payout.status != PENDING:
                    return payout
                if now - payout.updated_ms < min_age_ms:
                    return None
                payout.updated_ms = int(now)
                payout.attempts += 1
                uow.payouts.save(payout)
                if self._committed(uow):
                    return payout
        return None

    def _send_payout(self, payout: Payout, resumed: bool, attempts: int = 1) -> Outcome:
        """Call the payment port for a payout this caller has claimed, then record the answer."""
        account_id, payout_id = payout.account_id, payout.id
        request = PayoutRequest(payout.id, payout.beneficiary, payout.amount, payout.currency, resumed=resumed,
                                claim_ends_ms=payout.updated_ms + self.retry_pending_after_ms)
        try:
            receipt = self.payments.pay_out(request)
        except PaymentUnavailable as err:
            return Outcome(PENDING, err.reason, {"payout_id": payout.id, "status": PENDING, "reason": err.reason},
                           attempts=attempts)
        except PaymentDeclined as err:
            return self._finish_payout(account_id, payout_id, None, err.reason, attempts)
        return self._finish_payout(account_id, payout_id, receipt.external_ref, None, attempts)

    def _finish_payout(self, account_id: str, payout_id: str, external_ref: str | None, declined: str | None,
                       attempts: int) -> Outcome:
        for lost in range(self.max_attempts):
            with self._uow() as uow:
                payout = uow.payouts.get(account_id, payout_id)
                if payout.status != PENDING:  # a concurrent resume finished it first
                    return self._payout_outcome(payout, attempts + lost)
                now = self.clock.now_ms()
                payout.updated_ms = int(now)
                if declined is None:
                    payout.status, payout.external_ref = SUCCEEDED, external_ref
                else:
                    payout.status, payout.reason = FAILED, declined
                    account = uow.accounts.get(account_id)
                    uow.accounts.append_entry(account.apply(payout.amount, f"{payout.id}:refund", now))
                    uow.accounts.save(account)
                uow.payouts.save(payout)
                outcome = self._payout_outcome(payout, attempts + lost)
                record = uow.commands.get(account_id, payout.key)
                record.status, record.code, record.body = outcome.kind, outcome.code, outcome.body
                uow.commands.save(record)
                uow.outbox.add(Event(self.ids.next_id("ev"), account_id, f"payout.{payout.status}",
                                     {"payout": payout.id, "amount": payout.amount, "reason": payout.reason},
                                     int(now)))
                if self._committed(uow):
                    return outcome
        raise TooMuchContention(f"{payout_id}: could not record the payment outcome", self.max_attempts)

    @staticmethod
    def _payout_outcome(payout: Payout, attempts: int) -> Outcome:
        if payout.status == SUCCEEDED:
            return Outcome(COMPLETED, None, payout.view(), attempts=attempts)
        if payout.status == FAILED:
            return Outcome(REJECTED, "payment_declined", payout.view(), attempts=attempts)
        return Outcome(PENDING, None, payout.view(), attempts=attempts)

    # -- notifications ------------------------------------------------------------
    def dispatch_notifications(self, limit: int = 100) -> dict[str, Any]:
        """Send committed outbox events through the notifier; stop at the first failure."""
        with self._uow() as uow:
            events = uow.outbox.pending(limit)
            owners = {}
            for event in events:
                if event.account_id not in owners:
                    account = uow.accounts.get(event.account_id)
                    owners[event.account_id] = account.owner if account else event.account_id
        sent, error = [], None
        for event in events:
            try:
                self.notifier.send(Notification(event.id, owners[event.account_id], event.type, render(event)))
            except NotifierUnavailable as err:
                error = err.message
                break
            sent.append(event)
        if sent:
            with self._uow() as uow:
                uow.outbox.mark_sent(sent)
                uow.commit()
        return {"sent": len(sent), "left": len(events) - len(sent), "error": error}

    # -- helpers ------------------------------------------------------------------
    @staticmethod
    def _replay(record: CommandRecord, fingerprint: str, attempt: int) -> Outcome:
        if record.fingerprint != fingerprint:
            raise IdempotencyKeyReused(record.key)
        return Outcome(record.status, record.code, record.body, replayed=True, attempts=attempt)

    @staticmethod
    def _committed(uow) -> bool:
        """Commit; False means the optimistic race was lost and the attempt must run again."""
        try:
            uow.commit()
        except (ConcurrencyConflict, DuplicateCommand):
            return False
        return True


def render(event: Event) -> str:
    """The text of a notification, in the domain's words (the notifier only delivers it)."""
    p = event.payload
    if event.type == "transfer.sent":
        return f"You sent {p['amount']} to {p['to']} ({p['transfer']}); balance {p['balance']}."
    if event.type == "transfer.received":
        return f"You received {p['amount']} from {p['from']} ({p['transfer']}); balance {p['balance']}."
    if event.type == "payout.succeeded":
        return f"Payout {p['payout']} of {p['amount']} was paid."
    if event.type == "payout.failed":
        return f"Payout {p['payout']} of {p['amount']} was declined ({p['reason']}) and refunded."
    if event.type == "account.opened":
        return f"Your account is open with a balance of {p['balance']} {p['currency']}."
    return event.type
