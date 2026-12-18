"""Back-of-the-envelope capacity plan for a large photo-sharing deployment.

Every input is an explicit, assumed number in :class:`Assumptions` (round
numbers of the right order for a very large app, not any company's
figures). Every output is derived from them with the same rules the code
uses: variant sizes come from :func:`photofeed.media.variant_dims` and
:func:`photofeed.media.modelled_bytes`, feed cache memory from
:class:`photofeed.feed.FeedCache`'s entry size.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import asdict, dataclass

from photofeed.feed import FeedCache
from photofeed.media import VARIANTS, modelled_bytes, variant_dims

DAY_S = 86_400


@dataclass(frozen=True)
class Assumptions:
    """Inputs of the plan (all assumed)."""

    daily_active_users: int = 50_000_000  # a large app; 10x and 100x are in scaled()
    feed_pages_per_user_day: int = 36  # 12 sessions x 3 pages
    images_per_page: int = 6  # feed-size images actually loaded per page
    uploads_per_user_day: float = 0.2  # 100 million photos a day
    likes_per_user_day: int = 8
    comments_per_user_day: float = 0.8
    peak_factor: float = 2.5  # evening peak over the daily average
    upload_peak_factor: float = 3.0
    photo_width: int = 3_024  # a 12 MP phone photo, portrait
    photo_height: int = 4_032
    dedupe_rate: float = 0.03  # reposts of identical bytes
    original_storage_overhead: float = 1.4  # erasure coding on the cold tier
    variant_storage_overhead: float = 3.0  # three replicas on the hot tier
    feed_entries_per_user: int = 500
    feed_cache_replicas: int = 2
    cache_node_gb: int = 64
    warm_follower_fraction: float = 0.5  # followers with a warm feed cache (active recently)
    avg_followers_pushed: int = 300  # followers of a typical (non-celebrity) poster
    cdn_hit_ratio: float = 0.95
    feed_reads_per_server: int = 2_000  # per second at 60% CPU
    processing_cpu_s: float = 0.35  # decode, three resizes, strip metadata
    cores_per_worker_box: int = 32
    worker_target_utilisation: float = 0.7
    row_bytes_like: int = 40
    row_bytes_post: int = 500
    row_bytes_comment: int = 200
    db_replicas: int = 3
    db_node_tb: float = 4.0
    db_writes_per_node: int = 10_000
    celebrity_followers: int = 30_000_000
    fanout_writes_per_s_fleet: int = 60_000  # the fan-out fleet sized for the peak above


def _tb(b: float) -> float:
    return round(b / 1e12, 1)


def plan(a: Assumptions = Assumptions()) -> dict:
    """The plan as rows of (step, rule, value) plus the raw numbers."""
    dau = a.daily_active_users
    feed_reads = dau * a.feed_pages_per_user_day / DAY_S
    uploads = dau * a.uploads_per_user_day / DAY_S
    likes = dau * a.likes_per_user_day / DAY_S
    comments = dau * a.comments_per_user_day / DAY_S
    w, h = a.photo_width, a.photo_height
    original = modelled_bytes(w, h, None)
    variants = {n: modelled_bytes(*variant_dims(w, h, n), n) for n in VARIANTS}
    stored_per_day = dau * a.uploads_per_user_day * (1 - a.dedupe_rate)
    orig_day = stored_per_day * original * a.original_storage_overhead
    var_day = stored_per_day * sum(variants.values()) * a.variant_storage_overhead
    feed_bytes_user = FeedCache.VIEWER_BYTES + FeedCache.ENTRY_BYTES * a.feed_entries_per_user
    feed_cache = dau * feed_bytes_user * a.feed_cache_replicas
    cache_nodes = math.ceil(feed_cache / (a.cache_node_gb * 1e9 * 0.75))  # 75% of RAM for data
    egress = dau * a.feed_pages_per_user_day * a.images_per_page * variants["feed"]
    fanout = dau * a.uploads_per_user_day * a.avg_followers_pushed * a.warm_follower_fraction / DAY_S
    rows_day = (dau * a.likes_per_user_day * a.row_bytes_like + dau * a.uploads_per_user_day * a.row_bytes_post
                + dau * a.comments_per_user_day * a.row_bytes_comment)
    db_writes_peak = (likes + comments + uploads) * a.peak_factor
    db_nodes_storage = math.ceil(rows_day * 365 * a.db_replicas / (a.db_node_tb * 1e12))
    db_nodes_writes = math.ceil(db_writes_peak * a.db_replicas / a.db_writes_per_node)
    proc_cores = uploads * a.upload_peak_factor * a.processing_cpu_s / a.worker_target_utilisation
    celeb_push_s = a.celebrity_followers * a.warm_follower_fraction / a.fanout_writes_per_s_fleet
    numbers = {
        "feed_reads_per_s": round(feed_reads), "feed_reads_peak_per_s": round(feed_reads * a.peak_factor),
        "uploads_per_s": round(uploads), "uploads_peak_per_s": round(uploads * a.upload_peak_factor),
        "likes_per_s": round(likes), "likes_peak_per_s": round(likes * a.peak_factor),
        "comments_per_s": round(comments),
        "original_bytes": original, "variant_bytes": variants, "variants_total_bytes": sum(variants.values()),
        "variant_dims": {n: list(variant_dims(w, h, n)) for n in VARIANTS},
        "storage_originals_tb_per_day": _tb(orig_day), "storage_variants_tb_per_day": _tb(var_day),
        "storage_tb_per_day": _tb(orig_day + var_day),
        "storage_pb_per_year": round((orig_day + var_day) * 365 / 1e15, 1),
        "feed_cache_bytes_per_user": feed_bytes_user, "feed_cache_tb": _tb(feed_cache),
        "feed_cache_nodes": cache_nodes,
        "cdn_egress_pb_per_day": round(egress / 1e15, 1),
        "cdn_egress_tbps_avg": round(egress * 8 / DAY_S / 1e12, 2),
        "cdn_egress_tbps_peak": round(egress * 8 / DAY_S / 1e12 * a.peak_factor, 2),
        "origin_egress_tb_per_day": _tb(egress * (1 - a.cdn_hit_ratio)),
        "fanout_writes_per_s": round(fanout), "fanout_writes_peak_per_s": round(fanout * a.upload_peak_factor),
        "feed_servers": math.ceil(feed_reads * a.peak_factor / a.feed_reads_per_server),
        "processing_cores": math.ceil(proc_cores),
        "processing_boxes": math.ceil(proc_cores / a.cores_per_worker_box),
        "db_rows_gb_per_day": round(rows_day / 1e9),
        "db_nodes": max(db_nodes_storage, db_nodes_writes),
        "db_nodes_for_storage_1y": db_nodes_storage, "db_nodes_for_peak_writes": db_nodes_writes,
        "celebrity_push_seconds_of_whole_fleet": round(celeb_push_s),
    }
    n = numbers
    rows = [
        ("Feed reads", f"{dau / 1e6:,.0f} M DAU x {a.feed_pages_per_user_day} pages / 86,400 s, x {a.peak_factor} peak",
         f"{n['feed_reads_per_s']:,}/s, peak {n['feed_reads_peak_per_s']:,}/s"),
        ("Uploads", f"x {a.uploads_per_user_day} photos per user per day, x {a.upload_peak_factor} peak",
         f"{n['uploads_per_s']:,}/s, peak {n['uploads_peak_per_s']:,}/s"),
        ("Likes", f"x {a.likes_per_user_day} per user per day, x {a.peak_factor} peak",
         f"{n['likes_per_s']:,}/s, peak {n['likes_peak_per_s']:,}/s"),
        ("One photo", f"{w} x {h} original at 0.25 B/px; thumb, feed, full variants",
         f"{original / 1e6:.2f} MB + {sum(variants.values()) / 1e6:.2f} MB of variants"),
        ("Photo storage", f"x {1 - a.dedupe_rate:.0%} after dedupe; originals x {a.original_storage_overhead} "
                          f"(erasure coded), variants x {a.variant_storage_overhead:g} (replicas)",
         f"{n['storage_tb_per_day']:,} TB/day, {n['storage_pb_per_year']} PB/year"),
        ("Feed cache", f"{a.feed_entries_per_user} ids x {FeedCache.ENTRY_BYTES} B + {FeedCache.VIEWER_BYTES} B per "
                       f"user, x {a.feed_cache_replicas} replicas, {a.cache_node_gb} GB nodes at 75%",
         f"{n['feed_cache_tb']} TB, {n['feed_cache_nodes']} nodes"),
        ("Fan-out writes", f"uploads x {a.avg_followers_pushed} followers x {a.warm_follower_fraction:.0%} warm",
         f"{n['fanout_writes_per_s']:,}/s, peak {n['fanout_writes_peak_per_s']:,}/s"),
        ("CDN egress", f"pages x {a.images_per_page} feed images of {variants['feed'] / 1e3:.0f} KB; "
                       f"{a.cdn_hit_ratio:.0%} edge hits",
         f"{n['cdn_egress_pb_per_day']} PB/day ({n['cdn_egress_tbps_peak']} Tbit/s peak), origin "
         f"{n['origin_egress_tb_per_day']:,} TB/day"),
        ("Feed servers", f"peak / {a.feed_reads_per_server:,} reads/s per server", f"{n['feed_servers']:,}"),
        ("Media workers", f"peak uploads x {a.processing_cpu_s} CPU s / {a.worker_target_utilisation:.0%}",
         f"{n['processing_cores']:,} cores, {n['processing_boxes']} boxes of {a.cores_per_worker_box}"),
        ("Metadata DB", f"likes, posts, comments rows; x {a.db_replicas} replicas; {a.db_node_tb:g} TB or "
                        f"{a.db_writes_per_node:,} writes/s per node",
         f"{n['db_rows_gb_per_day']} GB/day, {n['db_nodes']} nodes for a year"),
        ("Celebrity push", f"{a.celebrity_followers / 1e6:.0f} M followers x {a.warm_follower_fraction:.0%} warm / "
                           f"{a.fanout_writes_per_s_fleet:,} writes/s",
         f"{n['celebrity_push_seconds_of_whole_fleet']} s of the whole fan-out fleet per post"),
    ]
    return {"assumptions": asdict(a), "numbers": numbers,
            "rows": [{"step": s, "rule": r, "value": v} for s, r, v in rows]}


def scaled(factor: float) -> dict:
    """The headline numbers at ``factor`` times the daily active users."""
    base = Assumptions()
    p = plan(Assumptions(**{**asdict(base), "daily_active_users": int(base.daily_active_users * factor)}))["numbers"]
    keys = ("feed_reads_peak_per_s", "storage_tb_per_day", "feed_cache_tb", "feed_cache_nodes", "cdn_egress_tbps_peak",
            "feed_servers", "processing_boxes", "db_nodes")
    return {k: p[k] for k in keys}
