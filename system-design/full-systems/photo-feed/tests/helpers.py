"""Helpers shared by the unit and regression tests.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from photofeed.client import post_photo, sample_photo
from photofeed.clock import FakeClock
from photofeed.feed import FeedConfig
from photofeed.service import Config, PhotoService
from photofeed.simulation import T0


def make_service(start: int = T0, feed: FeedConfig | None = None, **cfg) -> tuple[PhotoService, FakeClock]:
    """A service on a fake clock at 19:00 of day 30 (so ids carry a sensible time)."""
    clock = FakeClock(start)
    return PhotoService(clock, Config(feed=feed or FeedConfig(), **cfg)), clock


def users(svc: PhotoService, *names: str, private: tuple[str, ...] = ()) -> list[int]:
    """Create users; returns their ids in order."""
    return [svc.create_user(n, n in private).user_id for n in names]


def publish(svc: PhotoService, clock: FakeClock, author: int, seed: str, caption: str = "",
            key: str | None = None, process: bool = True) -> int:
    """Upload, post and (by default) run the workers; one ms passes so ids order by time."""
    clock.advance(1)
    pid = post_photo(svc, author, sample_photo(seed), caption, key)
    if process:
        svc.process_pending()
    return pid


def feed_ids(svc: PhotoService, viewer: int, limit: int = 50) -> list[int]:
    """Every post id in the viewer's feed, paged to the end."""
    out: list[int] = []
    page, _ = svc.read_feed(viewer, limit)
    out += [int(p["post_id"]) for p in page["posts"]]
    while page["next_cursor"]:
        page, _ = svc.read_feed(viewer, limit, page["next_cursor"])
        out += [int(p["post_id"]) for p in page["posts"]]
    return out
