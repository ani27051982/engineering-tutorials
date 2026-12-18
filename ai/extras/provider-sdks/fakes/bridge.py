"""Bridge a respx router into the httpx2 transport the SDKs now use.

Author: Animesh Kumar Dubey

Why this exists: ``anthropic`` 2.x and ``openai`` 3.x moved from ``httpx`` to its
fork ``httpx2``. ``respx`` patches ``httpx`` only, so ``with respx.mock:`` around an
SDK call no longer intercepts anything, and the request would go to the real
network. The fix is to hand the SDK an ``httpx2.Client`` whose transport asks the
respx router for the answer. respx keeps doing what it is good at (route matching,
``side_effect`` sequences, ``router.calls`` for assertions); this class only
converts request and response objects between the two libraries.
"""

from __future__ import annotations

import httpx
import httpx2
import respx


def _to_httpx_request(request: httpx2.Request) -> httpx.Request:
    return httpx.Request(
        request.method,
        str(request.url),
        headers=list(request.headers.raw),
        content=request.content,
    )


def _to_httpx2_response(response: httpx.Response, request: httpx2.Request) -> httpx2.Response:
    response.read()
    return httpx2.Response(
        response.status_code,
        headers=list(response.headers.raw),
        content=response.content,
        request=request,
    )


def _to_httpx2_error(error: httpx.HTTPError, request: httpx2.Request) -> Exception:
    """Map ``httpx.ReadTimeout`` to ``httpx2.ReadTimeout`` and so on, by class name.

    A respx ``side_effect=httpx.ReadTimeout`` simulates a network failure; the SDK
    only recognises httpx2 exception classes, so the name is translated.
    """
    cls = getattr(httpx2, type(error).__name__, httpx2.TransportError)
    return cls(str(error), request=request)


class RespxBridge(httpx2.BaseTransport, httpx2.AsyncBaseTransport):
    """An httpx2 transport (sync and async) backed by a ``respx.Router``."""

    def __init__(self, router: respx.Router) -> None:
        self.router = router

    def handle_request(self, request: httpx2.Request) -> httpx2.Response:
        request.read()
        try:
            response = self.router.handler(_to_httpx_request(request))
        except httpx.HTTPError as error:
            raise _to_httpx2_error(error, request) from error
        return _to_httpx2_response(response, request)

    async def handle_async_request(self, request: httpx2.Request) -> httpx2.Response:
        await request.aread()
        try:
            response = await self.router.async_handler(_to_httpx_request(request))
        except httpx.HTTPError as error:
            raise _to_httpx2_error(error, request) from error
        return _to_httpx2_response(response, request)
