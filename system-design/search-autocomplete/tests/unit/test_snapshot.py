"""Unit tests for offline builds: frozen snapshots, checksums, validation, the store, the blocklist.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.safety import Blocklist
from autocomplete.snapshot import IndexBuilder, SnapshotStore, trie_checksum, validate
from autocomplete.trie import Trie

pytestmark = pytest.mark.unit

SCORES = {"car": 40, "card": 25, "care": 55, "cart": 70, "cat": 90, "dog": 60, "door": 30, "zebra": 5}


def test_build_splits_by_boundaries_and_freezes_every_shard():
    snap = IndexBuilder(2, k=3).build(SCORES, version=1, built_at=10, watermark=10, boundaries=["", "d"])
    assert [len(t) for t in snap.shards] == [5, 3]
    assert snap.shards_for_prefix("ca") == [0] and snap.shards_for_prefix("") == [0, 1]
    assert snap.shard_for_query("dog") == 1 and snap.queries == 8
    assert all(t.frozen for t in snap.shards)
    with pytest.raises(RuntimeError):
        snap.shards[0].set_score("cab", 1)  # a served index never changes in place
    with pytest.raises(TypeError):
        snap.scores["new"] = 1  # read-only view


def test_same_input_gives_the_same_checksums_and_any_change_moves_them():
    b = IndexBuilder(2, k=3)
    one = b.build(SCORES, 1, 0, 0, boundaries=["", "d"])
    two = b.build(dict(reversed(list(SCORES.items()))), 2, 5, 5, boundaries=["", "d"])
    assert one.checksum == two.checksum and one.shard_checksums == two.shard_checksums
    three = b.build({**SCORES, "cat": 91}, 3, 0, 0, boundaries=["", "d"])
    assert three.shard_checksums[0] != one.shard_checksums[0]
    assert three.shard_checksums[1] == one.shard_checksums[1]
    assert trie_checksum(Trie.from_scores({"a": 1})) != trie_checksum(Trie.from_scores({"a": 2}))


def test_boundaries_must_start_empty_and_increase():
    b = IndexBuilder(2)
    with pytest.raises(ValueError):
        b.build(SCORES, 1, 0, 0, boundaries=["", ""])
    with pytest.raises(ValueError):
        b.build(SCORES, 1, 0, 0, boundaries=["a", "d"])
    with pytest.raises(ValueError):
        IndexBuilder(2, boundaries=[""])


def test_blocked_queries_are_left_out_at_build_time():
    snap = IndexBuilder(1, blocklist=Blocklist(["dog"])).build(SCORES, 1, 0, 0)
    assert "dog" not in snap.scores and snap.removed == ("dog",)
    assert snap.describe()["removed_by_blocklist"] == 1


def test_validation_names_every_problem():
    b = IndexBuilder(2, k=3)
    serving = b.build(SCORES, 1, 100, 100, boundaries=["", "d"])
    assert validate(serving, None) == []
    assert validate(b.build({**SCORES, "cab": 1}, 2, 200, 200), serving) == []
    assert validate(b.build({}, 3, 200, 200, boundaries=["", "d"]), None) == ["empty index"]
    shrunk = b.build({"cat": 1, "dog": 1}, 4, 200, 200, boundaries=["", "d"])
    assert any("shrank from 8 to 2" in p for p in validate(shrunk, serving))
    older = b.build(SCORES, 5, 200, 50, boundaries=["", "d"])
    assert any("older logs" in p for p in validate(older, serving))
    other = IndexBuilder(3).build(SCORES, 6, 200, 200)
    assert any("3 shards" in p for p in validate(other, serving))
    assert any("blocked" in p for p in validate(serving, None, Blocklist(["cat"])))


def test_store_hands_out_versions_once_and_keeps_the_newest():
    store = SnapshotStore(keep=2)
    b = IndexBuilder(1)
    for _ in range(3):
        store.publish(b.build(SCORES, store.next_version(), 0, 0))
    assert store.versions() == [2, 3] and store.next_version() == 4
    with pytest.raises(KeyError):
        store.get(1)
    with pytest.raises(ValueError):
        store.publish(b.build(SCORES, 3, 0, 0))
    with pytest.raises(ValueError):
        SnapshotStore(keep=1)


def test_store_never_drops_a_version_that_is_in_use():
    store = SnapshotStore(keep=2)
    b = IndexBuilder(1)
    for _ in range(5):
        store.publish(b.build(SCORES, store.next_version(), 0, 0), in_use=[1])
    assert store.versions() == [1, 4, 5]
    store.publish(b.build(SCORES, store.next_version(), 0, 0), in_use=[5])
    assert store.versions() == [5, 6]


def test_blocklist_matches_whole_words_only():
    bl = Blocklist(["scam", "free gift card"])
    assert bl.blocks("crypto scam alert") and bl.blocks("SCAM") and bl.blocks("Free  Gift Card now")
    assert not bl.blocks("scampi recipe")  # a substring is not a word
    assert not bl.blocks("free card gift")  # a phrase must appear in order
    assert bl.filter([{"q": "scam"}, {"q": "scampi"}], key=lambda r: r["q"]) == ([{"q": "scampi"}], 1)
    assert bl.blocks("crypto 'scam' alert") and bl.blocks("the scam's victims")  # quotes and 's change nothing
    assert Blocklist(["kid's club"]).blocks("kid's club opening") and not Blocklist(["kid's club"]).blocks("kid club")
    v = bl.version
    assert bl.add("scam") is False and bl.version == v  # already there: no change, no new version
    assert bl.remove("scam") is True and bl.version == v + 1 and not bl.blocks("scam")
    with pytest.raises(ValueError):
        bl.add("!!!")
