"""``python3 -m sharding.demo``: the advanced worked examples, printed step by step.

1. An online split of a hot shard with writes in every phase and a router
   that still holds the old map.
2. A cross-shard transfer as a saga, including a failed credit that is
   compensated.
3. Local vs global secondary index right after a write.

Everything runs on a virtual clock in a fraction of a second, so ``make
run-all`` can include it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter

from sharding.clock import VirtualClock
from sharding.cluster import Cluster
from sharding.indexes import GlobalIndex, GlobalIndexer, find_by_global_index, find_by_local_index
from sharding.resharding import ReshardJob, plan_hot_split
from sharding.saga import TransferSaga
from sharding.shard_map import slot_of


def online_split() -> None:
    """Worked example: split s2 into s2 + s4 while writes continue."""
    print("== 1. Online split of a hot shard")
    cluster = Cluster(["s0", "s1", "s2", "s3"])
    router = cluster.router(name="app", clock=VirtualClock())
    for i in range(4_000):
        router.put(f"k{i}", i)
    stale = cluster.router(name="stale", clock=VirtualClock())
    print(f"map v{cluster.shard_map.version}, keys per shard {cluster.distribution()}")
    load = Counter(slot_of(k) for k in cluster.nodes["s2"].data)
    plan = plan_hot_split(cluster.shard_map, "s2", load)
    print(f"plan: move slots [{plan.at}, {plan.hi}) of s2 to s4 "
          f"(load {plan.left_load:.0f} stays, {plan.right_load:.0f} moves)")
    cluster.add_node("s4")
    job = ReshardJob(cluster.map_service, cluster.nodes, plan.at, plan.hi, "s4", batch_size=100)
    job.start()
    job.copy_batch()
    print(f"copying: dual writes on, cursor after batch 1 = {job.cursor}")
    for i in range(0, 4_000, 7):
        router.put(f"k{i}", -i)
    job.backfill()
    report = job.verify()
    print(f"verified: {report.slots_checked} slots, {report.source_keys} keys on both sides, "
          f"{len(report.mismatched_slots)} mismatches")
    version = job.cutover()
    print(f"cut over: map v{version}; stale router still caches v{stale.map.version}")
    moved_key = next(f"k{i}" for i in range(4_000) if plan.at <= slot_of(f"k{i}") < plan.hi)
    record = stale.get(moved_key)
    print(f"stale router reads {moved_key}: hops {stale.last_hops} -> value {record.value}, now caches "
          f"v{stale.map.version}")
    dropped = job.cleanup()
    print(f"cleanup: s2 dropped {dropped} old rows; keys per shard {cluster.distribution()}")


def saga() -> None:
    """Worked example: a transfer across shards, then one whose credit fails."""
    print("\n== 2. Cross-shard transfer as a saga")
    cluster = Cluster(["s0", "s1", "s2", "s3"])
    router = cluster.router(clock=VirtualClock())
    router.put("acct:ada", 100)
    router.put("acct:alan", 50)
    print(f"acct:ada on {router.owner('acct:ada')}, acct:alan on {router.owner('acct:alan')}")
    print("transfer 30:", TransferSaga(router).transfer("t-1", "acct:ada", "acct:alan", 30),
          {k: router.get(k).value for k in ("acct:ada", "acct:alan")})
    cluster.nodes[router.owner("acct:alan")].down = True
    print("transfer 20 with acct:alan's shard down:",
          TransferSaga(router).transfer("t-2", "acct:ada", "acct:alan", 20),
          "acct:ada =", router.get("acct:ada").value)


def indexes() -> None:
    """Worked example: the global index lags, the local index does not."""
    print("\n== 3. Local vs global secondary index")
    cluster = Cluster(["s0", "s1", "s2", "s3"], index_fields=("email",))
    index = GlobalIndex("email", cluster.shard_map)
    indexer = GlobalIndexer(cluster.nodes, index)
    router = cluster.router(clock=VirtualClock())
    router.put("user:1", {"email": "ada@example.com"})
    local = find_by_local_index(cluster.nodes, cluster.shard_map, "email", "ada@example.com")
    print(f"local index: {len(local.rows)} hit after asking {len(local.shards_ok)} shards")
    print(f"global index before the indexer runs: "
          f"{len(find_by_global_index(router, index, 'ada@example.com')['rows'])} hits, "
          f"{indexer.pending()} event pending")
    indexer.drain()
    found = find_by_global_index(router, index, "ada@example.com")
    print(f"global index after drain: {len(found['rows'])} hit from partition {found['partition']} only")


if __name__ == "__main__":
    online_split()
    saga()
    indexes()
