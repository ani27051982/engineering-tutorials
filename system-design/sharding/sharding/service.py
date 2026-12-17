"""The router service: an HTTP query router in front of versioned shard nodes.

This is the advanced counterpart of :mod:`sharding.http_api`. Clients talk
only to this service; it routes with a cached, versioned shard map, follows
``WrongShard`` redirects, retries cutover freezes with jittered backoff and
exposes its health in Prometheus format.

Routes (JSON unless noted):

* ``GET /kv/<key>``, ``PUT /kv/<key>`` (body ``{"value": ...}``, optional
  ``Idempotency-Key`` header), ``DELETE /kv/<key>``
* ``GET /map``: the current shard map (version and slot ranges)
* ``GET /query?field=email&value=...&index=local|global&timeout_ms=50``:
  scatter-gather over local indexes (partial results named) or a global
  index lookup (may be stale until the indexer catches up)
* ``POST /admin/split?shard=s0&new=s4``: plan a load-balanced split of a shard
  and run the online move (dual writes, backfill, verify, cutover, cleanup)
* ``POST /admin/index/drain``: apply pending change events to the global index
* ``POST /admin/fault?shard=s1&slow_ms=200&down=false``: failure injection
* ``GET /metrics``: Prometheus text format 0.0.4
* ``GET /healthz``

Every response carries ``X-Request-Id`` (the client's, or a new one) and
failures are logged as one JSON line with that id.

Run it with ``make run`` (port 18006).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import logging
import threading
import uuid
from collections import Counter
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from sharding.clock import SystemClock
from sharding.cluster import Cluster
from sharding.indexes import GlobalIndex, GlobalIndexer, find_by_global_index, find_by_local_index
from sharding.metrics import Registry, log_event
from sharding.query_router import RequestFailed
from sharding.resharding import ReshardJob, plan_hot_split
from sharding.shard_map import slot_of

PORT = 18006

_STATUS = {"unavailable": HTTPStatus.SERVICE_UNAVAILABLE, "frozen": HTTPStatus.SERVICE_UNAVAILABLE,
           "too_many_redirects": HTTPStatus.BAD_GATEWAY}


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
        """Split ``shard`` at its key-count median into ``new`` and run the whole move."""
        with self.admin_lock:
            if shard not in self.cluster.nodes:
                raise KeyError(shard)
            load = Counter(slot_of(k) for k, _ in self.cluster.nodes[shard].live_items())
            plan = plan_hot_split(self.cluster.shard_map, shard, load)
            if new not in self.cluster.nodes:
                self.cluster.add_node(new)
            self.jobs += 1
            job = ReshardJob(self.cluster.map_service, self.cluster.nodes, plan.at, plan.hi, new,
                             metrics=self.metrics, job_id=f"split-{self.jobs}")
            summary = job.run()
            log_event("split_done", request_id, **summary)
            return {"plan": plan.as_dict(), "job": summary}


def _make_handler(service: RouterService) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        # Headers and body go out in two writes; without TCP_NODELAY, Nagle's
        # algorithm plus the client's delayed ACK adds about 40 ms per request.
        disable_nagle_algorithm = True

        # -- plumbing ---------------------------------------------------------------
        def _start(self) -> tuple[str, dict[str, list[str]], str]:
            parts = urlsplit(self.path)
            self.request_id = self.headers.get("X-Request-Id") or uuid.uuid4().hex[:16]
            return parts.path, parse_qs(parts.query), self.request_id

        def _send(self, route: str, status: int, body: Any, content_type: str = "application/json") -> None:
            payload = body.encode() if isinstance(body, str) else json.dumps(body, sort_keys=True).encode()
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("X-Request-Id", self.request_id)
            if status == HTTPStatus.SERVICE_UNAVAILABLE:
                self.send_header("Retry-After", "1")
            self.end_headers()
            self.wfile.write(payload)
            service.observe_http(route, int(status))

        def _body(self) -> Any:
            length = int(self.headers.get("Content-Length", "0"))
            return json.loads(self.rfile.read(length) or b"{}")

        def _failed(self, route: str, err: RequestFailed) -> None:
            self._send(route, _STATUS.get(err.reason, HTTPStatus.INTERNAL_SERVER_ERROR),
                       {"error": err.reason, "request_id": err.request_id})

        # -- GET ----------------------------------------------------------------------
        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            path, query, rid = self._start()
            if path == "/healthz":
                self._send("healthz", HTTPStatus.OK, {"ok": True})
            elif path == "/metrics":
                self._send("metrics", HTTPStatus.OK, service.render_metrics(), "text/plain; version=0.0.4")
            elif path == "/map":
                self._send("map", HTTPStatus.OK, service.cluster.shard_map.as_dict())
            elif path == "/query":
                self._query(query, rid)
            elif path.startswith("/kv/") and len(path) > 4:
                key = unquote(path[4:])
                try:
                    record = service.router.get(key, request_id=rid)
                except RequestFailed as err:
                    self._failed("kv_get", err)
                    return
                if record is None:
                    self._send("kv_get", HTTPStatus.NOT_FOUND, {"error": "no such key", "key": key})
                else:
                    self._send("kv_get", HTTPStatus.OK, {"key": key, "value": record.value, "version": record.version,
                                                         "shard": service.router.owner(key),
                                                         "map_version": service.router.map.version})
            else:
                self._send("unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"})

        def _query(self, query: dict[str, list[str]], rid: str) -> None:
            field = query.get("field", ["email"])[0]
            value = query.get("value", [None])[0]
            kind = query.get("index", ["local"])[0]
            if value is None or kind not in ("local", "global"):
                self._send("query", HTTPStatus.BAD_REQUEST, {"error": "need value= and index=local|global"})
                return
            if kind == "global":
                if field != service.index.field:
                    self._send("query", HTTPStatus.BAD_REQUEST, {"error": f"global index only on {service.index.field}"})
                    return
                try:
                    out = find_by_global_index(service.router, service.index, value)
                except RequestFailed as err:
                    self._failed("query", err)
                    return
                out["rows"] = [{"key": k, "value": v} for k, v in out["rows"]]
                out["index_lag_events"] = service.indexer.pending()
                self._send("query", HTTPStatus.OK, out)
                return
            timeout_ms = float(query.get("timeout_ms", ["50"])[0])
            result = find_by_local_index(service.cluster.nodes, service.cluster.shard_map, field, value,
                                         timeout_ms / 1000, metrics=service.metrics, request_id=rid)
            self._send("query", HTTPStatus.OK, result.as_dict())

        # -- PUT / DELETE ---------------------------------------------------------------
        def do_PUT(self) -> None:  # noqa: N802
            path, _, rid = self._start()
            if not (path.startswith("/kv/") and len(path) > 4):
                self._send("unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            key = unquote(path[4:])
            try:
                value = self._body()["value"]
            except (ValueError, KeyError, TypeError):
                self._send("kv_put", HTTPStatus.BAD_REQUEST, {"error": 'expected {"value": ...}'})
                return
            try:
                record = service.router.put(key, value, request_id=rid, op_id=self.headers.get("Idempotency-Key"))
            except RequestFailed as err:
                self._failed("kv_put", err)
                return
            self._send("kv_put", HTTPStatus.OK, {"key": key, "value": record.value, "version": record.version,
                                                 "shard": service.router.owner(key)})

        def do_DELETE(self) -> None:  # noqa: N802
            path, _, rid = self._start()
            if not (path.startswith("/kv/") and len(path) > 4):
                self._send("unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"})
                return
            try:
                deleted = service.router.delete(unquote(path[4:]), request_id=rid)
            except RequestFailed as err:
                self._failed("kv_delete", err)
                return
            self._send("kv_delete", HTTPStatus.OK, {"deleted": deleted})

        # -- POST (admin) -----------------------------------------------------------------
        def do_POST(self) -> None:  # noqa: N802
            path, query, rid = self._start()
            if path == "/admin/split":
                shard = query.get("shard", [""])[0]
                new = query.get("new", [f"s{len(service.cluster.nodes)}"])[0]
                try:
                    out = service.split(shard, new, rid)
                except (KeyError, ValueError) as err:
                    self._send("admin_split", HTTPStatus.BAD_REQUEST, {"error": str(err)})
                    return
                self._send("admin_split", HTTPStatus.OK, out)
            elif path == "/admin/index/drain":
                self._send("admin_drain", HTTPStatus.OK, {"applied": service.indexer.drain()})
            elif path == "/admin/fault":
                node = service.cluster.nodes.get(query.get("shard", [""])[0])
                if node is None:
                    self._send("admin_fault", HTTPStatus.BAD_REQUEST, {"error": "unknown shard"})
                    return
                node.extra_latency_s = float(query.get("slow_ms", ["0"])[0]) / 1000
                node.down = query.get("down", ["false"])[0] == "true"
                self._send("admin_fault", HTTPStatus.OK, {"shard": node.name, "down": node.down,
                                                          "extra_latency_ms": node.extra_latency_s * 1000})
            else:
                self._send("unknown", HTTPStatus.NOT_FOUND, {"error": "unknown route"})

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Per-request access logs are replaced by the structured failure logs."""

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

    def drain_loop() -> None:
        while not stop.wait(0.2):
            service.indexer.drain()

    threading.Thread(target=drain_loop, daemon=True).start()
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
