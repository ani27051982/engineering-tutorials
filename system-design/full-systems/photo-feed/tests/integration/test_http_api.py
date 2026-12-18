"""Integration: every route over real HTTP (statuses, JSON shapes, the end-to-end flow).

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.client import sample_photo
from photofeed.media import decode_image
from tests.integration.conftest import signed

pytestmark = pytest.mark.integration


def test_health(running):
    client, _, _ = running
    assert client.call("GET", "/health")[2] == {"status": "ok"}


def test_full_flow_upload_process_feed_like_comment(running):
    client, svc, clock = running
    ann, ben = client.user("ann"), client.user("ben")
    assert isinstance(ann, str) and ann.isdigit()  # 64-bit ids travel as strings
    assert client.follow(ben, ann) == "following"
    pid = client.post(ann, "p1", caption="sunset")
    assert client.feed(ben) == [] and client.feed(ann) == [pid]
    assert client.process()["jobs"]["media_ok"] == 1
    assert client.feed(ben) == [pid]
    st, _, view = client.call("GET", f"/posts/{pid}?viewer_id={ben}")
    assert st == 200 and view["status"] == "ready" and view["caption"] == "sunset"
    st, _, out = client.call("POST", f"/posts/{pid}/likes", {"user_id": ben})
    assert st == 200 and out["liked"] and out["like_count"] == 1
    st, _, c = client.call("POST", f"/posts/{pid}/comments", {"user_id": ben, "text": "wow"})
    assert st == 201 and c["text"] == "wow"
    st, _, cs = client.call("GET", f"/posts/{pid}/comments?viewer_id={ann}")
    assert [x["text"] for x in cs["comments"]] == ["wow"]
    st, _, out = client.call("DELETE", f"/posts/{pid}/likes?user_id={ben}")
    assert st == 200 and not out["liked"]


def test_retried_post_with_the_same_key_is_the_same_post(running):
    client, svc, _ = running
    ann = client.user("ann")
    never_put = client.call("POST", "/uploads", {"user_id": ann, "size_bytes": 300})[2]
    data = sample_photo("r")
    up = client.call("POST", "/uploads", {"user_id": ann, "size_bytes": len(data)})[2]
    assert client.call("PUT", up["url"], raw=data)[0] == 200
    body = {"user_id": ann, "upload_id": up["upload_id"]}
    a = client.call("POST", "/posts", body, headers={"Idempotency-Key": "same"})
    b = client.call("POST", "/posts", body, headers={"Idempotency-Key": "same"})
    assert (a[0], b[0]) == (202, 200) and a[2]["post_id"] == b[2]["post_id"]
    # an upload URL that was never used: nothing to post yet
    assert client.call("POST", "/posts", {"user_id": ann, "upload_id": never_put["upload_id"]})[0] == 409
    assert svc.media_q.depth() == 1


def test_upload_url_is_checked(running):
    client, _, clock = running
    ann = client.user("ann")
    up = client.call("POST", "/uploads", {"user_id": ann, "size_bytes": 50})[2]
    assert client.call("PUT", up["url"], raw=b"x" * 51)[0] == 413
    assert client.call("PUT", up["url"].replace("max=50", "max=500"), raw=b"x" * 51)[0] == 403
    assert client.call("POST", "/uploads", {"user_id": ann, "size_bytes": 10 ** 9})[0] == 413
    clock.advance(16 * 60_000)
    st, _, body = client.call("PUT", up["url"], raw=b"x")
    assert st == 403 and body["error"] == "expired"


def test_media_through_the_cdn_and_signature_checks(running):
    client, _, _ = running
    ann = client.user("ann")
    pid = client.post(ann, "m")
    client.process()
    view = client.call("GET", f"/posts/{pid}?viewer_id={ann}")[2]
    path, exp, sig = signed(view["media"]["thumb"])
    url = f"{path}?expires={exp}&sig={sig}"
    st, h1, data = client.call("GET", url, headers={"X-Client": "phone-1"})
    st2, h2, _ = client.call("GET", url, headers={"X-Client": "phone-1"})
    assert (st, h1["x-cache"], st2, h2["x-cache"]) == (200, "MISS", 200, "HIT")
    img = decode_image(data)
    assert (img.width, img.height, img.metadata) == (150, 150, {})
    assert "immutable" in h1["cache-control"]
    assert client.call("GET", f"{path}?expires={exp}&sig={'0' * 32}")[0] == 403
    assert client.call("GET", f"{path.replace('thumb', 'full')}?expires={exp}&sig={sig}")[0] == 403


def test_privacy_over_http(running):
    client, _, _ = running
    ann, bob = client.user("ann", private=True), client.user("bob")
    pid = client.post(ann, "s")
    client.process()
    assert client.follow(bob, ann) == "requested"
    assert client.call("GET", f"/posts/{pid}?viewer_id={bob}")[0] == 404
    st, _, out = client.call("POST", "/follows/approve", {"owner_id": ann, "requester_id": bob})
    assert st == 200 and out["backfilled"] == 1
    assert client.feed(bob) == [pid]
    assert client.call("POST", "/blocks", {"blocker_id": ann, "blocked_id": bob})[0] == 200
    assert client.feed(bob) == [] and client.call("GET", f"/posts/{pid}?viewer_id={bob}")[0] == 404
    assert client.call("POST", "/follows", {"follower_id": bob, "followee_id": ann})[0] == 403
    st, _, out = client.call("POST", f"/users/{ann}/privacy", {"private": False})
    assert st == 200 and out == {"private": False}


def test_feed_pages_with_a_cursor_and_new_posts_count(running):
    client, _, clock = running
    me, a = client.user("me"), client.user("a")
    client.follow(me, a)
    pids = []
    for i in range(5):
        clock.advance(1)
        pids.append(client.post(a, f"x{i}"))
    client.process()
    st, _, page = client.call("GET", f"/feed?viewer_id={me}&limit=2")
    assert st == 200 and len(page["posts"]) == 2 and page["next_cursor"]
    clock.advance(1)
    client.post(a, "late")
    client.process()
    st, _, nxt = client.call("GET", f"/feed?viewer_id={me}&limit=2&cursor={page['next_cursor']}")
    assert st == 200 and not set(p["post_id"] for p in nxt["posts"]) & set(p["post_id"] for p in page["posts"])
    st, _, new = client.call("GET", f"/feed/new?viewer_id={me}&since={page['watermark']}")
    assert st == 200 and new == {"new_posts": 1}
    clock.advance(16 * 60_000)
    assert client.call("GET", f"/feed?viewer_id={me}&cursor={page['next_cursor']}")[0] == 410
    assert client.call("GET", f"/feed?viewer_id={me}&cursor=%25%25")[0] == 400
    assert client.call("GET", f"/feed?viewer_id={me}&limit=500")[0] == 400


def test_delete_post_and_stories(running):
    client, _, clock = running
    ann, bob = client.user("ann"), client.user("bob")
    client.follow(bob, ann)
    pid = client.post(ann, "d")
    client.process()
    assert client.call("DELETE", f"/posts/{pid}?user_id={bob}")[0] == 403
    st, _, out = client.call("DELETE", f"/posts/{pid}?user_id={ann}")
    assert st == 200 and out["deleted"] and client.feed(bob) == []
    data = sample_photo("story")
    up = client.call("POST", "/uploads", {"user_id": ann, "size_bytes": len(data)})[2]
    client.call("PUT", up["url"], raw=data)
    assert client.call("POST", "/stories", {"user_id": ann, "upload_id": up["upload_id"]})[0] == 201
    assert len(client.call("GET", f"/stories?viewer_id={bob}")[2]["stories"]) == 1
    clock.advance(24 * 3_600_000 + 1)
    assert client.call("GET", f"/stories?viewer_id={bob}")[2]["stories"] == []


def test_admin_routes(running):
    client, _, _ = running
    users = [client.user(f"u{i}") for i in range(10)]
    for u in users[1:]:
        client.follow(u, users[0])
    client.post(users[0], "a")
    client.process()
    assert client.call("POST", "/admin/aggregate")[0] == 200
    assert client.call("POST", "/admin/reconcile")[2] == {"posts_fixed": 0}
    st, _, plan = client.call("POST", "/admin/rebalance", {"add_node": "db-4"})
    assert st == 200 and plan["moved_shards"] > 0


@pytest.mark.parametrize("method,path,body,status", [
    ("GET", "/nope", None, 404),
    ("PATCH", "/users", None, 501),  # http.server answers unknown verbs itself
    ("GET", "/users", None, 405),
    ("POST", "/users", {"username": "Not Valid"}, 400),
    ("POST", "/follows", {"follower_id": "abc", "followee_id": "1"}, 400),
    ("POST", "/follows", {"follower_id": "1", "followee_id": "2"}, 404),
    ("GET", "/feed", None, 400),
    ("GET", "/posts/123?viewer_id=1", None, 404),
])
def test_errors(running, method, path, body, status):
    client, _, _ = running
    assert client.call(method, path, body)[0] == status


def test_bad_json_and_oversized_body(running):
    client, _, _ = running
    assert client.call("POST", "/users", raw=b"{nope")[0] == 400
    assert client.call("POST", "/users", raw=b"[1]")[0] == 400
    st, _, _ = client.call("POST", "/users", raw=b"", headers={"Content-Length": str(10 ** 9)})
    assert st == 413
