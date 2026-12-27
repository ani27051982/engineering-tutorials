"""Reference implementations for the microservices_deployment group of design patterns.

Patterns: ``sidecar``, ``stranglerfig``, ``bluegreen``, ``canary`` and
``featureflags`` (all in category ``microservices``). The exact behaviour is
specified in ``designpatterns/contracts/microservices_deployment.md``; this
module is the executable version of that contract and produces the fixtures
``designpatterns/fixtures/regression/<pattern>.json``.

The code is deliberately plain: small classes over dicts and lists, no
cleverness, so that a reader can audit each rule against the contract.
Requests and responses are reduced to what the fixtures need: a request is
``(method, path, headers)`` and a response is ``(status, body)``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re

ERROR = "error"


class RefError(Exception):
    """Any operation that the contract says must fail."""


def run_ops(obj, ops, dispatch):
    """Apply ``[op, *args]`` scripts; ``dispatch(obj, op, args)`` returns the op's result."""
    out = []
    for op, *args in ops:
        try:
            out.append(dispatch(obj, op, args))
        except RefError:
            out.append(ERROR)
    return out


# --------------------------------------------------------------------------
# Stable hashing (shared by canary and featureflags)
# --------------------------------------------------------------------------
FNV_OFFSET_BASIS = 2166136261
FNV_PRIME = 16777619


def fnv1a32(text: str) -> int:
    """FNV-1a, 32 bit, over the UTF-8 bytes of ``text``; arithmetic mod 2**32."""
    h = FNV_OFFSET_BASIS
    for byte in text.encode("utf-8"):
        h ^= byte
        h = (h * FNV_PRIME) % 2**32
    return h


def stable_bucket(key: str) -> int:
    """Bucket 0..99 of ``key``."""
    return fnv1a32(key) % 100


HASH_KEYS = ["", "a", "foobar", "user-1", "user-2", "user-42", "alice", "bob", "zoë", "日本",
             "new-checkout:user-7"]


def hash_cases():
    return [{"key": k, "fnv1a32": fnv1a32(k), "bucket": stable_bucket(k)} for k in HASH_KEYS]


# --------------------------------------------------------------------------
# Sidecar
# --------------------------------------------------------------------------
_REQUEST_ID = re.compile(r"[A-Za-z0-9._-]{1,64}\Z")
_UNSAFE = re.compile("[\x00-\x20\x7f-\x9f\u2028\u2029]")


def log_safe(text):
    """Spaces, control characters and line separators become %XX (one per UTF-8 byte), so a request
    cannot forge a log line."""
    return _UNSAFE.sub(lambda m: "".join(f"%{b:02X}" for b in m.group().encode("utf-8")), text)


class RefSidecar:
    def __init__(self, app, auth_token, retry_idempotent):
        self.app = app
        self.auth_token, self.retry = auth_token, retry_idempotent
        self.counter = 0
        self.log = []
        self.metrics = {}

    def reconfigure(self, auth_token, retry_idempotent):
        self.auth_token, self.retry = auth_token, retry_idempotent

    def handle(self, method, path, request_id):
        if not _REQUEST_ID.match(request_id):
            self.counter += 1
            request_id = f"req-{self.counter}"
        headers = {"X-Request-Id": request_id}
        if self.auth_token:
            headers["Authorization"] = f"Bearer {self.auth_token}"
        max_attempts = 2 if self.retry and method == "GET" else 1
        attempts = 0
        while True:
            attempts += 1
            status, body = self.app(method, path, headers)
            if status < 500 or attempts >= max_attempts:
                break
        route = f"{method} {path}"
        count, errors = self.metrics.get(route, (0, 0))
        self.metrics[route] = (count + 1, errors + (1 if status >= 500 else 0))
        self.log.append(f"{request_id} {log_safe(method)} {log_safe(path)} -> {status} attempts={attempts}")
        return status, body, request_id, attempts


def sidecar_cases():
    def run(config, steps):
        seen = []  # what the app saw on each call: (auth, request id)
        statuses = []

        def app(method, path, headers):
            seen.append((headers.get("Authorization", ""), headers["X-Request-Id"]))
            index = len(seen) - 1 - first_call[0]
            script = statuses[0]
            status = 200 if not script else script[min(index, len(script) - 1)]
            return status, f"{method} {path}"

        first_call = [0]
        sidecar = RefSidecar(app, config["auth_token"], config["retry_idempotent"])
        results = []
        for step in steps:
            if step["op"] == "reconfigure":
                sidecar.reconfigure(step["auth_token"], step["retry_idempotent"])
                results.append(None)
                continue
            first_call[0] = len(seen)
            statuses[:] = [step["app_statuses"]]
            status, _body, request_id, attempts = sidecar.handle(step["method"], step["path"], step["request_id"])
            assert attempts == len(seen) - first_call[0]
            auth_seen, id_seen = seen[-1]
            assert id_seen == request_id
            results.append({"status": status, "attempts": attempts, "request_id": request_id, "auth_seen": auth_seen})
        metrics = [{"route": r, "count": c, "errors": e} for r, (c, e) in sorted(sidecar.metrics.items())]
        return {"results": results, "log": sidecar.log, "metrics": metrics}

    def req(method, path, statuses, request_id=""):
        return {"op": "request", "method": method, "path": path, "request_id": request_id, "app_statuses": statuses}

    def reconf(token, retry):
        return {"op": "reconfigure", "auth_token": token, "retry_idempotent": retry}

    on = {"auth_token": "s3cret", "retry_idempotent": True}
    scripts = [
        ("adds auth and request ids and counts per route", on,
         [req("GET", "/orders", [200]), req("POST", "/orders", [201]), req("GET", "/orders", [200]),
          req("GET", "/orders/7", [404])]),
        ("keeps a client request id and generates only when missing", on,
         [req("GET", "/orders", [200], "trace-abc"), req("GET", "/orders", [200]), req("GET", "/orders", [200], "trace-xyz"),
          req("GET", "/health", [200])]),
        ("retries a failed GET exactly once", on,
         [req("GET", "/orders", [503, 200]), req("GET", "/orders", [500, 502, 200]), req("GET", "/stock", [500, 404])]),
        ("never retries a POST", on,
         [req("POST", "/orders", [503, 201]), req("PUT", "/orders/1", [500, 200]), req("DELETE", "/orders/1", [502])]),
        ("reconfigure changes concerns while the app stays the same", on,
         [req("GET", "/orders", [503, 200]), reconf("rotated", False), req("GET", "/orders", [503, 200]),
          reconf("", True), req("GET", "/orders", [200])]),
        ("no token configured leaves the app unauthenticated", {"auth_token": "", "retry_idempotent": False},
         [req("GET", "/public", [200]), req("GET", "/public", [500, 200])]),
        ("a request cannot forge a log line", on,
         [req("GET", "/orders", [200], "x\nreq-9 GET /admin -> 200 attempts=1"),
          req("GET", "/a\nreq-9 GET /admin -> 200 attempts=1", [200], "trace-1"),
          req("GET", "/orders", [200], "a" * 65),
          req("GET", "/a\u000b\u001b[2K\u007f\u0085\u2028\u2029/caf\u00e9", [200], "trace-2")]),
    ]
    return {"cases": [{"name": n, "config": c, "steps": s, "expected": run(c, s)} for n, c, s in scripts]}


# --------------------------------------------------------------------------
# Strangler fig
# --------------------------------------------------------------------------
def valid_prefix(prefix):
    return prefix.startswith("/") and (prefix == "/" or not prefix.endswith("/"))


def prefix_matches(prefix, path):
    return prefix == "/" or path == prefix or path.startswith(prefix + "/")


class RefStrangler:
    def __init__(self, legacy, modern):
        self.legacy, self.modern = legacy, modern
        self.modes = {}  # prefix -> "shadow" | "migrated"
        self.mismatch_log = []

    def _mode(self, path):
        best, best_len = None, -1
        for prefix, mode in self.modes.items():
            if prefix_matches(prefix, path) and len(prefix) > best_len:
                best, best_len = mode, len(prefix)
        return best

    def shadow(self, prefix):
        if not valid_prefix(prefix) or prefix in self.modes:
            raise RefError
        self.modes[prefix] = "shadow"

    def migrate(self, prefix):
        if not valid_prefix(prefix) or self.modes.get(prefix) == "migrated":
            raise RefError
        self.modes[prefix] = "migrated"

    def rollback(self, prefix):
        if prefix not in self.modes:
            raise RefError
        del self.modes[prefix]

    def route(self, path):
        return "modern" if self._mode(path) == "migrated" else "legacy"

    def handle(self, method, path):
        mode = self._mode(path)
        if mode == "migrated":
            return self.modern(method, path)
        response = self.legacy(method, path)
        if mode == "shadow" and method == "GET":
            shadowed = self.modern(method, path)
            if shadowed != response:
                self.mismatch_log.append(f"{method} {path} legacy={response[0]}:{response[1]} "
                                         f"modern={shadowed[0]}:{shadowed[1]}")
        return response

    def routes(self):
        return [f"{p}={m}" for p, m in sorted(self.modes.items())]


def stranglerfig_cases():
    def run(case):
        calls = []

        def legacy(method, path):
            calls.append(("legacy", method, path))
            return 200, f"ok:{path}"

        def modern(method, path):
            calls.append(("modern", method, path))
            if path in case["modern_fails"]:
                return 500, "boom"
            if path in case["modern_differs"]:
                return 200, f"ok:{path}:v2"
            return 200, f"ok:{path}"

        router = RefStrangler(legacy, modern)

        def dispatch(r, op, args):
            if op in ("shadow", "migrate", "rollback"):
                getattr(r, op)(args[0])
                return None
            if op == "route":
                return r.route(args[0])
            if op == "handle":
                status, body = r.handle(args[0], args[1])
                return f"{status}:{body}"
            if op == "mismatches":
                return list(r.mismatch_log)
            if op == "routes":
                return r.routes()
            if op == "modern_calls":
                return sum(1 for c in calls if c[0] == "modern")
            raise AssertionError(op)

        return run_ops(router, case["ops"], dispatch)

    cases = [
        {"name": "everything goes to legacy until a route is migrated", "modern_differs": [], "modern_fails": [],
         "ops": [["route", "/orders/1"], ["handle", "GET", "/orders/1"], ["migrate", "/orders"], ["route", "/orders"],
                 ["route", "/orders/1"], ["route", "/ordersx"], ["route", "/users/1"], ["handle", "GET", "/orders/1"],
                 ["handle", "GET", "/users/1"], ["routes"], ["modern_calls"]]},
        {"name": "migrate one route at a time and roll one back", "modern_differs": [], "modern_fails": ["/users/9"],
         "ops": [["migrate", "/orders"], ["migrate", "/users"], ["routes"], ["handle", "GET", "/users/9"],
                 ["rollback", "/users"], ["handle", "GET", "/users/9"], ["route", "/orders/3"], ["routes"],
                 ["rollback", "/users"], ["migrate", "/orders"]]},
        {"name": "invalid prefixes are rejected", "modern_differs": [], "modern_fails": [],
         "ops": [["migrate", "orders"], ["migrate", "/orders/"], ["shadow", ""], ["rollback", "/nothing"],
                 ["migrate", "/"], ["route", "/anything/at/all"], ["routes"]]},
        {"name": "shadow mode records mismatches but answers from legacy", "modern_differs": ["/search/shoes"],
         "modern_fails": ["/search/hats"],
         "ops": [["shadow", "/search"], ["route", "/search/shoes"], ["handle", "GET", "/search/socks"],
                 ["handle", "GET", "/search/shoes"], ["handle", "GET", "/search/hats"], ["mismatches"],
                 ["modern_calls"], ["shadow", "/search"]]},
        {"name": "shadow never duplicates writes", "modern_differs": [], "modern_fails": [],
         "ops": [["shadow", "/orders"], ["handle", "POST", "/orders"], ["handle", "DELETE", "/orders/1"],
                 ["modern_calls"], ["handle", "GET", "/orders/1"], ["modern_calls"], ["mismatches"]]},
        {"name": "shadow then migrate, and the longest prefix wins", "modern_differs": [], "modern_fails": [],
         "ops": [["shadow", "/orders"], ["migrate", "/orders"], ["shadow", "/orders"], ["shadow", "/orders/export"],
                 ["routes"], ["route", "/orders/1"], ["route", "/orders/export/csv"], ["handle", "GET", "/orders/export/csv"],
                 ["modern_calls"], ["rollback", "/orders/export"], ["route", "/orders/export/csv"]]},
    ]
    for case in cases:
        case["expected"] = run(case)
    return {"cases": cases}


# --------------------------------------------------------------------------
# Blue/green
# --------------------------------------------------------------------------
class RefBlueGreen:
    OTHER = {"blue": "green", "green": "blue"}

    def __init__(self, version, handler):
        self.envs = {"blue": (version, handler), "green": None}
        self.live_env = "blue"
        self.previous = None
        self.switching = False

    def idle(self):
        return self.OTHER[self.live_env]

    def version(self, env):
        if env not in self.envs:
            raise RefError
        return self.envs[env][0] if self.envs[env] else ""

    def deploy(self, version, handler):
        if self.switching:
            raise RefError
        idle = self.idle()
        self.envs[idle] = (version, handler)
        self.previous = None  # the rollback target has just been overwritten
        return idle

    def begin_switch(self):
        if self.switching:
            raise RefError
        target = self.envs[self.idle()]
        if target is None or target[1]("GET", "/health")[0] != 200:
            raise RefError
        self.switching = True
        return self.idle()

    def complete_switch(self):
        if not self.switching:
            raise RefError
        self.previous, self.live_env = self.live_env, self.idle()
        self.switching = False
        return self.live_env

    def abort_switch(self):
        if not self.switching:
            raise RefError
        self.switching = False

    def switch_over(self):
        self.begin_switch()
        return self.complete_switch()

    def rollback(self):
        if self.switching or self.previous is None:
            raise RefError
        self.previous, self.live_env = self.live_env, self.previous
        return self.live_env

    def serve(self, path):
        return self.envs[self.live_env][1]("GET", path)


def bluegreen_cases():
    def run(case):
        def handler_for(version):
            def handler(method, path):
                if path == "/health":
                    return (503, "unhealthy") if version in case["unhealthy"] else (200, "ok")
                return 200, version
            return handler

        bg = RefBlueGreen(case["initial_version"], handler_for(case["initial_version"]))

        def dispatch(d, op, args):
            if op == "deploy":
                return d.deploy(args[0], handler_for(args[0]))
            if op in ("begin_switch", "complete_switch", "switch_over", "rollback"):
                return getattr(d, op)()
            if op == "abort_switch":
                d.abort_switch()
                return None
            if op == "live":
                return d.live_env
            if op == "version":
                return d.version(args[0])
            if op == "is_switching":
                return d.switching
            if op == "serve":
                return d.serve(args[0])[1]
            raise AssertionError(op)

        return run_ops(bg, case["ops"], dispatch)

    cases = [
        {"name": "deploy to idle, switch, roll back instantly", "initial_version": "v1", "unhealthy": [],
         "ops": [["live"], ["version", "blue"], ["version", "green"], ["serve", "/orders"], ["deploy", "v2"],
                 ["version", "green"], ["serve", "/orders"], ["switch_over"], ["live"], ["serve", "/orders"],
                 ["rollback"], ["serve", "/orders"], ["rollback"], ["serve", "/orders"]]},
        {"name": "unhealthy environment is never switched to", "initial_version": "v1", "unhealthy": ["v2"],
         "ops": [["deploy", "v2"], ["switch_over"], ["live"], ["is_switching"], ["serve", "/"], ["deploy", "v3"],
                 ["switch_over"], ["serve", "/"]]},
        {"name": "two-phase switch blocks deploys while in progress", "initial_version": "v1", "unhealthy": [],
         "ops": [["deploy", "v2"], ["begin_switch"], ["is_switching"], ["serve", "/"], ["deploy", "v3"],
                 ["begin_switch"], ["rollback"], ["complete_switch"], ["serve", "/"], ["is_switching"],
                 ["complete_switch"]]},
        {"name": "abort keeps the old version live", "initial_version": "v1", "unhealthy": [],
         "ops": [["abort_switch"], ["deploy", "v2"], ["begin_switch"], ["abort_switch"], ["is_switching"], ["live"],
                 ["deploy", "v2.1"], ["switch_over"], ["serve", "/"]]},
        {"name": "nothing to switch to or roll back to", "initial_version": "v1", "unhealthy": [],
         "ops": [["switch_over"], ["begin_switch"], ["rollback"], ["version", "purple"], ["live"]]},
        {"name": "a new deploy overwrites the rollback target", "initial_version": "v1", "unhealthy": [],
         "ops": [["deploy", "v2"], ["switch_over"], ["deploy", "v3"], ["version", "blue"], ["rollback"],
                 ["switch_over"], ["live"], ["serve", "/"], ["rollback"], ["serve", "/"]]},
    ]
    for case in cases:
        case["expected"] = run(case)
    return {"cases": cases}


# --------------------------------------------------------------------------
# Canary
# --------------------------------------------------------------------------
STAGES = [1, 5, 25, 50, 100]


class RefCanary:
    def __init__(self, threshold_per_mille, min_requests, stable, canary):
        if not 0 <= threshold_per_mille <= 1000 or min_requests < 1:
            raise RefError
        self.threshold, self.min_requests = threshold_per_mille, min_requests
        self.handlers = {"stable": stable, "canary": canary}
        self.percent, self.state = 0, "PENDING"
        self.metrics = {"stable": [0, 0], "canary": [0, 0]}
        self.stage = [0, 0]

    def promote(self):
        if self.state in ("COMPLETE", "ROLLED_BACK"):
            raise RefError
        self.percent = next(s for s in STAGES if s > self.percent)
        self.state = "COMPLETE" if self.percent == 100 else "RUNNING"
        self.stage = [0, 0]
        return self.percent

    def rollback(self):
        if self.state == "ROLLED_BACK":
            raise RefError
        self.percent, self.state = 0, "ROLLED_BACK"

    def route(self, user):
        return "canary" if stable_bucket(user) < self.percent else "stable"

    def record(self, version, ok):
        if version not in self.metrics:
            raise RefError
        self.metrics[version][0] += 1
        self.metrics[version][1] += 0 if ok else 1
        if version != "canary":
            return
        self.stage[0] += 1
        self.stage[1] += 0 if ok else 1
        requests, errors = self.stage
        if self.state == "RUNNING" and requests >= self.min_requests and errors * 1000 > self.threshold * requests:
            self.rollback()

    def serve(self, user):
        version = self.route(user)
        status, body = self.handlers[version]()
        self.record(version, status < 500)
        return status, body


def canary_cases():
    def run(case):
        cfg = case["config"]
        rel = RefCanary(cfg["threshold_per_mille"], cfg["min_requests"], lambda: (200, "stable"),
                        lambda: (case["canary_status"], "canary"))

        def dispatch(c, op, args):
            if op == "promote":
                return c.promote()
            if op == "rollback":
                c.rollback()
                return None
            if op == "percent":
                return c.percent
            if op == "state":
                return c.state
            if op == "route":
                return c.route(args[0])
            if op == "bucket":
                return stable_bucket(args[0])
            if op == "record":
                c.record(args[0], args[1])
                return None
            if op == "serve":
                status, body = c.serve(args[0])
                return f"{body}:{status}"
            if op == "metrics":
                if args[0] not in c.metrics:
                    raise RefError
                return list(c.metrics[args[0]])
            if op == "stage_metrics":
                return list(c.stage)
            raise AssertionError(op)

        return run_ops(rel, case["ops"], dispatch)

    users = [f"user-{i}" for i in range(1, 21)]
    in_five = [u for u in users if stable_bucket(u) < 5]
    in_fifty = [u for u in users if stable_bucket(u) < 50]
    assert in_five and len(in_fifty) > len(in_five)
    cases = [
        {"name": "staged promotion 1 5 25 50 100", "config": {"threshold_per_mille": 50, "min_requests": 1},
         "canary_status": 200,
         "ops": [["state"], ["percent"], ["route", "user-1"], ["promote"], ["state"], ["promote"], ["promote"],
                 ["promote"], ["promote"], ["state"], ["route", "user-1"], ["promote"], ["rollback"], ["state"],
                 ["percent"], ["promote"]]},
        {"name": "a user keeps their version as the percentage grows",
         "config": {"threshold_per_mille": 50, "min_requests": 1}, "canary_status": 200,
         "ops": [["bucket", u] for u in users[:8]]
                + [["promote"], ["promote"]] + [["route", u] for u in users]
                + [["promote"], ["promote"]] + [["route", u] for u in users]},
        {"name": "error rate above the threshold rolls back to zero",
         "config": {"threshold_per_mille": 100, "min_requests": 10}, "canary_status": 200,
         "ops": [["promote"], ["promote"]] + [["record", "canary", True]] * 8
                + [["record", "canary", False], ["state"], ["stage_metrics"], ["record", "canary", True],
                   ["state"], ["record", "canary", False], ["state"], ["percent"], ["stage_metrics"],
                   ["metrics", "canary"], ["route", in_five[0]], ["promote"]]},
        {"name": "the rate is per stage and stable errors do not count",
         "config": {"threshold_per_mille": 250, "min_requests": 4}, "canary_status": 200,
         "ops": [["promote"], ["record", "canary", False], ["record", "canary", True], ["record", "canary", True],
                 ["record", "canary", True], ["state"], ["stage_metrics"], ["promote"], ["stage_metrics"],
                 ["record", "stable", False], ["record", "stable", False], ["metrics", "stable"],
                 ["record", "canary", False], ["record", "canary", False], ["record", "canary", True],
                 ["record", "canary", True], ["state"], ["metrics", "canary"], ["record", "beta", True],
                 ["metrics", "beta"]]},
        {"name": "serving through a broken canary triggers the rollback",
         "config": {"threshold_per_mille": 0, "min_requests": 1}, "canary_status": 503,
         "ops": [["promote"], ["promote"], ["serve", in_fifty[-1]], ["serve", in_five[0]], ["state"],
                 ["serve", in_five[0]], ["metrics", "canary"], ["metrics", "stable"]]},
        {"name": "complete release is no longer monitored", "config": {"threshold_per_mille": 0, "min_requests": 1},
         "canary_status": 200,
         "ops": [["record", "canary", False], ["state"], ["promote"], ["promote"], ["promote"], ["promote"],
                 ["promote"], ["record", "canary", False], ["state"], ["percent"], ["stage_metrics"]]},
    ]
    for case in cases:
        case["expected"] = run(case)
    return {"stages": STAGES, "hashes": hash_cases(), "cases": cases}


# --------------------------------------------------------------------------
# Feature flags
# --------------------------------------------------------------------------
class RefFlags:
    def __init__(self):
        self.flags = {}

    def define(self, flag):
        if not flag["name"] or flag["name"] in self.flags or not 0 <= flag["rollout_percent"] <= 100:
            raise RefError
        self.flags[flag["name"]] = {**flag, "allowlist": list(flag["allowlist"]),
                                    "denylist": list(flag["denylist"]), "rules": list(flag["rules"])}

    def _get(self, name):
        if name not in self.flags:
            raise RefError
        return self.flags[name]

    def kill(self, name):
        self._get(name)["enabled"] = False

    def enable(self, name):
        self._get(name)["enabled"] = True

    def set_rollout(self, name, percent):
        flag = self._get(name)
        if not 0 <= percent <= 100:
            raise RefError
        flag["rollout_percent"] = percent

    def evaluate(self, name, user, attributes, default):
        flag = self.flags.get(name)
        if flag is None:
            return {"value": default, "reason": "unknown_flag"}
        if not flag["enabled"]:
            return {"value": False, "reason": "kill_switch"}
        if user and user in flag["allowlist"]:
            return {"value": True, "reason": "allowlist"}
        if user and user in flag["denylist"]:
            return {"value": False, "reason": "denylist"}
        for rule in flag["rules"]:
            if attributes.get(rule["attribute"]) == rule["equals"]:
                return {"value": rule["value"], "reason": "rule"}
        if user and stable_bucket(f"{name}:{user}") < flag["rollout_percent"]:
            return {"value": True, "reason": "rollout"}
        return {"value": flag["default_value"], "reason": "default"}


def flag(name, *, enabled=True, default_value=False, allowlist=(), denylist=(), rules=(), rollout_percent=0):
    return {"name": name, "enabled": enabled, "default_value": default_value, "allowlist": list(allowlist),
            "denylist": list(denylist), "rules": list(rules), "rollout_percent": rollout_percent}


def featureflags_cases():
    def run(case):
        flags = RefFlags()
        for f in case["flags"]:
            flags.define(f)

        def dispatch(ff, op, args):
            if op == "evaluate":
                return ff.evaluate(*args)
            if op in ("kill", "enable"):
                getattr(ff, op)(args[0])
                return None
            if op == "set_rollout":
                ff.set_rollout(args[0], args[1])
                return None
            if op == "define":
                ff.define(args[0])
                return None
            raise AssertionError(op)

        return run_ops(flags, case["ops"], dispatch)

    def ev(name, user, attrs=None, default=False):
        return ["evaluate", name, user, attrs or {}, default]

    checkout = flag("new-checkout", allowlist=["qa-1", "both"], denylist=["vip-7", "both"],
                    rules=[{"attribute": "country", "equals": "DE", "value": True},
                           {"attribute": "plan", "equals": "free", "value": False},
                           {"attribute": "country", "equals": "FR", "value": False}],
                    rollout_percent=30)
    users = [f"user-{i}" for i in range(1, 13)]
    cases = [
        {"name": "rules are applied in a fixed order", "flags": [checkout],
         "ops": [ev("new-checkout", "qa-1", {"country": "FR"}), ev("new-checkout", "both"),
                 ev("new-checkout", "vip-7", {"country": "DE"}), ev("new-checkout", "user-1", {"country": "DE", "plan": "free"}),
                 ev("new-checkout", "user-1", {"plan": "free", "country": "DE"}), ev("new-checkout", "user-1", {"plan": "free"}),
                 ev("new-checkout", "user-1", {"country": "FR"}), ev("new-checkout", "user-1", {"country": "de"}),
                 ev("new-checkout", "user-1", {"country": "US"}, True)]},
        {"name": "kill switch beats every other rule", "flags": [checkout],
         "ops": [ev("new-checkout", "qa-1"), ["kill", "new-checkout"], ev("new-checkout", "qa-1"),
                 ev("new-checkout", "user-1", {"country": "DE"}, True), ["enable", "new-checkout"],
                 ev("new-checkout", "qa-1"), ["kill", "missing"], ["enable", "missing"]]},
        {"name": "percentage rollout uses the flag and user bucket",
         "flags": [flag("new-checkout", rollout_percent=30), flag("dark-mode", rollout_percent=30)],
         "ops": [ev("new-checkout", u) for u in users] + [ev("dark-mode", u) for u in users]},
        {"name": "rollout can be widened and narrowed", "flags": [flag("search-v2", default_value=False)],
         "ops": [ev("search-v2", "user-3"), ["set_rollout", "search-v2", 100], ev("search-v2", "user-3"),
                 ev("search-v2", ""), ["set_rollout", "search-v2", 0], ev("search-v2", "user-3"),
                 ["set_rollout", "search-v2", 101], ["set_rollout", "search-v2", -1], ["set_rollout", "nope", 5]]},
        {"name": "unknown flags return the caller default", "flags": [],
         "ops": [ev("ghost", "user-1", {}, True), ev("ghost", "user-1", {}, False), ev("", "", {}, True)]},
        {"name": "definitions are validated", "flags": [flag("beta", default_value=True)],
         "ops": [["define", flag("beta")], ["define", flag("")], ["define", flag("gamma", rollout_percent=150)],
                 ["define", flag("gamma", rollout_percent=100, denylist=["user-2"])], ev("gamma", "user-2"),
                 ev("gamma", "user-5"), ev("beta", "user-5"), ev("beta", "")]},
    ]
    for case in cases:
        case["expected"] = run(case)
    buckets = [{"flag": f, "user": u, "key": f"{f}:{u}", "fnv1a32": fnv1a32(f"{f}:{u}"),
                "bucket": stable_bucket(f"{f}:{u}")} for f in ("new-checkout", "dark-mode") for u in users[:4]]
    return {"reasons": ["kill_switch", "allowlist", "denylist", "rule", "rollout", "default", "unknown_flag"],
            "buckets": buckets, "cases": cases}


def extend(files: dict) -> None:
    """Add this group's fixtures; never touches an existing key."""
    new = {"sidecar": sidecar_cases(), "stranglerfig": stranglerfig_cases(), "bluegreen": bluegreen_cases(),
           "canary": canary_cases(), "featureflags": featureflags_cases()}
    for key, payload in new.items():
        if key in files:
            raise SystemExit(f"designpatterns_microservices_deployment: fixture {key!r} already exists")
        files[key] = payload
