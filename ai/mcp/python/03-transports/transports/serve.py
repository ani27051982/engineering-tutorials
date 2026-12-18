"""Lesson 03: run the library server over stdio or Streamable HTTP.

Author: Animesh Kumar Dubey

    python -m transports.serve --transport stdio
    python -m transports.serve --transport http --port 8765 [--stateless] [--json-response]

This module is a long-running server, not a demo, so the Makefile's run-all does not
call it; transports.demo starts it as a subprocess (stdio) and in-process (HTTP).
Hosts such as Claude Desktop or an IDE launch exactly the stdio command above.
"""

from __future__ import annotations

import argparse
import logging

from starlette.applications import Starlette

from first_server.server import build_server

log = logging.getLogger(__name__)


def build_http_app(*, stateless: bool = False, json_response: bool = False) -> Starlette:
    """The Streamable HTTP ASGI app for a fresh library server, mounted at /mcp.

    stateless=True only changes the legacy (handshake-era) leg: a 2026-07-28 request is
    routed on its MCP-Protocol-Version header to a handler that is sessionless anyway.
    json_response=True answers each POST with one JSON body instead of an SSE stream;
    progress for that call and any server-to-client request then have nowhere to go.
    """
    return build_server().streamable_http_app(stateless_http=stateless, json_response=json_response)


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--transport", choices=["stdio", "http"], default="stdio")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--stateless", action="store_true")
    parser.add_argument("--json-response", action="store_true")
    args = parser.parse_args(argv)

    server = build_server()
    if args.transport == "stdio":
        # stdout is the wire from here on. Anything we want to say goes to stderr via logging.
        log.info("serving library-catalogue over stdio")
        server.run("stdio")
    else:
        server.run(
            "streamable-http",
            host=args.host,
            port=args.port,
            stateless_http=args.stateless,
            json_response=args.json_response,
        )


if __name__ == "__main__":
    main()
