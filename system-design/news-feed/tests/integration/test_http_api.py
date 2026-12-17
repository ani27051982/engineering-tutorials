"""Integration: the feed service behind a real HTTP server on localhost.

Author: Animesh Kumar Dubey
"""

import json
import urllib.error
import urllib.parse
import urllib.request

import pytest

from newsfeed import FakeClock, NewsFeedService
from newsfeed.http_api import make_server, serve_in_background

pytestmark = pytest.mark.integration


@pytest.fixture
def running():
    clock = FakeClock(1_700_000_000_000)
    service = NewsFeedService(clock, celebrity_threshold=2)
    server = make_server(service)
    serve_in_background(server)
    yield f"http://127.0.0.1:{server.server_address[1]}", service, clock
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


def test_follow_post_and_read_feed_over_http(running):
    base, _, clock = running
    assert call(f"{base}/follows/bo/ana", "PUT") == (200, {"followed": True})
    assert call(f"{base}/follows/bo/ana", "PUT") == (200, {"followed": False})
    status, post = call(f"{base}/posts", "POST", {"author": "ana", "text": "hello"})
    assert status == 201 and post["author"] == "ana" and post["created_at"] == clock.now_ms()
    status, feed = call(f"{base}/feed/bo")
    assert status == 200
    assert [i["text"] for i in feed["items"]] == ["hello"]
    assert feed["items"][0]["score"] == 1_440 and feed["next_cursor"] is None


def test_paging_over_http_while_new_posts_arrive(running):
    base, _, clock = running
    call(f"{base}/follows/bo/ana", "PUT")
    for i in range(5):
        clock.advance(60_000)
        call(f"{base}/posts", "POST", {"author": "ana", "text": f"p{i}"})
    _, page1 = call(f"{base}/feed/bo?limit=2")
    clock.advance(60_000)
    call(f"{base}/posts", "POST", {"author": "ana", "text": "late"})
    cursor = urllib.parse.quote(page1["next_cursor"])
    _, page2 = call(f"{base}/feed/bo?limit=2&cursor={cursor}")
    assert [i["text"] for i in page1["items"] + page2["items"]] == ["p4", "p3", "p2", "p1"]
    assert page2["as_of"] == page1["as_of"]


def test_celebrity_is_pulled_and_likes_rerank_over_http(running):
    base, service, clock = running
    call(f"{base}/follows/bo/star", "PUT")
    call(f"{base}/follows/cy/star", "PUT")
    call(f"{base}/follows/bo/pal", "PUT")
    _, old = call(f"{base}/posts", "POST", {"author": "pal", "text": "from a friend"})
    clock.advance(30 * 60_000)
    call(f"{base}/posts", "POST", {"author": "star", "text": "from a star"})
    assert call(f"{base}/likes", "POST", {"user": "bo", "post_id": old["post_id"]}) == (200, {"interactions": 1})
    _, feed = call(f"{base}/feed/bo")
    assert [i["author"] for i in feed["items"]] == ["pal", "star"]
    _, stats = call(f"{base}/stats")
    assert stats["pulled_authors"] == ["star"] and stats["posts"] == 2
    assert call(f"{base}/follows/bo/star", "DELETE") == (200, {"unfollowed": True})
    _, feed = call(f"{base}/feed/bo")
    assert [i["author"] for i in feed["items"]] == ["pal"]


def test_errors_over_http(running):
    base, *_ = running
    assert call(f"{base}/posts", "POST", {"author": "ana"})[0] == 400
    assert call(f"{base}/posts", "POST", [1, 2])[0] == 400
    assert call(f"{base}/feed/bo?limit=500")[0] == 400
    assert call(f"{base}/feed/bo?cursor=garbage")[0] == 400
    assert call(f"{base}/likes", "POST", {"user": "bo", "post_id": 77})[0] == 404
    assert call(f"{base}/nowhere")[0] == 404
    assert call(f"{base}/follows/ana/ana", "PUT")[0] == 400
