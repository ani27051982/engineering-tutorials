"""Reference implementations for the microservices resilience lessons.

Group ``microservices_resilience``: ``bulkhead``, ``ratelimiter``, ``timeout``,
``fallback`` and ``healthcheck``. The contract every language follows is
``designpatterns/contracts/microservices_resilience.md``; when that file and
the generated fixtures disagree, the fixtures win.

``tools/generate_fixtures.py`` imports this module and calls :func:`extend`,
which adds one new key per pattern (``files["bulkhead"] = ...``) and never
touches an existing key. Everything here is deliberately plain: integers only
(time in milliseconds, tokens in milli-tokens), no real clock, no threads.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque

ERROR = "error"


class _Fail(Exception):
    """Any operation the contract says must fail."""


# --------------------------------------------------------------------------
# bulkhead
# --------------------------------------------------------------------------
class RefBulkhead:
    """max_concurrent slots plus a FIFO queue of at most max_queue waiting calls."""

    def __init__(self, max_concurrent, max_queue):
        if max_concurrent < 1 or max_queue < 0:
            raise _Fail
        self.max_concurrent, self.max_queue = max_concurrent, max_queue
        self.active, self.queue, self.rejected = [], deque(), 0

    def acquire(self, call_id):
        if call_id in self.active or call_id in self.queue:
            raise _Fail
        if len(self.active) < self.max_concurrent:
            self.active.append(call_id)
            return "active"
        if len(self.queue) < self.max_queue:
            self.queue.append(call_id)
            return "queued"
        self.rejected += 1
        return "rejected"

    def release(self, call_id):
        if call_id not in self.active:
            raise _Fail
        self.active.remove(call_id)
        if self.queue:
            promoted = self.queue.popleft()
            self.active.append(promoted)
            return promoted
        return None


def bulkhead_cases():
    def run(ops):
        registry, out = {}, []
        for op, name, *args in ops:
            try:
                if op == "register":
                    if name in registry:
                        raise _Fail
                    registry[name] = RefBulkhead(*args)
                    out.append(None)
                    continue
                if name not in registry:
                    raise _Fail
                b = registry[name]
                if op == "acquire":
                    out.append(b.acquire(args[0]))
                elif op == "release":
                    out.append(b.release(args[0]))
                elif op == "active":
                    out.append(len(b.active))
                elif op == "queued":
                    out.append(len(b.queue))
                elif op == "rejected":
                    out.append(b.rejected)
                elif op == "saturated":
                    out.append(len(b.active) == b.max_concurrent)
                else:
                    raise AssertionError(op)
            except _Fail:
                out.append(ERROR)
        return out

    scripts = [
        ("slots fill, then the queue, then calls are rejected", [
            ["register", "payments", 2, 1],
            ["acquire", "payments", "p1"], ["acquire", "payments", "p2"], ["acquire", "payments", "p3"],
            ["acquire", "payments", "p4"],
            ["active", "payments"], ["queued", "payments"], ["rejected", "payments"], ["saturated", "payments"],
        ]),
        ("release hands the slot to the oldest queued call", [
            ["register", "payments", 1, 2],
            ["acquire", "payments", "a"], ["acquire", "payments", "b"], ["acquire", "payments", "c"],
            ["release", "payments", "a"], ["active", "payments"], ["queued", "payments"],
            ["release", "payments", "b"], ["release", "payments", "c"],
            ["active", "payments"], ["saturated", "payments"],
        ]),
        ("a slow payments dependency cannot exhaust catalog", [
            ["register", "payments", 1, 0], ["register", "catalog", 2, 0],
            ["acquire", "payments", "p1"], ["acquire", "payments", "p2"],
            ["acquire", "catalog", "c1"], ["acquire", "catalog", "c2"], ["acquire", "catalog", "c3"],
            ["rejected", "payments"], ["rejected", "catalog"],
            ["release", "catalog", "c1"], ["acquire", "catalog", "c4"],
            ["saturated", "payments"], ["release", "payments", "p1"], ["acquire", "payments", "p3"],
        ]),
        ("zero queue rejects at once and a rejected id may try again", [
            ["register", "catalog", 1, 0],
            ["acquire", "catalog", "a"], ["acquire", "catalog", "b"],
            ["release", "catalog", "a"], ["acquire", "catalog", "b"], ["rejected", "catalog"],
        ]),
        ("invalid settings, unknown names and bad ids fail", [
            ["register", "payments", 0, 1], ["register", "payments", 1, -1],
            ["register", "payments", 1, 1], ["register", "payments", 2, 2],
            ["acquire", "shipping", "x"], ["release", "payments", "nobody"],
            ["acquire", "payments", "a"], ["acquire", "payments", "b"],
            ["acquire", "payments", "a"], ["acquire", "payments", "b"], ["release", "payments", "b"],
            ["active", "payments"], ["queued", "payments"],
        ]),
    ]
    return {"cases": [{"name": n, "ops": o, "expected": run(o)} for n, o in scripts]}


# --------------------------------------------------------------------------
# ratelimiter
# --------------------------------------------------------------------------
MILLI = 1000  # milli-tokens per token: refill_per_second tokens/s == refill_per_second milli-tokens/ms


class RefRateLimiter:
    """One token bucket per API key; buckets start full on the key's first request."""

    def __init__(self, capacity, refill_per_second, now=0):
        if capacity < 1 or refill_per_second < 1:
            raise _Fail
        self.default = (capacity, refill_per_second)
        self.overrides, self.buckets, self.now = {}, {}, now

    def _limits(self, key):
        return self.overrides.get(key, self.default)

    def _bucket(self, key):
        if key not in self.buckets:
            cap, _ = self._limits(key)
            self.buckets[key] = {"milli": cap * MILLI, "last": self.now}
        b = self.buckets[key]
        cap, rate = self._limits(key)
        elapsed = self.now - b["last"]
        if elapsed > 0:  # a clock that went backwards adds nothing and does not move `last` back
            b["milli"] = min(cap * MILLI, b["milli"] + elapsed * rate)
            b["last"] = self.now
        return b

    def try_acquire(self, key):
        if not key:
            raise _Fail
        b = self._bucket(key)
        _, rate = self._limits(key)
        if b["milli"] >= MILLI:
            b["milli"] -= MILLI
            return {"allowed": True, "retry_after_ms": 0, "remaining": b["milli"] // MILLI}
        deficit = MILLI - b["milli"]
        return {"allowed": False, "retry_after_ms": -(-deficit // rate), "remaining": 0}

    def set_override(self, key, capacity, refill_per_second):
        if not key or capacity < 1 or refill_per_second < 1:
            raise _Fail
        if key in self.buckets:
            b = self._bucket(key)  # settle the old rate up to now first
            self.overrides[key] = (capacity, refill_per_second)
            b["milli"] = min(b["milli"], capacity * MILLI)  # never raised, only clamped
        else:
            self.overrides[key] = (capacity, refill_per_second)


def ratelimiter_cases():
    def run(args, ops):
        limiter, out = RefRateLimiter(args["capacity"], args["refill_per_second"]), []
        for op, t, *rest in ops:
            limiter.now = t
            try:
                out.append(getattr(limiter, op)(*rest))
            except _Fail:
                out.append(ERROR)
        return out

    def req(t, key, n=1):
        return [["try_acquire", t, key]] * n

    scripts = [
        ("burst up to capacity, then retry_after counts down", {"capacity": 3, "refill_per_second": 1},
         req(0, "key-a", 4) + req(250, "key-a") + req(1000, "key-a") + req(1000, "key-a")),
        ("api keys are independent", {"capacity": 2, "refill_per_second": 1},
         req(0, "key-a", 3) + req(0, "key-b") + req(500, "key-a") + req(500, "key-b")),
        ("refill is capped at capacity", {"capacity": 2, "refill_per_second": 10},
         req(0, "key-a", 2) + req(10_000, "key-a", 3)),
        ("fractional refill is kept and retry_after rounds up", {"capacity": 1, "refill_per_second": 3},
         req(0, "key-a", 2) + req(333, "key-a") + req(334, "key-a") + req(500, "key-a") + req(1000, "key-a")),
        ("per-key override raises one key and clamps another", {"capacity": 2, "refill_per_second": 1},
         [["set_override", 0, "partner", 5, 5]] + req(0, "partner", 6) + req(0, "free", 3)
         + req(0, "big") + [["set_override", 1000, "big", 1, 1]] + req(1000, "big", 2)),
        ("invalid overrides and empty keys fail", {"capacity": 1, "refill_per_second": 1},
         [["set_override", 0, "k", 0, 1], ["set_override", 0, "k", 1, 0], ["set_override", 0, "", 1, 1]]
         + req(0, "") + req(0, "k")),
    ]
    return {"cases": [{"name": n, "args": a, "ops": o, "expected": run(a, o)} for n, a, o in scripts]}


# --------------------------------------------------------------------------
# timeout
# --------------------------------------------------------------------------
def timeout_cases():
    def run(budget, calls):
        now, deadline, out = 0, budget, []
        for call in calls:
            remaining = max(0, deadline - now)
            if remaining == 0:
                out.append({"result": "skipped", "timeout_ms": 0, "remaining_ms": 0})
                continue
            limit = min(remaining, call["timeout_ms"]) if "timeout_ms" in call else remaining
            if call["duration_ms"] > limit:
                now += limit  # the caller stops waiting at its timeout
                result = "timeout"
            else:
                now += call["duration_ms"]  # finishing exactly at the limit is still in time
                result = "ok"
            out.append({"result": result, "timeout_ms": limit, "remaining_ms": max(0, deadline - now)})
        return out

    def c(service, duration, timeout=None):
        call = {"service": service, "duration_ms": duration}
        if timeout is not None:
            call["timeout_ms"] = timeout
        return call

    scripts = [
        ("every call fits in the budget", 1000, [c("pricing", 200), c("inventory", 300), c("reviews", 100)]),
        ("a per-call timeout cuts one slow call", 1000,
         [c("pricing", 200, 300), c("reviews", 900, 300), c("inventory", 100, 300)]),
        ("the remaining budget is passed down and the request stops early", 1000,
         [c("pricing", 600), c("inventory", 700), c("reviews", 50)]),
        ("a call finishing exactly at its timeout succeeds", 500,
         [c("pricing", 200, 200), c("inventory", 300), c("reviews", 1)]),
        ("a per-call timeout above the remaining budget uses the budget", 300,
         [c("pricing", 250, 1000), c("inventory", 100, 1000), c("reviews", 10, 1000)]),
    ]
    return {"cases": [{"name": n, "budget_ms": b, "calls": cs, "expected": run(b, cs)} for n, b, cs in scripts]}


# --------------------------------------------------------------------------
# fallback
# --------------------------------------------------------------------------
def fallback_cases():
    def run(default, requests):
        cache, out = {}, []
        for r in requests:
            if r["primary"] == "ok":
                cache[r["key"]] = r["value"]
                out.append({"value": r["value"], "source": "primary"})
            elif r["key"] in cache:
                out.append({"value": cache[r["key"]], "source": "cache"})
            elif default is not None:
                out.append({"value": default, "source": "default"})
            else:
                out.append(ERROR)
        return out

    def ok(key, value):
        return {"key": key, "primary": "ok", "value": value}

    def fail(key):
        return {"key": key, "primary": "fail"}

    scripts = [
        ("a healthy primary is always used", "bestsellers", [ok("u1", "recs-u1-v1"), ok("u1", "recs-u1-v2")]),
        ("a failing primary serves the last known good value", "bestsellers",
         [ok("u1", "recs-u1-v1"), fail("u1"), fail("u1"), ok("u1", "recs-u1-v2"), fail("u1")]),
        ("a cache miss moves on to the static default", "bestsellers",
         [ok("u1", "recs-u1-v1"), fail("u2"), fail("u1")]),
        ("the cache is per key", "bestsellers",
         [ok("u1", "recs-u1-v1"), ok("u2", "recs-u2-v1"), fail("u2"), fail("u1")]),
        ("no fallback left is an error", None, [fail("u1"), ok("u1", "recs-u1-v1"), fail("u1"), fail("u2")]),
    ]
    return {"cases": [{"name": n, "default": d, "requests": r, "expected": run(d, r)} for n, d, r in scripts]}


# --------------------------------------------------------------------------
# healthcheck
# --------------------------------------------------------------------------
def healthcheck_cases():
    def run(ttl, components, ops):
        scripted = {name: "UP" for name, _ in components}
        critical = dict(components)
        runs = {name: 0 for name, _ in components}
        cache = {}  # name -> (status, checked_at)
        live, out = True, []
        for op, *args in ops:
            if op == "set":
                scripted[args[0]] = args[1]
                out.append(None)
            elif op == "set_live":
                live = args[0]
                out.append(None)
            elif op == "runs":
                out.append(runs[args[0]])
            elif op == "liveness":
                out.append({"status": "UP", "http_status": 200} if live else {"status": "DOWN", "http_status": 503})
            elif op == "readiness":
                now, statuses = args[0], {}
                for name in sorted(scripted):
                    hit = cache.get(name)
                    if hit is not None and now - hit[1] < ttl:
                        statuses[name] = hit[0]
                        continue
                    runs[name] += 1
                    status = "UP" if scripted[name] == "UP" else "DOWN"  # "THROW" counts as DOWN
                    cache[name] = (status, now)
                    statuses[name] = status
                if any(s == "DOWN" and critical[n] for n, s in statuses.items()):
                    overall = "DOWN"
                elif any(s == "DOWN" for s in statuses.values()):
                    overall = "DEGRADED"
                else:
                    overall = "UP"
                out.append({"status": overall, "http_status": 503 if overall == "DOWN" else 200,
                            "components": statuses})
            else:
                raise AssertionError(op)
        return out

    standard = [["database", True], ["payments-api", True], ["recommendations", False]]
    scripts = [
        ("everything up", 0, standard, [["readiness", 0], ["liveness", 0]]),
        ("a non-critical component down is degraded", 0, standard,
         [["set", "recommendations", "DOWN"], ["readiness", 0], ["liveness", 0]]),
        ("a critical component down fails readiness but not liveness", 0, standard,
         [["set", "database", "DOWN"], ["set", "recommendations", "DOWN"], ["readiness", 0], ["liveness", 0],
          ["set", "database", "UP"], ["readiness", 1]]),
        ("results are cached for the ttl", 1000, standard,
         [["readiness", 0], ["set", "payments-api", "DOWN"], ["readiness", 500], ["runs", "payments-api"],
          ["readiness", 999], ["readiness", 1000], ["runs", "payments-api"], ["set", "payments-api", "UP"],
          ["readiness", 1500], ["readiness", 2000]]),
        ("a check that throws is down and a broken process fails liveness", 0, standard,
         [["set", "recommendations", "THROW"], ["readiness", 0], ["set_live", False], ["liveness", 0],
          ["readiness", 0]]),
        ("no components is up", 0, [], [["readiness", 0], ["liveness", 0]]),
    ]
    return {"cases": [{"name": n, "ttl_ms": t, "components": c, "ops": o, "expected": run(t, c, o)}
                      for n, t, c, o in scripts]}


def extend(files: dict) -> None:
    """Add this group's fixtures (new keys only)."""
    for key, build in (("bulkhead", bulkhead_cases), ("ratelimiter", ratelimiter_cases),
                       ("timeout", timeout_cases), ("fallback", fallback_cases),
                       ("healthcheck", healthcheck_cases)):
        if key in files:
            raise SystemExit(f"fixture {key!r} already exists")
        files[key] = build()
