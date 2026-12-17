"""Expose an :class:`ApiGateway` over real HTTP with the standard library.

Used by the integration tests to prove that routing works end to end on
localhost. ``http.server`` is fine for tests and demos; it is not a
production web server.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from microservices.apigateway.gateway import ApiGateway, Request


def _make_handler(gateway: ApiGateway) -> type[BaseHTTPRequestHandler]:
    class GatewayHandler(BaseHTTPRequestHandler):
        """Translates between ``http.server`` and the gateway's Request/Response."""

        def _dispatch(self) -> None:
            length = int(self.headers.get("Content-Length") or 0)
            body = self.rfile.read(length).decode("utf-8") if length else ""
            path = self.path.split("?", 1)[0]  # routing ignores the query string
            request = Request(self.command, path, dict(self.headers.items()), body)
            response = gateway.handle(request)
            payload = response.body.encode("utf-8")
            self.send_response(response.status)
            for name, value in response.headers.items():
                self.send_header(name, value)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        do_GET = do_POST = do_PUT = do_DELETE = _dispatch

        def log_message(self, format: str, *args: object) -> None:  # noqa: A002
            """Silence per-request logging to keep test output clean."""

    return GatewayHandler


class GatewayServer:
    """Runs a gateway on ``host:port`` in a background thread.

    Use as a context manager; ``port=0`` lets the OS pick a free port, which
    is then available as :attr:`port`.
    """

    def __init__(self, gateway: ApiGateway, host: str = "127.0.0.1", port: int = 0) -> None:
        """Bind the server socket (it starts serving in :meth:`start`)."""
        self._server = ThreadingHTTPServer((host, port), _make_handler(gateway))
        # A short poll interval makes stop() return quickly (serve_forever checks
        # for shutdown once per interval).
        self._thread = threading.Thread(
            target=self._server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True
        )

    @property
    def port(self) -> int:
        """The port the server is bound to."""
        return int(self._server.server_address[1])

    @property
    def base_url(self) -> str:
        """``http://host:port`` of the running server."""
        host = self._server.server_address[0]
        if isinstance(host, bytes):  # only for AF_UNIX-style servers; keeps mypy honest
            host = host.decode()
        return f"http://{host}:{self.port}"

    def start(self) -> GatewayServer:
        """Start serving in the background and return ``self``."""
        self._thread.start()
        return self

    def stop(self) -> None:
        """Stop serving and close the socket."""
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=5)

    def __enter__(self) -> GatewayServer:
        return self.start()

    def __exit__(self, *exc_info: object) -> None:
        self.stop()
