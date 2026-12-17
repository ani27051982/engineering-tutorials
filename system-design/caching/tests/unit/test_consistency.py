"""Unit tests: each cache/database race reproduced on an exact interleaving, and its fix.

A schedule lists which actor takes its next step: "R" is a reader doing
cache-aside (get, on a miss read the database, then fill), "W" a writer,
"A" and "B" two writers. Each test first shows the stale read with the weak
strategy, then the same interleaving with the fix.

Author: Animesh Kumar Dubey
"""

import pytest

from caching import consistency as c

pytestmark = pytest.mark.unit

# Reader misses and reads v1; writer commits v2 and deletes; reader fills v1.
STALE_FILL = ["R", "R", "W", "W", "R"]


def test_race_stale_fill_with_delete_after_commit():
    out = c.run_schedule(c.reader_writer_world(c.DeleteAfterCommit, warm=False), STALE_FILL)
    assert out.trace == ["R: miss", "R: read db v1", "W: commit", "W: done -> None", "R: done -> v1"]
    assert out.stale and out.cached == "v1" and out.committed == "v2"


def test_fix_versioned_set_refuses_the_stale_fill():
    out = c.run_schedule(c.reader_writer_world(c.VersionedSets, warm=False), STALE_FILL)
    assert not out.stale and out.cached is c.MISSING


def test_fix_lease_invalidated_by_delete_refuses_the_stale_fill():
    out = c.run_schedule(c.reader_writer_world(c.Leases, warm=False), STALE_FILL)
    assert out.trace[0] == "R: miss (lease)"
    assert not out.stale and out.cached is c.MISSING


def test_fix_double_delete_cleans_up_when_second_delete_comes_after_the_fill():
    world = c.reader_writer_world(c.DoubleDelete, warm=False)
    # The delayed second delete runs after the stale fill: stale only for a moment.
    late = c.run_schedule(world, ["R", "R", "W", "W", "R", "W"])
    assert not late.stale
    # A reader slower than the delay still wins: the window shrinks, it does not close.
    early = c.run_schedule(world, ["R", "R", "W", "W", "W", "R"])
    assert early.stale


def test_race_delete_before_commit_and_fix_delete_after_commit():
    # Writer deletes, reader misses and refills the old row, writer commits.
    bad = c.run_schedule(c.reader_writer_world(c.DeleteBeforeCommit, warm=True), ["W", "R", "R", "R", "W"])
    assert bad.stale and bad.cached == "v1"
    # Delete after commit: whatever the reader does, the final delete wins.
    for out in c.explore(c.reader_writer_world(c.DeleteAfterCommit, warm=True)):
        assert not out.stale


def test_race_update_on_write_two_writers_and_versioned_fix():
    schedule = ["A", "B", "B", "A"]  # A commits v2, B commits v3, B sets v3, A sets v2
    bad = c.run_schedule(c.two_writers_world(c.UpdateOnWrite), schedule)
    assert bad.stale and bad.cached == "v2" and bad.committed == "v3"
    good = c.run_schedule(c.two_writers_world(c.VersionedUpdateOnWrite), schedule)
    assert not good.stale and good.cached == "v3"


@pytest.mark.parametrize("name", ["versioned_sets", "leases", "versioned_update_on_write"])
def test_safe_strategies_are_never_stale_in_any_interleaving(name):
    strategy = c.STRATEGIES[name]
    for world in (c.reader_writer_world(strategy, False), c.reader_writer_world(strategy, True),
                  c.two_writers_world(strategy)):
        outcomes = c.explore(world)
        assert outcomes and not any(o.stale for o in outcomes)


def test_reordered_and_duplicate_invalidations_keep_the_newest_tombstone():
    cache = c.CacheServer()
    cache.set_if_newer("k", "v1", 1)
    cache.invalidate("k", 3)
    cache.invalidate("k", 2)  # late message from an older write
    cache.invalidate("k", 3)  # duplicate
    assert cache.version("k") == 3
    assert not cache.set_if_newer("k", "v2", 2)
    assert cache.set_if_newer("k", "v3", 3) and cache.get("k") == "v3"
    assert cache.rejected_sets == 1


def test_lease_only_first_misser_may_fill():
    cache = c.CacheServer()
    value, first = cache.lease_get("k")
    assert value is c.MISSING and first is not None
    assert cache.lease_get("k") == (c.MISSING, None)  # herd: no second lease
    assert cache.lease_set("k", "v", first)
    assert cache.lease_get("k") == ("v", None)
    assert not cache.lease_set("k", "w", first)  # a token works once


def test_run_schedule_rejects_a_finished_actor():
    world = c.reader_writer_world(c.DeleteAfterCommit, warm=True)
    with pytest.raises(ValueError):
        c.run_schedule(world, ["R", "R"])  # warm reader hits and finishes in one step
