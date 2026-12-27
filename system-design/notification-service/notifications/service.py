"""The notification service: the five examples behind one ``send`` call.

``send`` runs synchronously and only *decides and queues*:

1. look up the template and the user (404 if either is unknown);
2. idempotency: a repeated key returns the original notification (example 3);
3. per channel: opt-outs (example 2), an address for the channel, rendering
   (example 1); a template error rejects the whole request before anything
   is queued or counted;
4. per channel: the rate limit (example 4), then quiet hours decide
   ``ready_at`` (now, or the end of quiet hours unless the message is urgent);
5. enqueue one job per channel (example 5) and record the outcome.

``process_due`` is the worker: it pops ready jobs by priority, checks the
user's preferences and quiet hours again (they may have opted out while the
job waited, and a retry can come due at night) and calls the providers,
retrying with back-off and dead-lettering what keeps failing. A 429 is not a
failure: the job comes back after ``Retry-After`` with its attempts unchanged.
In production the API and the workers are separate processes connected by a
durable queue; here they share memory so the whole pipeline is testable with
a fake clock, and a restart loses the queue, the keys and the records.

Each accepted send is registered in ``receipts`` (a
:class:`~notifications.receipts.ReceiptTracker`) under the dedup key
``"<notification id>:<channel>"``, so provider callbacks posted to
``/receipts`` can move it to delivered or read. ``observers`` are called with
``(job, now)`` after each successful send; the HTTP layer uses that hook for
its latency histogram. A provider may be a
:class:`~notifications.providers.RoutedProvider` (several real providers
behind one channel, with breakers and failover); the service does not notice.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import threading
from collections.abc import Callable, Iterable

from notifications.channels import Channel, FakeProvider, Message, Priority, ProviderError
from notifications.clock import Clock, SequentialIds, SystemClock
from notifications.dedup import DAY_MS, IdempotencyStore, fingerprint
from notifications.delivery import DeadLetterQueue, DeliveryJob, DeliveryQueue, RetryPolicy
from notifications.preferences import PreferenceStore
from notifications.providers import ProviderRateLimited
from notifications.receipts import ReceiptTracker, dedup_key
from notifications.templates import TemplateError, TemplateRegistry
from notifications.throttling import RateLimiter, quiet_hours_end

#: Final and intermediate delivery states, for documentation and stats.
STATUSES = ("queued", "scheduled", "retrying", "sent", "dead_lettered", "opted_out", "no_address", "rate_limited")


class NotificationService:
    """Accepts notifications, queues deliveries and runs them. Thread-safe."""

    def __init__(
        self,
        clock: Clock | None = None,
        templates: TemplateRegistry | None = None,
        preferences: PreferenceStore | None = None,
        providers: dict[Channel, FakeProvider] | None = None,
        rate_limiter: RateLimiter | None = None,
        retry: RetryPolicy | None = None,
        dedup_ttl_ms: int = DAY_MS,
    ) -> None:
        """Every collaborator is injectable; the defaults are in-memory fakes."""
        self.clock = clock or SystemClock()
        self.templates = templates or TemplateRegistry()
        self.preferences = preferences or PreferenceStore()
        self.providers = providers if providers is not None else {c: FakeProvider(c, self.clock) for c in Channel}
        self.rate_limiter = rate_limiter or RateLimiter(self.clock)
        self.retry = retry or RetryPolicy()
        self.dedup = IdempotencyStore(self.clock, dedup_ttl_ms)
        self.queue = DeliveryQueue()
        self.dead_letters = DeadLetterQueue()
        self._notification_ids = SequentialIds("n")
        self._job_ids = SequentialIds("j")
        self._notifications: dict[str, dict] = {}
        # Delivery receipts by dedup key (notification id + channel), fed by provider callbacks
        # (POST /receipts); see receipts.py. Kept apart from the record so its shape stays stable.
        self.receipts = ReceiptTracker()
        # Called as fn(job, sent_at_ms) after each successful send (metrics, logs).
        self.observers: list[Callable[[DeliveryJob, int], None]] = []
        # One lock makes "check idempotency key, then remember it" atomic, and keeps a
        # notification's record consistent while the worker updates it.
        self._lock = threading.RLock()

    # -- accepting ---------------------------------------------------------------------
    def send(
        self,
        user_id: str,
        template: str,
        variables: dict | None = None,
        channels: Iterable[str] | None = None,
        priority: str | Priority = Priority.NORMAL,
        idempotency_key: str | None = None,
    ) -> dict:
        """Accept a notification; return its record with ``"duplicate": True/False``."""
        variables = dict(variables or {})
        prio = Priority.parse(priority)
        tpl = self.templates.get(template)  # KeyError -> 404
        profile = self.preferences.profile(user_id)  # KeyError -> 404
        wanted = tpl.channels() if channels is None else [Channel(c) for c in channels]
        if not wanted or len(set(wanted)) != len(wanted):
            raise ValueError("channels must be a non-empty list without repeats")
        missing = [c.value for c in wanted if c not in tpl.bodies]
        if missing:
            raise TemplateError(f"template {template!r} has no version for {', '.join(missing)}")
        request = {"user_id": user_id, "template": template, "variables": variables,
                   "channels": [c.value for c in wanted], "priority": prio.name}
        with self._lock:
            if idempotency_key:
                existing = self.dedup.lookup(idempotency_key, fingerprint(request))
                if existing is not None:
                    return {**copy.deepcopy(self._notifications[existing]), "duplicate": True}
            now = self.clock.now_ms()
            # Pass 1: decide and render everything, so a template error leaves no trace
            # (not even a used-up notification ID).
            rendered: list[tuple[Channel, str | None, tuple[str | None, str] | None]] = []
            for channel in wanted:
                if not self.preferences.allows(user_id, channel, tpl.category):
                    rendered.append((channel, "opted_out", None))
                elif profile.address(channel) is None:
                    rendered.append((channel, "no_address", None))
                else:
                    rendered.append((channel, None, self.templates.render(template, channel, variables)))
            nid = self._notification_ids.next_id()
            plans = [(channel, status, None if text is None else
                      Message(nid, user_id, channel, profile.address(channel), *text))
                     for channel, status, text in rendered]
            # Pass 2: rate limits, quiet hours, enqueue.
            deliveries = {}
            for channel, status, message in plans:
                record = {"status": status, "ready_at": None, "attempts": 0, "sent_at": None,
                          "job_id": None, "last_error": None}
                if message is not None:
                    if not self.rate_limiter.allow((user_id, channel.value)):
                        record["status"] = "rate_limited"
                    else:
                        ready_at = now if prio is Priority.URGENT else quiet_hours_end(profile, now)
                        job = DeliveryJob(self._job_ids.next_id(), message, prio, ready_at, tpl.category)
                        self.queue.push(job)
                        record.update(status="queued" if ready_at == now else "scheduled", ready_at=ready_at,
                                      job_id=job.job_id)
                deliveries[channel.value] = record
            self._notifications[nid] = {
                "notification_id": nid, "user_id": user_id, "template": template, "category": tpl.category,
                "priority": prio.name.lower(), "created_at": now, "idempotency_key": idempotency_key,
                "deliveries": deliveries,
            }
            if idempotency_key:
                self.dedup.remember(idempotency_key, fingerprint(request), nid)
            return {**copy.deepcopy(self._notifications[nid]), "duplicate": False}

    # -- delivering --------------------------------------------------------------------
    def process_due(self, max_jobs: int | None = None) -> int:
        """Run every job that is ready now, most urgent first; return how many ran."""
        ran = 0
        while max_jobs is None or ran < max_jobs:
            now = self.clock.now_ms()
            job = self.queue.pop_ready(now)
            if job is None:
                break
            ran += 1
            self._attempt(job, now)
        return ran

    def _attempt(self, job: DeliveryJob, now: int) -> None:
        # Preferences are checked again at delivery: a message deferred to 07:00 must not go
        # out if the user unsubscribed at 23:00.
        if not self.preferences.allows(job.message.user_id, job.message.channel, job.category):
            self._update(job, status="opted_out", ready_at=None)
            return
        # Quiet hours too: a retry, a redrive or a late worker can reach this point at night.
        if job.priority is not Priority.URGENT:
            wake = quiet_hours_end(self.preferences.profile(job.message.user_id), now)
            if wake > now:
                self._requeue(job, wake, status="scheduled")
                return
        provider = self.providers.get(job.message.channel)
        job.attempts += 1
        try:
            if provider is None:
                raise ProviderError(f"no provider for {job.message.channel}", permanent=True)
            provider_message_id = provider.send(job.message)
        except ProviderRateLimited as err:
            # Nothing was sent and nobody failed: give the attempt back and stay away as long as we were told.
            job.attempts -= 1
            wait = max(self.retry.delay_ms(max(1, job.attempts)), err.retry_after_ms)
            self._requeue(job, self.clock.now_ms() + wait, status="retrying", last_error=str(err))
        except Exception as err:  # noqa: BLE001 - a client library may raise anything; the job must survive it
            text = str(err) if isinstance(err, ProviderError) else f"{type(err).__name__}: {err}"
            permanent = isinstance(err, ProviderError) and err.permanent
            job.errors.append({"at": now, "error": text, "permanent": permanent})
            if self.retry.should_retry(job.attempts, permanent):
                # Back off from the moment the call failed: a 10 s timeout would already have eaten a 1 s delay.
                ready_at = self.clock.now_ms() + self.retry.delay_ms(job.attempts)
                self._requeue(job, ready_at, status="retrying", last_error=text)
            else:
                self._update(job, status="dead_lettered", ready_at=None, last_error=text)
                self.dead_letters.add(job)
        else:
            self._update(job, status="sent", sent_at=now, ready_at=None)
            # Receipts are matched on (channel, provider message id): one webhook URL per channel.
            channel = job.message.channel.value
            self.receipts.register_send(dedup_key(job.message.notification_id, channel), channel,
                                        provider_message_id or f"{channel}-{job.job_id}", now)
            for observe in self.observers:
                observe(job, now)

    def _requeue(self, job: DeliveryJob, ready_at: int, **fields) -> None:
        job.ready_at = ready_at
        # Record first: once the job is in the queue another worker may finish it, and must have the last word.
        self._update(job, ready_at=ready_at, **fields)
        self.queue.push(job)

    def _update(self, job: DeliveryJob, **fields) -> None:
        with self._lock:
            record = self._notifications[job.message.notification_id]["deliveries"][job.message.channel.value]
            record.update(attempts=job.attempts, **fields)

    def run_until_idle(self, advance: Callable[[int], None], until: int | None = None,
                       max_steps: int = 10_000) -> int:
        """Simulation helper: process, jump the (fake) clock to the next ready job, repeat.

        ``advance`` is ``FakeClock.advance``. With ``until``, stop before any job
        that becomes ready after that time and leave the clock at ``until``, which
        is how a test lets the worker "run in the background" up to a moment.
        Returns the number of jobs run.
        """
        total = 0
        for _ in range(max_steps):
            total += self.process_due()
            nxt = self.queue.next_ready_at()
            now = self.clock.now_ms()
            if nxt is None or (until is not None and nxt > until):
                if until is not None and until > now:
                    advance(until - now)
                return total
            if nxt > now:
                advance(nxt - now)
        raise RuntimeError("queue did not drain")

    def redrive(self, job_id: str) -> dict:
        """Move a dead-lettered job back to the queue (after the cause is fixed); quiet hours still apply."""
        with self._lock:
            job = self.dead_letters.take(job_id)  # KeyError -> 404
            job.attempts = 0
            self._requeue(job, self.clock.now_ms(), status="queued")
            return job.as_dict()

    # -- reading -------------------------------------------------------------------------
    def get(self, notification_id: str) -> dict:
        """The notification's record; ``KeyError`` if unknown."""
        with self._lock:
            return copy.deepcopy(self._notifications[notification_id])

    def stats(self) -> dict:
        """Delivery counts by status, queue sizes and provider sends."""
        with self._lock:
            counts = dict.fromkeys(STATUSES, 0)
            for n in self._notifications.values():
                for d in n["deliveries"].values():
                    counts[d["status"]] += 1
            return {
                "notifications": len(self._notifications),
                "deliveries": counts,
                "queued_jobs": len(self.queue),
                "dead_letters": len(self.dead_letters),
                "provider_sends": {c.value: len(p.sent) for c, p in self.providers.items()},
                "provider_attempts": {c.value: p.attempts for c, p in self.providers.items()},
            }


__all__ = ["NotificationService", "STATUSES", "TemplateError"]
