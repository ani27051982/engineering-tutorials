"""Unit: the job queue and the upload pipeline (pre-signed PUT, processing, retries, dedupe).

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.client import parse_signed, sample_photo, upload
from photofeed.clock import FakeClock
from photofeed.media import decode_image
from photofeed.pipeline import JobQueue
from photofeed.service import ApiError
from photofeed.stories import DAY_MS
from tests.helpers import feed_ids, make_service, publish, users

pytestmark = pytest.mark.unit


# -- the queue -------------------------------------------------------------------------
def test_queue_lease_ack_and_redelivery_after_visibility_timeout():
    clock = FakeClock(0)
    q = JobQueue(clock, "q", visibility_ms=1_000, max_attempts=3, base_backoff_ms=100, max_backoff_ms=1_000)
    q.put("k", {"n": 1})
    job = q.receive()
    assert job.attempts == 1 and q.receive() is None  # leased: invisible to other workers
    clock.advance(1_001)
    again = q.receive()
    assert again.job_id == job.job_id and again.attempts == 2 and q.stats["redelivered"] == 1
    assert not q.ack(job)  # the first worker's receipt is stale now
    assert q.ack(again) and q.depth() == 0


def test_queue_dedupes_pending_jobs_by_key():
    q = JobQueue(FakeClock(0), "q")
    assert q.put("k", {}, dedupe_key="p1") == q.put("k", {}, dedupe_key="p1")
    assert q.depth() == 1 and q.stats["deduped"] == 1


def test_queue_retry_backoff_is_jittered_and_bounded_then_dead_letters():
    clock = FakeClock(0)
    q = JobQueue(clock, "q", visibility_ms=10_000, max_attempts=3, base_backoff_ms=1_000, max_backoff_ms=1_500,
                 seed=1)
    q.put("k", {})
    outcomes = []
    for _ in range(3):
        clock.advance(2_000)  # past any backoff
        job = q.receive()
        before = clock.now_ms()
        outcomes.append(q.fail(job, "timeout"))
        if outcomes[-1] == "retry":
            assert before <= q.next_visible_at() <= before + 1_500
    assert outcomes == ["retry", "retry", "dead"] and len(q.dead) == 1 and q.dead[0].errors == ["timeout"] * 3


def test_permanent_failure_skips_retries():
    q = JobQueue(FakeClock(0), "q")
    q.put("k", {})
    assert q.fail(q.receive(), "corrupt", permanent=True) == "dead" and q.stats["retries"] == 0


def test_a_retried_job_may_use_all_its_attempts():
    clock = FakeClock(0)
    q = JobQueue(clock, "q", visibility_ms=100, max_attempts=2)
    lost = []
    q.on_dead = lost.append
    q.put("k", {})
    assert q.fail(q.receive(), "timeout") == "retry"
    clock.advance(2_000)
    assert q.receive().attempts == 2  # the second and last attempt is handed out
    assert q.receive() is None and not lost  # and its lease still runs
    clock.advance(100)
    assert q.receive() is None and [j.attempts for j in lost] == [2] and q.depth() == 0


# -- the service pipeline ------------------------------------------------------------------
def test_presigned_upload_refuses_tampering_size_and_expiry():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    data = sample_photo("x")
    got = svc.request_upload(ann, len(data))
    path, q = parse_signed(got["url"])
    with pytest.raises(ApiError) as e:
        svc.put_blob(path, int(q["expires"]), int(q["max"]) * 2, q["sig"], data)
    assert e.value.status == 403
    with pytest.raises(ApiError) as e:
        svc.put_blob(path, int(q["expires"]), int(q["max"]), q["sig"], data + b"x")
    assert e.value.status == 413
    with pytest.raises(ApiError) as e:
        svc.request_upload(ann, svc.cfg.max_upload_bytes + 1)
    assert e.value.status == 413
    clock.advance(svc.cfg.upload_url_ttl_ms + 1)
    with pytest.raises(ApiError) as e:
        svc.put_blob(path, int(q["expires"]), int(q["max"]), q["sig"], data)
    assert (e.value.status, e.value.code) == (403, "expired")


def test_post_is_processing_for_the_author_and_invisible_to_followers_until_ready():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pid = publish(svc, clock, ann, "p", process=False)
    assert svc.get_post(ann, pid)["status"] == "processing"
    assert feed_ids(svc, ann) == [pid]  # read your own post
    assert feed_ids(svc, ben) == []
    with pytest.raises(ApiError):
        svc.get_post(ben, pid)
    svc.process_pending()
    view = svc.get_post(ben, pid)
    assert view["status"] == "ready" and set(view["media"]) == {"thumb", "feed", "full"}
    assert feed_ids(svc, ben) == [pid]
    assert not svc.store.exists(f"uploads/{svc.posts.get(pid).upload_id}")  # the raw upload is gone


def test_create_post_needs_a_finished_upload_and_is_idempotent():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pending = svc.request_upload(ann, 100)["upload_id"]
    with pytest.raises(ApiError) as e:
        svc.create_post(ann, pending, "", "k0")
    assert e.value.code == "upload_incomplete"
    up = upload(svc, ann, sample_photo("a"))
    first, created = svc.create_post(ann, up, "hi", "k1")
    again, created2 = svc.create_post(ann, up, "hi", "k1")
    assert created and not created2 and first["post_id"] == again["post_id"]
    with pytest.raises(ApiError) as e:
        svc.create_post(ann, up, "hi", "k2")  # a new key cannot reuse a consumed upload
    assert e.value.code == "upload_used"
    assert svc.media_q.depth() == 1


def test_transient_errors_retry_then_succeed():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    up = upload(svc, ann, sample_photo("t"))
    pid = int(svc.create_post(ann, up)[0]["post_id"])
    svc.faults["media_fail"][up] = 2
    for _ in range(3):
        svc.process_pending()
        clock.advance(svc.cfg.max_backoff_ms)
    assert svc.posts.get(pid).status == "ready" and svc.media_q.stats["retries"] == 2


def test_worker_crash_is_redelivered_and_rewrites_the_same_keys():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    up = upload(svc, ann, sample_photo("c"))
    pid = int(svc.create_post(ann, up)[0]["post_id"])
    svc.faults["media_crash_after"][up] = 2
    assert svc.process_pending() == {"media_crash": 1}
    assert svc.posts.get(pid).status == "processing"
    clock.advance(svc.cfg.visibility_ms + 1)
    svc.process_pending()
    assert svc.posts.get(pid).status == "ready"
    assert len(svc.store.keys("media/")) == 3  # 5 writes, 3 objects


def test_corrupt_upload_fails_permanently_without_retries():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    up = upload(svc, ann, b"not an image at all")
    pid = int(svc.create_post(ann, up)[0]["post_id"])
    svc.process_pending()
    assert svc.posts.get(pid).status == "failed" and len(svc.media_q.dead) == 1
    assert svc.media_q.stats["retries"] == 0 and feed_ids(svc, ann) == []


def test_identical_photos_share_one_set_of_variants():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    a = publish(svc, clock, ann, "same")
    b = publish(svc, clock, ben, "same")
    assert svc.posts.get(a).media_hash == svc.posts.get(b).media_hash
    assert svc.stats["variants_written"] == 3 and svc.stats["media_deduped"] == 1
    svc.delete_post(ann, a)  # still used by ben's post: nothing purged
    assert len(svc.store.keys("media/")) == 3
    svc.delete_post(ben, b)
    assert svc.store.keys("media/") == []


def test_variants_have_no_metadata():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "gps")
    for key in svc.store.keys("media/"):
        assert decode_image(svc.store.get(key)).metadata == {}
    assert decode_image(sample_photo("gps")).metadata["gps"]  # the upload had it
    assert svc.posts.get(pid).status == "ready"


def test_an_unexpected_error_costs_the_job_an_attempt_and_not_the_worker(monkeypatch):
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    bad = publish(svc, clock, ann, "bad", process=False)
    good = publish(svc, clock, ann, "good", process=False)
    real = svc._materialize  # noqa: SLF001
    broken = svc.posts.get(bad).upload_id

    def materialize(upload_id):
        if upload_id == broken:
            raise KeyError("a bug")
        return real(upload_id)

    monkeypatch.setattr(svc, "_materialize", materialize)
    for _ in range(svc.cfg.max_attempts):
        svc.process_pending()
        clock.advance(svc.cfg.max_backoff_ms)
    assert feed_ids(svc, ben) == [good]
    assert svc.posts.get(bad).status == "failed" and svc.posts.get(bad).error == "unexpected KeyError"
    assert len(svc.media_q.dead) == 1 and svc.media_q.dead[0].attempts == 4


def test_a_failed_post_keeps_its_raw_upload_for_one_day():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "p", process=False)
    up = svc.posts.get(pid).upload_id
    svc.faults["media_fail"][up] = 99
    for _ in range(svc.cfg.max_attempts):
        svc.process_pending()
        clock.advance(svc.cfg.max_backoff_ms)
    assert svc.posts.get(pid).status == "failed" and svc.store.exists(f"uploads/{up}")
    clock.advance(DAY_MS)
    svc.tick()
    assert not svc.store.exists(f"uploads/{up}")


def test_a_deleted_post_leaves_nothing_of_a_crashed_worker_behind():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "p", process=False)
    svc.faults["media_crash_after"][svc.posts.get(pid).upload_id] = 2
    svc.process_pending()
    svc.delete_post(ann, pid)
    assert len(svc.store.keys("media/")) == 2
    clock.advance(svc.cfg.visibility_ms)
    assert svc.process_pending() == {"media_skipped": 1}
    assert svc.store.keys() == []


def test_deleting_a_post_whose_job_was_lost_still_deletes_the_raw_upload():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "p", process=False)
    svc.media_q.ack(svc.media_q.receive())  # as if the process had died before it queued the job
    svc.delete_post(ann, pid)
    svc.process_pending()
    assert svc.store.keys() == []


def test_an_upload_makes_one_post_or_one_story():
    svc, _ = make_service()
    (ann,) = users(svc, "ann")
    pending = svc.request_upload(ann, 100)["upload_id"]
    up = upload(svc, ann, sample_photo("s"))
    svc.add_story(ann, up)
    for call, code in [(lambda: svc.add_story(ann, pending), "upload_incomplete"),
                       (lambda: svc.add_story(ann, up), "upload_used"),
                       (lambda: svc.create_post(ann, up), "upload_used")]:
        with pytest.raises(ApiError) as e:
            call()
        assert (e.value.status, e.value.code) == (409, code)


def test_story_from_a_corrupt_upload_is_422():
    svc, _ = make_service()
    (ann,) = users(svc, "ann")
    up = upload(svc, ann, sample_photo("story"))
    up2 = upload(svc, ann, b"junk")
    svc.add_story(ann, up)
    with pytest.raises(ApiError) as e:
        svc.add_story(ann, up2)
    assert e.value.status == 422
