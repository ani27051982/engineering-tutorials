"""``make run-all`` part 1: run the six worked examples and the capacity plan, print what each shows.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from photofeed.capacity import plan
from photofeed.examples import fanout_strategies, likes_at_scale, partitioning, privacy_and_delivery, \
    ranking_pagination, upload_pipeline


def main() -> int:
    """Print one block per example."""
    u = upload_pipeline()
    print("1. Upload pipeline")
    print(f"   refused: {u['refused']}")
    print(f"   post is '{u['create_post']['status']}' for its author at once, the follower sees "
          f"{u['before_processing']['follower_sees']} posts; after processing {u['after_processing']['follower_sees']}")
    print(f"   variants: " + ", ".join(f"{n} {v['width']}x{v['height']} {v['bytes']:,} B" for n, v in u["variants"].items())
          + f"; metadata left in a variant: {u['metadata_in_variant']}")
    print(f"   duplicate upload: {u['dedupe']['variants_written_for_duplicate']} variants written; crash after 2 "
          f"variants: {u['worker_crash']['variant_writes']} writes, {u['worker_crash']['variant_objects']} objects, "
          f"{u['worker_crash']['status']}; corrupt file: {u['corrupt']['status']} after {u['corrupt']['retries']} retries")
    f = fanout_strategies()
    print("2. Fan-out strategies (1,200-follower star, threshold 1,000)")
    for s in ("push", "pull", "hybrid"):
        r = f[s]
        print(f"   {s:<6} writes per post {r['writes_per_normal_post']:>6}, star post {r['writes_for_star_post']:>5}, "
              f"timelines pulled per read {r['timelines_pulled_per_read']:>5}, cache entries {r['feed_cache_entries']:,}")
    print(f"   same feeds under all three: {f['same_feeds']}; modes as followers drop: "
          + ", ".join(f"{m['followers']} -> {m['delivery']}" for m in f["hysteresis"]["modes"]))
    r = ranking_pagination()
    print("3. Ranking and pagination")
    print("   top 3: " + "; ".join(f"{t['caption']} by {t['author']} ({t['age_min']} min, score {t['score']})"
                                    for t in r["top5"][:3]))
    print(f"   session cursor: {r['session_cursor']}; offset pages: {r['offset_pagination']}")
    lk = likes_at_scale()
    print("4. Likes at scale")
    print(f"   hot post split to {lk['hot_post']['rows_after_split']} rows at like {lk['hot_post']['split_at']['like_number']}"
          f"; before aggregation the liker sees {lk['before_aggregation']['fan0_sees']}, the author "
          f"{lk['before_aggregation']['star_sees']}; after: {lk['after_aggregation']['display']}")
    print(f"   reordered like/unlike: {lk['reordered_like_unlike']}; drift {lk['drift']}")
    p = privacy_and_delivery()
    print("5. Privacy and delivery")
    print(f"   block after fan-out: cache trusted -> bob sees {p['block_after_fanout']['cache_trusted']['bob_sees_after_block']}, "
          f"checked at read -> {p['block_after_fanout']['checked_at_read']['bob_sees_after_block']}")
    print("   CDN: " + "; ".join(f"{k}: {v['hit_ratio']:.1%}" for k, v in p["cdn_cache_key"].items()))
    print(f"   stories: {p['stories']}")
    pt = partitioning()
    print("6. Partitioning")
    print(f"   add a 5th node: {pt['add_node']['moved_shards']} of {pt['logical_shards']} logical shards, "
          f"{pt['add_node']['moved_rows_fraction']:.1%} of rows move (hash mod N would move "
          f"{pt['hash_mod_n_moved_fraction_4_to_5']:.1%}); too big to move: {pt['hot_logical_shard']['too_big']}")
    print(f"   follow relay: {pt['follow_relay']}; ids: {pt['ids']}")
    print("Capacity plan")
    for row in plan()["rows"]:
        print(f"   {row['step']:<15} {row['value']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
