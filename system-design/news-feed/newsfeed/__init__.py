"""News-feed tutorial: five worked examples of how a social feed is built.

* :mod:`newsfeed.fanout_write` - fan-out on write (push into followers' caches).
* :mod:`newsfeed.fanout_read` - fan-out on read (pull and merge at read time).
* :mod:`newsfeed.hybrid` - push for most authors, pull for celebrities.
* :mod:`newsfeed.ranking` - an integer score from recency and affinity.
* :mod:`newsfeed.pagination` - cursor pagination that is stable while posts arrive.

:class:`newsfeed.service.NewsFeedService` combines them and
:mod:`newsfeed.http_api` serves it over HTTP; :mod:`newsfeed.workload`
replays a seeded network against each strategy and counts the work.

Running it at scale (the "Going deeper" section of the README):

* :mod:`newsfeed.timeline_cache` - timelines sharded by user ID on a hash ring,
  trimmed, cached only for active users, rebuilt on a miss.
* :mod:`newsfeed.fanout_queue` - a partitioned, bounded fan-out queue and its workers.
* :mod:`newsfeed.scaled` - the hybrid built from those two, with eventual consistency.
* :mod:`newsfeed.threshold` - the celebrity threshold chosen from measured cost.
* :mod:`newsfeed.pipeline` - ranking pipeline: seen filter, feature deadline, fallback, breaker.
* :mod:`newsfeed.metrics`, :mod:`newsfeed.simulation`, :mod:`newsfeed.loadtest` -
  observability and ``make load-test``.

Author: Animesh Kumar Dubey
"""

from newsfeed.clock import Clock, FakeClock, SequentialIds, SystemClock
from newsfeed.fanout_queue import FanoutTask, FanoutWorker, PartitionedQueue, QueueFull, WorkerCrash
from newsfeed.fanout_read import PullFeed
from newsfeed.fanout_write import PushFeed
from newsfeed.hybrid import HybridFeed
from newsfeed.model import FollowGraph, Post, PostStore
from newsfeed.pagination import Cursor, Page, cursor_page, offset_page
from newsfeed.pipeline import CircuitBreaker, FeatureStore, RankingPipeline, SeenStore
from newsfeed.ranking import AffinityStore, FeedRanker, ScoredPost
from newsfeed.scaled import ScaledFeed
from newsfeed.service import NewsFeedService, scaled_fanout
from newsfeed.strategy import FeedCache, FeedStrategy, WorkCounters, merge_newest
from newsfeed.threshold import UnitCosts, choose_threshold, threshold_costs
from newsfeed.timeline_cache import HashRing, HotTimelineCache, ShardedTimelineCache

__all__ = [
    "AffinityStore",
    "CircuitBreaker",
    "Clock",
    "Cursor",
    "FakeClock",
    "FanoutTask",
    "FanoutWorker",
    "FeatureStore",
    "FeedCache",
    "FeedRanker",
    "FeedStrategy",
    "FollowGraph",
    "HashRing",
    "HotTimelineCache",
    "HybridFeed",
    "NewsFeedService",
    "Page",
    "PartitionedQueue",
    "Post",
    "PostStore",
    "PullFeed",
    "PushFeed",
    "QueueFull",
    "RankingPipeline",
    "ScaledFeed",
    "ScoredPost",
    "SeenStore",
    "SequentialIds",
    "ShardedTimelineCache",
    "SystemClock",
    "UnitCosts",
    "WorkCounters",
    "WorkerCrash",
    "choose_threshold",
    "cursor_page",
    "merge_newest",
    "offset_page",
    "scaled_fanout",
    "threshold_costs",
]
