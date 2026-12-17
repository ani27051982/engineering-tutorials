"""HTTP front end for :class:`~autocomplete.service.AutocompleteService`.

Routes (JSON out):

* ``GET /suggest?q=<prefix>&k=5&fuzzy=1`` -> ``{"prefix", "suggestions": [{"query",
  "score", "fuzzy", "matched_prefix"}], "shards", "version"}``
* ``POST /queries`` body ``{"query": "..."}`` -> ``202 {"logged": "<normalised>"}``:
  a search was made; it counts from the next rebuild
* ``POST /rebuild`` -> the new snapshot: version, boundaries, shards
* ``GET /shards`` -> each shard's range, query count and requests served
* ``GET /stats`` -> log counters and the current snapshot

``GET /suggest`` is called on every keystroke, so it is a pure read of the
current snapshot: no locks shared with logging or rebuilding. In production
it would also send ``Cache-Control`` headers so browsers and CDNs can cache
popular short prefixes for a few minutes.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from autocomplete.service import AutocompleteService


def _make_handler(service: AutocompleteService) -> type[BaseHTTPRequestHandler]:
    """Build a handler class bound to ``service`` (http.server wants a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _send(self, status: HTTPStatus, body: Any) -> None:
            payload = json.dumps(body, sort_keys=True).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def _body(self) -> dict:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
            if not isinstance(body, dict):
                raise ValueError("expected a JSON object")
            return body

        def _route(self, method: str) -> None:
            url = urlsplit(self.path)
            path = url.path.rstrip("/") or "/"
            try:
                if method == "GET" and path == "/suggest":
                    params = parse_qs(url.query, keep_blank_values=True)
                    if "q" not in params:
                        raise ValueError("missing query parameter q")
                    k = int(params.get("k", ["5"])[0])
                    fuzzy = params.get("fuzzy", ["1"])[0] not in ("0", "false", "no")
                    self._send(HTTPStatus.OK, service.suggest(params["q"][0], k, fuzzy))
                elif method == "POST" and path == "/queries":
                    query = self._body().get("query")
                    if not isinstance(query, str):
                        raise ValueError("body must be {\"query\": \"...\"}")
                    logged = service.record(query)
                    if logged is None:
                        raise ValueError("the query is empty after normalisation")
                    self._send(HTTPStatus.ACCEPTED, {"logged": logged})
                elif method == "POST" and path == "/rebuild":
                    self._send(HTTPStatus.OK, service.rebuild())
                elif method == "GET" and path == "/shards":
                    self._send(HTTPStatus.OK, {"shards": service.describe()["shards"]})
                elif method == "GET" and path == "/stats":
                    self._send(HTTPStatus.OK, service.stats())
                else:
                    self._send(HTTPStatus.NOT_FOUND, {"error": "unknown route"})
            except ValueError as err:  # also bad JSON, bad k, bad Content-Length
                self._send(HTTPStatus.BAD_REQUEST, {"error": str(err)})

        def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
            self._route("GET")

        def do_POST(self) -> None:  # noqa: N802
            self._route("POST")

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            """Silence per-request logging to keep test output readable."""

    return Handler


def make_server(service: AutocompleteService, host: str = "127.0.0.1", port: int = 0) -> ThreadingHTTPServer:
    """Create (not start) a server; ``port=0`` picks a free port."""
    server = ThreadingHTTPServer((host, port), _make_handler(service))
    server.daemon_threads = True
    return server


def serve_in_background(server: ThreadingHTTPServer, poll_interval: float = 0.05) -> threading.Thread:
    """Run ``serve_forever`` on a daemon thread; a short poll keeps shutdown fast."""
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": poll_interval}, daemon=True)
    thread.start()
    return thread


if __name__ == "__main__":  # pragma: no cover - manual demo
    from autocomplete.aggregation import DAY_MS
    from autocomplete.clock import FakeClock
    from autocomplete.workload import DAY0_MS, query_log

    demo = AutocompleteService(FakeClock(DAY0_MS + 7 * DAY_MS - 1))
    demo.ingest(query_log())
    demo.rebuild()
    srv = make_server(demo, port=8084)
    print("serving on http://127.0.0.1:8084 (try /suggest?q=wea and /suggest?q=amzon)  (Ctrl-C to stop)")
    srv.serve_forever()
