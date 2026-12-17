"""Deterministic scenarios shared by the golden-file generator and its test.

The last three (partitioning, receipts and breakers, the load simulation) are the
"Going deeper" numbers: the README tables and the scaling diagram read them.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. A change to back-off timing, queue
order, quiet-hours arithmetic or template wording shows up as a JSON diff:
exactly the changes that surprise users ("why did I get this at 3 am?").

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from notifications import (
    Channel,
    DeliveryJob,
    DeliveryQueue,
    FakeClock,
    Message,
    NotificationService,
    Priority,
    RateLimiter,
    RetryPolicy,
    UserProfile,
    sample_registry,
)
from notifications.partitioning import ConsumerGroup, partition_for, partitions_needed, skew_report
from notifications.providers import CircuitBreaker
from notifications.receipts import ReceiptTracker
from notifications.simulation import run_all

MIN = 60_000
HOUR = 60 * MIN
DAY0 = 1_767_571_200_000  # 2026-01-05 00:00 UTC, a Monday


def clock_label(ms: int) -> str:
    """``"d0 23:05:00"``: day offset from DAY0 and UTC time, for readable golden files."""
    seconds = (ms - DAY0) // 1_000
    minutes = seconds // 60
    return f"d{minutes // 1_440} {minutes % 1_440 // 60:02d}:{minutes % 60:02d}:{seconds % 60:02d}"


def backoff_schedule():
    """Delays before each retry: default policy, a capped one and a jittered one."""
    default = RetryPolicy()
    capped = RetryPolicy(max_attempts=10, base_delay_ms=500, multiplier=3, max_delay_ms=30_000)
    jittered = RetryPolicy(jitter_percent=20, seed=7)
    return {
        "default": {"max_attempts": default.max_attempts, "delays_ms": [default.delay_ms(a) for a in range(1, 9)]},
        "base500_x3_cap30s": [capped.delay_ms(a) for a in range(1, 9)],
        "default_jitter20_seed7": [jittered.delay_ms(a) for a in range(1, 9)],
    }


def queue_order():
    """Jobs pushed with mixed priorities and ready times; what comes out at three moments."""
    q = DeliveryQueue()
    plan = [("digest", Priority.LOW, 0), ("shipped", Priority.NORMAL, 0), ("follower", Priority.NORMAL, 0),
            ("retry_of_receipt", Priority.HIGH, 5_000), ("login_code", Priority.URGENT, 2_000),
            ("price_alert", Priority.HIGH, 0), ("after_quiet", Priority.NORMAL, 60_000)]
    for name, prio, ready_at in plan:
        q.push(DeliveryJob(name, Message("n", "u", Channel.PUSH, "t", None, name), prio, ready_at))
    out = {}
    for now in (0, 5_000, 60_000):
        popped = []
        while (job := q.pop_ready(now)) is not None:
            popped.append(job.job_id)
        out[f"at_{now}ms"] = popped
    return {"pushed": [[n, p.name.lower(), r] for n, p, r in plan], "popped": out}


def retry_timeline():
    """SMS fails twice then succeeds; email's provider is down until the job is dead-lettered."""
    clock = FakeClock(DAY0 + 12 * HOUR)
    svc = NotificationService(clock, sample_registry(), retry=RetryPolicy(max_attempts=5))
    svc.preferences.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100"))
    svc.providers[Channel.SMS].fail_next(2)
    svc.providers[Channel.EMAIL].always_fail = True
    start = clock.now_ms()
    n = svc.send("ana", "order_shipped", {"name": "Ana", "order_id": 42, "eta": "Friday"})
    svc.run_until_idle(clock.advance)
    record = svc.get(n["notification_id"])
    [dead] = svc.dead_letters.jobs()
    return {
        "policy": {"max_attempts": 5, "base_delay_ms": 1_000, "multiplier": 2},
        "sms": {"status": record["deliveries"]["sms"]["status"], "attempts": record["deliveries"]["sms"]["attempts"],
                "sent_after_ms": record["deliveries"]["sms"]["sent_at"] - start},
        "email": {"status": record["deliveries"]["email"]["status"],
                  "attempt_offsets_ms": [e["at"] - start for e in dead.errors],
                  "last_error": dead.errors[-1]["error"]},
        "push": record["deliveries"]["push"]["status"],
    }


def delivery_day():
    """One day for three users: quiet hours in two time zones, an opt-out, a retry storm,
    a duplicate request and a rate limit. Every send and its outcome, then every delivery."""
    clock = FakeClock(DAY0)
    svc = NotificationService(clock, sample_registry(), rate_limiter=RateLimiter(clock, limit=3, window_ms=HOUR))
    prefs = svc.preferences
    prefs.set_profile(UserProfile("ana", email="ana@example.com", phone="+15550100", push_token="tok-ana",
                                  quiet_start_minute=22 * 60, quiet_end_minute=7 * 60))
    prefs.set_profile(UserProfile("bo", email="bo@example.com", push_token="tok-bo", utc_offset_minutes=-300,
                                  quiet_start_minute=22 * 60, quiet_end_minute=7 * 60))
    prefs.set_profile(UserProfile("cy", email="cy@example.com", phone="+15550199", utc_offset_minutes=330))
    prefs.opt_out("cy", category="marketing")
    order = {"name": "Ana", "order_id": 42, "eta": "Friday"}
    script = [
        (1 * 60, "ana", "order_shipped", order, None, "normal", "order-42"),          # 01:00 quiet -> 07:00
        (1 * 60 + 1, "ana", "order_shipped", order, None, "normal", "order-42"),      # client retry: duplicate
        (1 * 60 + 2, "ana", "login_code", {"code": "481516"}, ["sms"], "urgent", None),  # urgent: now
        (4 * 60, "bo", "weekly_digest", {"name": "Bo", "count": 5}, None, "low", None),  # 23:00 in New York
        (9 * 60, "cy", "weekly_digest", {"name": "Cy", "count": 2}, None, "low", None),  # opted out
        (9 * 60 + 5, "cy", "login_code", {"code": "271828"}, None, "urgent", None),    # security: always
        *[(10 * 60 + i, "ana", "new_follower", {"follower": f"user{i}"}, None, "normal", None) for i in range(5)],
        (13 * 60, "bo", "order_shipped", {"name": "Bo", "order_id": 7, "eta": "today"}, ["email"], "high", None),
    ]
    sends = []
    for minute, user, template, variables, channels, prio, key in script:
        # The worker runs "in the background" until the moment of the next request.
        svc.run_until_idle(clock.advance, until=DAY0 + minute * MIN)
        if minute == 13 * 60:
            svc.providers[Channel.EMAIL].fail_next(2)
        r = svc.send(user, template, variables, channels, prio, key)
        svc.process_due()
        sends.append({
            "at": clock_label(clock.now_ms()), "user": user, "template": template, "priority": prio,
            "notification_id": r["notification_id"], "duplicate": r["duplicate"],
            "outcome": {c: d["status"] if d["ready_at"] is None or d["status"] != "scheduled"
                        else f"scheduled {clock_label(d['ready_at'])}" for c, d in r["deliveries"].items()},
        })
    svc.run_until_idle(clock.advance)
    deliveries = sorted(
        ({"at": clock_label(s["at"]), "channel": s["channel"], "user": s["user_id"],
          "notification_id": s["notification_id"]} for p in svc.providers.values() for s in p.sent),
        key=lambda d: (d["at"], d["notification_id"], d["channel"]),
    )
    users = [prefs.profile(u).as_dict() for u in ("ana", "bo", "cy")]
    return {"users": users, "sends": sends, "deliveries": deliveries, "stats": svc.stats()}


def template_renders():
    """Every sample template rendered on each of its channels with fixed variables."""
    registry = sample_registry()
    variables = {"name": "Ana", "order_id": 42, "eta": "Friday", "code": "123456", "count": 3, "follower": "bo"}
    out = {}
    for name in ("order_shipped", "login_code", "weekly_digest", "new_follower"):
        tpl = registry.get(name)
        out[name] = {"category": tpl.category, **{
            c.value: dict(zip(("subject", "body"), registry.render(name, c, variables))) for c in tpl.channels()}}
    return out


def partitioning():
    """Where keys land, how skewed it is, and what a rebalance moves (sticky vs range)."""
    users = [f"u{n}" for n in range(100_000)]
    hot = users[:50_000] + ["celebrity"] * 50_000  # one key is half the traffic
    moves = {}
    for strategy in ("sticky", "range"):
        group = ConsumerGroup(64)
        group.rebalance([f"w{i}" for i in range(4)], strategy)
        steps = []
        for workers in ([f"w{i}" for i in range(5)], [f"w{i}" for i in range(8)],
                        [f"w{i}" for i in range(8) if i != 3]):
            steps.append({"workers": len(workers), **group.rebalance(workers, strategy)})
        moves[strategy] = steps
    return {
        "partition_of": {k: partition_for(k, 16) for k in ("ana", "bo", "cy", "u42", "campaign:7")},
        "uniform_16": skew_report(users, 16),
        "uniform_256": skew_report(users, 256),
        "one_hot_key_16": skew_report(hot, 16),
        "rebalance_64_partitions": moves,
        "partitions_needed": {str(peak): partitions_needed(peak, 2_000) for peak in (5_000, 50_000, 500_000)},
    }


def receipts_and_breakers():
    """Callback outcomes for a scripted, out-of-order sequence, and a breaker's state timeline."""
    callbacks = [("SM2", "delivered", 900, "a"), ("SM1", "sent", 100, "b"), ("SM1", "sent", 100, "b"),
                 ("SM1", "delivered", 800, "c"), ("SM2", "sent", 150, "d"), ("SM3", "read", 2_000, "e"),
                 ("SM1", "sent", 120, "f")]
    merged = {}
    for merge in ("max", "last"):
        t = ReceiptTracker(merge)
        t.register_send("n1:sms", "sms", "SM1", 0)
        t.register_send("n2:sms", "sms", "SM2", 0)
        results = [t.on_callback("sms", mid, status, at, cb) for mid, status, at, cb in callbacks]
        t.register_send("n3:sms", "sms", "SM3", 50)  # its callback arrived before this record
        merged[merge] = {"results": results, "final": {k: t.status(k) for k in ("n1:sms", "n2:sms", "n3:sms")},
                         "counts": dict(sorted(t.counts.items()))}
    breaker = CircuitBreaker(failure_ratio=0.5, window=10, min_calls=5, open_ms=1_000, half_open_probes=2)
    timeline = []
    script = [(t, False) for t in range(0, 60, 10)] + [(1_100, True), (1_150, False), (2_200, True),
                                                         (2_250, True), (2_300, True)]
    for t, ok in script:
        allowed = breaker.allow(t)
        if allowed:
            (breaker.record_success if ok else breaker.record_failure)(t)
        timeline.append({"t_ms": t, "allowed": allowed, "ok": ok if allowed else None, "state": breaker.state(t)})
    return {"receipts": merged, "breaker": timeline, "breaker_transitions": breaker.transitions}


def load_simulation():
    """The whole ``make load-test`` simulation: three tables' numbers (virtual clock, seeded)."""
    return run_all()


#: name -> function; one golden file per entry.
SCENARIOS = {
    "backoff_schedule": backoff_schedule,
    "queue_order": queue_order,
    "retry_timeline": retry_timeline,
    "delivery_day": delivery_day,
    "template_renders": template_renders,
    "partitioning": partitioning,
    "receipts_and_breakers": receipts_and_breakers,
    "load_simulation": load_simulation,
}
