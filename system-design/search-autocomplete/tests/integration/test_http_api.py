"""Integration: the autocomplete service behind a real HTTP server on localhost.

Author: Animesh Kumar Dubey
"""

import json
import urllib.error
import urllib.parse
import urllib.request

import pytest

from autocomplete import DAY_MS, AutocompleteService, FakeClock
from autocomplete.http_api import make_server, serve_in_background
from autocomplete.workload import DAY0_MS, query_log

pytestmark = pytest.mark.integration


@pytest.fixture
def running():
    service = AutocompleteService(FakeClock(DAY0_MS + 7 * DAY_MS - 1), shards=3)
    service.ingest(query_log())
    service.rebuild()
    server = make_server(service)
    serve_in_background(server)
    yield f"http://127.0.0.1:{server.server_address[1]}", service
    server.shutdown()
    server.server_close()


def call(url, method="GET", body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, json.loads(resp.read())
    except urllib.error.HTTPError as err:
        return err.code, json.loads(err.read())


def suggest(base, q, **params):
    return call(f"{base}/suggest?" + urllib.parse.urlencode({"q": q, **params}))


def test_suggestions_over_http(running):
    base, _ = running
    status, body = suggest(base, "Wea", k=2)
    assert status == 200 and body["prefix"] == "wea" and body["version"] == 1
    assert [s["query"] for s in body["suggestions"]] == ["weather", "weather radar"]
    status, body = suggest(base, "amzon")
    assert body["suggestions"][0] == {"query": "amazon", "score": 50_097, "fuzzy": True, "matched_prefix": "amazon"}
    assert len(body["shards"]) == 3  # a correction may change the first letter: every shard is asked
    assert suggest(base, "amzon", fuzzy=0)[1]["suggestions"] == []
    assert suggest(base, "")[1]["suggestions"][0]["query"] == "weather"


def test_log_rebuild_and_shards_over_http(running):
    base, service = running
    for _ in range(300):
        assert call(f"{base}/queries", "POST", {"query": "  Solar ECLIPSE "}) == (202, {"logged": "solar eclipse"})
    assert suggest(base, "sol")[1]["suggestions"] == []
    service.clock.advance(1)
    status, built = call(f"{base}/rebuild", "POST")
    assert status == 200 and built["version"] == 2 and built["queries"] == 73
    assert suggest(base, "sol")[1]["suggestions"][0]["query"] == "solar eclipse"
    status, shards = call(f"{base}/shards")
    assert status == 200 and len(shards["shards"]) == 3
    assert sum(s["requests"] for s in shards["shards"]) >= 1
    status, stats = call(f"{base}/stats")
    assert stats["log"]["ingested"] == 16_150 + 300 and stats["version"] == 2


def test_errors_over_http(running):
    base, _ = running
    assert call(f"{base}/suggest")[0] == 400  # no q
    assert suggest(base, "a", k=0)[0] == 400
    assert suggest(base, "a", k="many")[0] == 400
    assert call(f"{base}/queries", "POST", {"query": "?!"})[0] == 400
    assert call(f"{base}/queries", "POST", {"q": "x"})[0] == 400
    assert call(f"{base}/queries", "POST", ["x"])[0] == 400
    assert call(f"{base}/nope")[0] == 404
    assert call(f"{base}/suggest", "POST")[0] == 404
