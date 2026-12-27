"""Unit: the image format, variants, signed URLs, the object store and the CDN.

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.client import sample_photo
from photofeed.media import Cdn, CorruptImage, EdgeCache, ObjectStore, Signer, content_hash, decode_image, \
    encode_image, make_variant, modelled_bytes, variant_dims

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("bad", [
    b"",
    b"\xff\xd8 a real JPEG is not this format",
    encode_image(10, 10, {"camera": "x"})[:20],  # metadata cut off
    encode_image(0, 10),  # zero width
    b"PFIMG1" + (10).to_bytes(4, "big") * 2 + (2).to_bytes(4, "big") + b"[]",  # metadata not an object
    b"PFIMG1" + (10).to_bytes(4, "big") * 2 + (65_536).to_bytes(4, "big") + b"[" * 65_536,  # nested too deeply
    encode_image(10, 10, {"camera": "x" * 65_536}),  # more metadata than a JPEG can hold
], ids=["empty", "jpeg", "cut off", "zero width", "a list", "nested", "too long"])
def test_decode_rejects_garbage_and_truncation(bad):
    with pytest.raises(CorruptImage):
        decode_image(bad)


def test_content_hash_ignores_metadata():
    a = decode_image(sample_photo("same", gps="1,1"))
    b = decode_image(sample_photo("same", gps="2,2"))
    assert a.metadata != b.metadata and content_hash(a) == content_hash(b)
    assert content_hash(a) != content_hash(decode_image(sample_photo("other")))


@pytest.mark.parametrize("w,h,name,want", [
    (4032, 3024, "thumb", (150, 150)),
    (4032, 3024, "feed", (1080, 810)),
    (3024, 4032, "feed", (1080, 1350)),  # portrait clamped to 4:5
    (4000, 1000, "feed", (1080, 565)),  # panorama clamped to 1.91:1
    (3024, 4032, "full", (1536, 2048)),
    (100, 80, "full", (100, 80)),  # never upscaled
    (100, 80, "thumb", (80, 80)),
])
def test_variant_dimensions(w, h, name, want):
    assert variant_dims(w, h, name) == want


def test_variants_strip_metadata_and_apply_orientation():
    img = decode_image(sample_photo("rot", 4032, 3024, orientation=6))
    obj, size, dims = make_variant(img, content_hash(img), "full")
    out = decode_image(obj)
    assert out.metadata == {} and dims == (1536, 2048)  # rotated to portrait
    assert size == modelled_bytes(1536, 2048, "full")


def test_an_empty_secret_is_refused_and_a_strange_signature_is_just_wrong():
    with pytest.raises(ValueError):
        Signer(b"")
    assert Signer(b"k").verify("GET", "/media/h/feed", 1_000, "\u00e9", 1) == "bad_signature"


def test_signer_checks_signature_then_expiry():
    s = Signer(b"k")
    sig = s.sign("PUT", "/uploads/u1", 1_000, "500")
    assert s.verify("PUT", "/uploads/u1", 1_000, sig, 999, "500") == "ok"
    assert s.verify("PUT", "/uploads/u1", 1_000, sig, 1_001, "500") == "expired"
    assert s.verify("PUT", "/uploads/u1", 1_000, sig, 999, "5000") == "bad_signature"  # max raised
    assert s.verify("GET", "/uploads/u1", 1_000, sig, 999, "500") == "bad_signature"
    assert s.verify("PUT", "/uploads/u1", 2_000, sig, 999, "500") == "bad_signature"  # expiry extended
    assert Signer(b"other").verify("PUT", "/uploads/u1", 1_000, sig, 999, "500") == "bad_signature"


def test_object_store_overwrite_is_idempotent():
    st = ObjectStore()
    e1 = st.put("media/x/feed", b"abc", 100)
    e2 = st.put("media/x/feed", b"abc", 100)
    assert e1 == e2 and st.keys("media/") == ["media/x/feed"] and st.modelled_total() == 100
    assert st.delete("media/x/feed") and not st.exists("media/x/feed") and st.get("media/x/feed") is None


def test_edge_cache_evicts_least_recently_used_by_bytes():
    e = EdgeCache("e", 10)
    e.put("a", b"", 4)
    e.put("b", b"", 4)
    assert e.get("a") is not None  # a is now most recent
    e.put("c", b"", 4)
    assert e.get("b") is None and e.get("a") is not None and e.evictions == 1
    e.put("huge", b"", 11)  # larger than the edge: not cached
    assert e.get("huge") is None


def _cdn(**kw):
    st = ObjectStore()
    st.put("media/h/feed", b"pixels", 1000)
    return Cdn(st, Signer(b"k"), ("e1",), 10_000, ttl_ms=3_600_000, bucket_ms=600_000, **kw), st


def test_cdn_miss_then_hit_and_denies_bad_urls():
    cdn, _ = _cdn()
    url = cdn.signed_url("/media/h/feed", 1_000)
    path, q = url.split("?")
    expires, sig = (p.split("=")[1] for p in q.split("&"))
    assert int(expires) % 600_000 == 0 and int(expires) >= 1_000 + 3_600_000
    assert cdn.get("e1", path, int(expires), sig, 2_000)[2] == "MISS"
    assert cdn.get("e1", path, int(expires), sig, 3_000)[2] == "HIT"
    assert cdn.get("e1", "/media/h/full", int(expires), sig, 3_000)[0] == 403  # signature is per path
    assert cdn.get("e1", path, int(expires), sig, int(expires) + 1)[0] == 403  # expired
    assert cdn.origin_fetches == 1 and cdn.hit_ratio() == 0.5


def test_bucketed_expiry_gives_viewers_identical_urls():
    cdn, _ = _cdn()
    assert cdn.signed_url("/media/h/feed", 1_000) == cdn.signed_url("/media/h/feed", 500_000)


def test_purge_drops_every_cached_copy():
    cdn, st = _cdn(key_includes_query=True)
    for t in (1_000, 700_000):  # two buckets, two cache keys for the same path
        path, q = cdn.signed_url("/media/h/feed", t).split("?")
        exp, sig = (p.split("=")[1] for p in q.split("&"))
        cdn.get("e1", path, int(exp), sig, t)
    assert cdn.purge("/media/h/feed") == 2
