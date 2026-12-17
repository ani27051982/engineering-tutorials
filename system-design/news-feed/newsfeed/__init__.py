"""News-feed tutorial: five worked examples of how a social feed is built.

* :mod:`newsfeed.fanout_write` - fan-out on write (push into followers' caches).
* :mod:`newsfeed.fanout_read` - fan-out on read (pull and merge at read time).
* :mod:`newsfeed.hybrid` - push for most authors, pull for celebrities.
* :mod:`newsfeed.ranking` - an integer score from recency and affinity.
* :mod:`newsfeed.pagination` - cursor pagination that is stable while posts arrive.

:class:`newsfeed.service.NewsFeedService` combines them and
:mod:`newsfeed.http_api` serves it over HTTP; :mod:`newsfeed.workload`
replays a seeded network against each strategy and counts the work.

Author: Animesh Kumar Dubey
"""

from newsfeed.clock import Clock, FakeClock, SequentialIds, SystemClock
from newsfeed.fanout_read import PullFeed
from newsfeed.fanout_write import PushFeed
from newsfeed.hybrid import HybridFeed
from newsfeed.model import FollowGraph, Post, PostStore
from newsfeed.pagination import Cursor, Page, cursor_page, offset_page
from newsfeed.ranking import AffinityStore, FeedRanker, ScoredPost
from newsfeed.service import NewsFeedService
from newsfeed.strategy import FeedCache, FeedStrategy, WorkCounters, merge_newest

__all__ = [
    "AffinityStore",
    "Clock",
    "Cursor",
    "FakeClock",
    "FeedCache",
    "FeedRanker",
    "FeedStrategy",
    "FollowGraph",
    "HybridFeed",
    "NewsFeedService",
    "Page",
    "Post",
    "PostStore",
    "PullFeed",
    "PushFeed",
    "ScoredPost",
    "SequentialIds",
    "SystemClock",
    "WorkCounters",
    "cursor_page",
    "merge_newest",
    "offset_page",
]
