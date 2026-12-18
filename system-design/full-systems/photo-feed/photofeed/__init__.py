"""A photo-sharing system (in the style of a photo app like Instagram), built to be read and run.

Upload through pre-signed URLs to object storage, an async processing
pipeline with retries and a dead-letter queue, content-addressed dedupe,
Snowflake ids that sort by time and route by shard, a hybrid fan-out feed
with read-time privacy checks, ranking and stable cursors, sharded like
counters, a CDN with signed URLs and purge on delete, stories with a TTL
index, logical shards over database nodes, metrics, a virtual-clock
simulation of an evening peak and a capacity plan.

Author: Animesh Kumar Dubey
"""

from photofeed.clock import FakeClock, SystemClock
from photofeed.feed import FeedConfig
from photofeed.service import ApiError, Config, PhotoService

__all__ = ["ApiError", "Config", "FakeClock", "FeedConfig", "PhotoService", "SystemClock"]
