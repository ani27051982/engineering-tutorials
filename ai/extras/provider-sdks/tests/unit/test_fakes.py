"""Unit tests for the offline doubles themselves (the bridge and the SSE encoder).

Author: Animesh Kumar Dubey
"""

import json

import httpx
import httpx2
import pytest
import respx
from respx.models import AllMockedAssertionError

from fakes import RespxBridge, sse

pytestmark = pytest.mark.unit


def test_bridge_forwards_method_url_headers_and_body():
    router = respx.Router()
    route = router.post("https://example.test/echo").respond(201, json={"ok": True}, headers={"x-reply": "1"})
    client = httpx2.Client(transport=RespxBridge(router))
    response = client.post("https://example.test/echo", json={"a": 1}, headers={"x-test": "yes"})
    assert response.status_code == 201 and response.json() == {"ok": True}
    assert response.headers["x-reply"] == "1"
    sent = route.calls.last.request
    assert sent.headers["x-test"] == "yes" and json.loads(sent.content) == {"a": 1}


def test_bridge_translates_transport_errors_to_httpx2_classes():
    router = respx.Router()
    router.get("https://example.test/slow").mock(side_effect=httpx.ReadTimeout("slow"))
    client = httpx2.Client(transport=RespxBridge(router))
    with pytest.raises(httpx2.ReadTimeout):
        client.get("https://example.test/slow")


def test_bridge_refuses_unrouted_requests():
    router = respx.Router(assert_all_mocked=True)
    client = httpx2.Client(transport=RespxBridge(router))
    with pytest.raises(AllMockedAssertionError):
        client.get("https://example.test/nothing-here")


async def _async_call(router: respx.Router) -> dict:
    async with httpx2.AsyncClient(transport=RespxBridge(router)) as client:
        return (await client.get("https://example.test/a")).json()


def test_bridge_serves_async_clients_too():
    import asyncio

    router = respx.Router()
    router.get("https://example.test/a").respond(200, json={"async": True})
    assert asyncio.run(_async_call(router)) == {"async": True}


def test_sse_frames_each_event_with_event_and_data_lines():
    body = sse([{"type": "ping"}, {"type": "message_stop"}]).decode()
    assert body == 'event: ping\ndata: {"type":"ping"}\n\nevent: message_stop\ndata: {"type":"message_stop"}\n\n'
