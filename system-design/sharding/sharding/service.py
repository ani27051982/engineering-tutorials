"""The router service: an HTTP query router in front of versioned shard nodes.

This is the advanced counterpart of :mod:`sharding.http_api`. Clients talk
only to this service; it routes with a cached, versioned shard map, follows
``WrongShard`` redirects, retries cutover freezes with jittered backoff and
exposes its health in Prometheus format.

Routes (JSON unless noted):

* ``GET /kv/<key>``, ``PUT /kv/<key>`` (body ``{"value": ...}``),
  ``DELETE /kv/<key>``; PUT and DELETE take an optional ``Idempotency-Key``
  header, which belongs to one key and one body (another body: 422)
* ``GET /map``: the current shard map (version and slot ranges)
* ``GET /query?field=email&value=...&index=local|global&timeout_ms=50``:
  scatter-gather over local indexes (partial results named) or a global
  index lookup (may be stale until the indexer catches up)
* ``POST /admin/split?shard=s0&new=s4``: plan a split at the median of the
  shard's keys and run the whole online move in this one request (dual writes,
  backfill, verify, cutover, cleanup). 409 if a split would not help; a move
  that fails before its cutover is rolled back
* ``POST /admin/index/drain``: apply pending change events to the global index
* ``POST /admin/fault?shard=s1&slow_ms=200&down=false``: failure injection
* ``GET /metrics``: Prometheus text format 0.0.4
* ``GET /healthz``

Every response carries ``X-Request-Id`` (the client's, or a new one) and
failures are logged as one JSON line with that id. It is a name for the logs
and never makes a write a repeat; only ``Idempotency-Key`` does that. Body
limits, timeouts and bad requests are handled in :mod:`sharding.http_base`.

The server binds to 127.0.0.1 and has no authentication: the admin routes and
the failure injection are for the lesson only.

Run it with ``make run`` (port 18006).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import logging
import math
import re
import threading
import uuid
from collections import Counter
from http import HTTPStatus
from http.server import ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs

from sharding.clock import SystemClock
from sharding.cluster import Cluster
from sharding.http_base import BadRequest, SafeHandler, decode_key, parse_value
from sharding.indexes import GlobalIndex, GlobalIndexer, find_by_global_index, find_by_local_index
from sharding.metrics import Registry, log_event
from sharding.node import ShardUnavailable
from sharding.query_router import RequestFailed
from sharding.resharding import ReshardError, ReshardJob, SplitPlan, plan_hot_split
from sharding.shard_map import StaleMapVersion, slot_of

PORT = 18006

_STATUS = {"unavailable": HTTPStatus.SERVICE_UNAVAILABLE, "frozen": HTTPStatus.SERVICE_UNAVAILABLE,
           "too_many_redirects": HTTPStatus.BAD_GATEWAY, "op_id_reused": HTTPStatus.UNPROCESSABLE_ENTITY}

#: A client's ``X-Request-Id`` is used only if it is short and printable; it is echoed and logged.
_REQUEST_ID = re.compile(r"[!-~]{1,128}")
MAX_IDEMPOTENCY_KEY = 255


class SplitRefused(Exception):
    """The plan says that a split would not help, so nothing was moved."""

    def __init__(self, plan: SplitPlan) -> None:
        super().__init__(plan.reason)
        self.plan = plan


class RouterService:
    """Everything behind the HTTP handler: cluster, router, global index, metrics."""

    def __init__(self, shards: list[str] | None = None, index_fields: tuple[str, ...] = ("email", "city"),
                 clock=None) -> None:
        """Create a cluster (default four shards ``s0``..``s3``) and one router."""
        self.metrics = Registry()
        self.cluster = Cluster(shards or ["s0", "s1", "s2", "s3"], index_fields=index_fields, metrics=self.metrics)
        self.router = self.cluster.router(name="http", clock=clock or SystemClock())
        self.index = GlobalIndex("email", self.cluster.shard_map)
        self.indexer = GlobalIndexer(self.cluster.nodes, self.index)
        self.admin_lock = threading.Lock()
        self.jobs = 0
        self._http = self.metrics.counter("sharding_http_requests_total", "HTTP requests by route and status.",
                                          ("route", "status"))

    def observe_http(self, route: str, status: int) -> None:
        """Count one HTTP response."""
        self._http.inc(route=route, status=str(status))

    def render_metrics(self) -> str:
        """Refresh gauges that are cheaper to compute on scrape, then render."""
        keys = self.metrics.gauge("sharding_shard_keys", "Live keys per shard (owned slots).", ("shard",))
        for shard, n in self.cluster.distribution().items():
            keys.set(n, shard=shard)
        self.metrics.gauge("sharding_map_version", "Current shard map version.").set(self.cluster.shard_map.version)
        self.metrics.gauge("sharding_global_index_lag_events", "Change events not yet in the global index.").set(
            self.indexer.pending())
        return self.metrics.render()

    def split(self, shard: str, new: str, request_id: str) -> dict[str, object]:
        """Split ``shard`` at its key-count median into ``new`` and run the whole move.

        One move at a time (``admin_lock``). Raises ``ValueError`` for shards
        that make no sense and :class:`SplitRefused` when the plan is not splittable.
        """
        with self.admin_lock:
            if shard not in self.cluster.nodes:
                raise ValueError(f"unknown shard {shard!r}")
            if not new or new == shard:
                raise ValueError("new= must name another shard")
            load = Counter(slot_of(k) for k, _ in self.cluster.nodes[shard].live_items())
            plan = plan_hot_split(self.cluster.shard_map, shard, load)
            if not plan.splittable:
                raise SplitRefused(plan)
            if new not in self.cluster.nodes:
                self.cluster.add_node(new)
            self.jobs += 1
            job = ReshardJob(self.cluster.map_service, self.cluster.nodes, plan.at, plan.hi, new,
                             metrics=self.metrics, job_id=f"split-{self.jobs}", request_id=request_id)
            summary = job.run()
            log_event("split_done", request_id, **summary)
            return {"plan": plan.as_dict(), "job": summary}


def _number(query: dict[str, list[str]], name: str, default: str, low: float, high: float) -> float:
    """A finite number from the query string, or a 400."""
    text = query.get(name, [default])[0]
    try:
        value = float(text)
    except ValueError:
        value = math.nan
    if not low <= value <= high:  # also false for NaN
        raise BadRequest(f"{name}= must be a number from {low:g} to {high:g}")
    return value


def _make_handler(service: RouterService) -> type[SafeHandler]:
    class Handler(SafeHandler):
        # -- plumbing ---------------------------------------------------------------
        @property
        def request_id(self) -> str:
            """The client's ``X-Request-Id``, or a new id; the same for the whole request."""
            if getattr(self, "_id_for", None) is not self.headers:  # the first use in this request
                self._id_for = self.headers
                given = self.headers.get("X-Request-Id", "")
                self._id = given if _REQUEST_ID.fullmatch(given) else uuid.uuid4().hex[:16]
            return self._id

        def send_json(self, route: str, status: int, body: Any) -> None:
            self._send(route, status, json.dumps(body, sort_keys=True).encode(), "application/json")

        def _send(self, route: str, status: int, payload: bytes, content_type: str) -> None:
            headers = {"X-Request-Id": self.request_id}
            if status == HTTPStatus.SERVICE_UNAVAILABLE:
                headers["Retry-After"] = "1"
            self.write_answer(status, content_type, payload, headers)
            service.observe_http(route, int(status))

        def _failed(self, route: str, err: RequestFailed) -> None:
            self.send_json(route, _STATUS.get(err.reason, HTTPStatus.INTERNAL_SERVER_ERROR),
                           {"error": err.reason, "request_id": err.request_id})

        def _idempotency_key(self) -> str | None:
            key = self.headers.get("Idempotency-Key")
            if key is not None and len(key) > MAX_IDEMPOTENCY_KEY:
                raise BadRequest(f"Idempotency-Key may have at most {MAX_IDEMPOTENCY_KEY} characters")
            return key or None  # an empty header is no key

        # -- routing ------------------------------------------------------------------
        def route(self, method: str, path: str, query: str, body: bytes) -> None:
            try:
                params = parse_qs(query, errors="strict")
            except ValueError as err:
                raise BadRequest("bad query string") from err
            key = decode_key(path)
            if key is not None and method != "POST":
                {"GET": self._get, "PUT": self._put, "DELETE": self._delete}[method](key, body)
            elif method == "GET" and path == "/healthz":
                self.send_json("healthz", HTTPStatus.OK, {"ok": True})
            elif method == "GET" and path == "/metrics":
                self._send("metrics", HTTPStatus.OK, service.render_metrics().encode(), "text/plain; version=0.0.4")
            elif method == "GET" and path == "/map":
                self.send_json("map", HTTPStatus.OK, service.cluster.shard_map.as_dict())
            elif method == "GET" and path == "/query":
                self._query(params)
            elif method == "POST" and path == "/admin/split":
                self._split(params)
            elif method == "POST" and path == "/admin/index/drain":
                self.send_json("admin_drain", HTTPStatus.OK, {"applied": service.indexer.drain()})
            elif method == "POST" and path == "/admin/fault":
                self._fault(params)
            else:
                self.send_json("unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"})

        # -- single keys -----------------------------------------------------------------
        def _get(self, key: str, _body: bytes) -> None:
            try:
                record = service.router.get(key, request_id=self.request_id)
            except RequestFailed as err:
                self._failed("kv_get", err)
                return
            if record is None:
                self.send_json("kv_get", HTTPStatus.NOT_FOUND, {"error": "no such key", "key": key})
            else:
                self.send_json("kv_get", HTTPStatus.OK, {"key": key, "value": record.value, "version": record.version,
                                                         "shard": service.router.owner(key),
                                                         "map_version": service.router.map.version})

        def _put(self, key: str, body: bytes) -> None:
            value = parse_value(body)
            try:
                record = service.router.put(key, value, request_id=self.request_id, op_id=self._idempotency_key())
            except RequestFailed as err:
                self._failed("kv_put", err)
                return
            self.send_json("kv_put", HTTPStatus.OK, {"key": key, "value": record.value, "version": record.version,
                                                     "shard": service.router.owner(key)})

        def _delete(self, key: str, _body: bytes) -> None:
            try:
                deleted = service.router.delete(key, request_id=self.request_id, op_id=self._idempotency_key())
            except RequestFailed as err:
                self._failed("kv_delete", err)
                return
            self.send_json("kv_delete", HTTPStatus.OK, {"deleted": deleted})

        # -- queries -------------------------------------------------------------------------
        def _query(self, query: dict[str, list[str]]) -> None:
            field = query.get("field", ["email"])[0]
            value = query.get("value", [None])[0]
            kind = query.get("index", ["local"])[0]
            if value is None or kind not in ("local", "global"):
                self.send_json("query", HTTPStatus.BAD_REQUEST, {"error": "need value= and index=local|global"})
                return
            if kind == "local":
                timeout_ms = _number(query, "timeout_ms", "50", 1, 10_000)
                result = find_by_local_index(service.cluster.nodes, service.cluster.shard_map, field, value,
                                             timeout_ms / 1000, metrics=service.metrics, request_id=self.request_id,
                                             refresh=lambda: service.cluster.shard_map)
                self.send_json("query", HTTPStatus.OK, result.as_dict())
                return
            if field != service.index.field:
                self.send_json("query", HTTPStatus.BAD_REQUEST,
                               {"error": f"global index only on {service.index.field}"})
                return
            try:
                out = find_by_global_index(service.router, service.index, value, request_id=self.request_id)
            except RequestFailed as err:
                self._failed("query", err)
                return
            out["rows"] = [{"key": k, "value": v} for k, v in out["rows"]]
            out["index_lag_events"] = service.indexer.pending()
            self.send_json("query", HTTPStatus.OK, out)

        # -- admin -----------------------------------------------------------------------------
        def _split(self, query: dict[str, list[str]]) -> None:
            shard = query.get("shard", [""])[0]
            new = query.get("new", [f"s{len(service.cluster.nodes)}"])[0]
            try:
                out = service.split(shard, new, self.request_id)
            except ValueError as err:
                self.send_json("admin_split", HTTPStatus.BAD_REQUEST, {"error": str(err)})
            except SplitRefused as err:
                self.send_json("admin_split", HTTPStatus.CONFLICT, {"error": str(err), "plan": err.plan.as_dict()})
            except (ReshardError, StaleMapVersion, ShardUnavailable) as err:
                log_event("split_failed", self.request_id, shard=shard, new=new, error=str(err))
                status = (HTTPStatus.SERVICE_UNAVAILABLE if isinstance(err, ShardUnavailable) else HTTPStatus.CONFLICT)
                self.send_json("admin_split", status, {"error": str(err), "rolled_back": True})
            else:
                self.send_json("admin_split", HTTPStatus.OK, out)

        def _fault(self, query: dict[str, list[str]]) -> None:
            node = service.cluster.nodes.get(query.get("shard", [""])[0])
            if node is None:
                self.send_json("admin_fault", HTTPStatus.BAD_REQUEST, {"error": "unknown shard"})
                return
            slow_ms = _number(query, "slow_ms", "0", 0, 60_000)
            down = query.get("down", ["false"])[0]
            if down not in ("true", "false"):
                raise BadRequest("down= must be true or false")
            node.extra_latency_s, node.down = slow_ms / 1000, down == "true"
            self.send_json("admin_fault", HTTPStatus.OK, {"shard": node.name, "down": node.down,
                                                          "extra_latency_ms": node.extra_latency_s * 1000})

    return Handler


def make_server(service: RouterService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port (tests)."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


def drain_until(stop: threading.Event, indexer: GlobalIndexer, interval_s: float = 0.2) -> None:
    """Apply change events every ``interval_s`` until ``stop`` is set.

    An error is logged and the next round tries again; without that, one bad
    round would end the thread and the global index would never move again.
    """
    while not stop.wait(interval_s):
        try:
            indexer.drain()
        except Exception as err:  # noqa: BLE001 - keep the loop alive
            log_event("index_drain_failed", None, error=type(err).__name__, detail=str(err))


def demo_service() -> RouterService:
    """A service with a few users, so the README's curl examples return data."""
    service = RouterService()
    for i, (name, city) in enumerate([("ada", "Pune"), ("alan", "Delhi"), ("grace", "Pune"), ("linus", "Mumbai")]):
        service.router.put(f"user:{i + 1}", {"name": name, "email": f"{name}@example.com", "city": city})
    service.indexer.drain()
    return service


def main() -> None:  # pragma: no cover - manual run
    """Serve on 127.0.0.1:18006 and drain the global index every 200 ms."""
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    service = demo_service()
    stop = threading.Event()
    threading.Thread(target=drain_until, args=(stop, service.indexer), daemon=True).start()
    server = make_server(service, port=PORT)
    print(f"router service on http://127.0.0.1:{PORT} (/kv/<key>, /map, /query, /metrics; Ctrl-C to stop)")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        stop.set()
        server.server_close()


if __name__ == "__main__":  # pragma: no cover
    main()
