"""Snowflake-style 64-bit IDs that sort by time and carry their logical shard.

Layout (most significant bit first)::

    | 1 bit 0 | 41 bits ms since 2024-01-01 | 13 bits logical shard | 9 bits sequence |

* **Sort by time.** The milliseconds are the high bits, so ``ORDER BY id``
  is ``ORDER BY created_at`` (to the millisecond, then by shard), with no
  second index. Feeds, timelines and cursors compare ids.
* **Route by id.** The 13 shard bits hold the logical shard of the owner
  (the author of a post, the user itself for a user id), so ``GET
  /posts/{id}`` finds the right database without a lookup table. A
  photo-sharing app like Instagram described the same idea in a public 2012
  engineering post (ids generated inside each logical shard); this is a
  simplified version.
* **No coordination between shards.** Each logical shard has its own
  sequence, so 512 ids per millisecond per shard (512,000/s per shard) need
  no central counter. Inside a shard there must be only **one** generator:
  here that is this object, in production the shard's own database. Two
  API servers that each kept a sequence for the same shard would hand out
  the same id.
* **Clock going backwards.** An NTP step back must not produce an id that
  sorts before one already issued (a cursor would skip it). The generator
  keeps the last millisecond it used and never goes below it; when the
  sequence runs out it borrows the next millisecond. The borrowed time is
  repaid as the real clock catches up. The last millisecond is in memory
  only: after a restart, a generator must wait until the clock has passed
  the newest id stored in its shard (not modelled).
* **JSON.** 64-bit ids do not fit in a JavaScript number (2^53), so the
  HTTP API sends them as strings.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading

from photofeed.clock import Clock

EPOCH_MS = 1_704_067_200_000  # 2024-01-01T00:00:00Z
TIME_BITS = 41
SHARD_BITS = 13
SEQ_BITS = 9
MAX_SHARD = (1 << SHARD_BITS) - 1
MAX_SEQ = (1 << SEQ_BITS) - 1


def make_id(ms: int, shard: int, seq: int, epoch_ms: int = EPOCH_MS) -> int:
    """Pack the three fields (used by the generator and by tests)."""
    if not 0 <= shard <= MAX_SHARD or not 0 <= seq <= MAX_SEQ:
        raise ValueError("shard or sequence out of range")
    t = ms - epoch_ms
    if not 0 <= t < (1 << TIME_BITS):
        raise ValueError("time outside the 41-bit range of this epoch")
    return (t << (SHARD_BITS + SEQ_BITS)) | (shard << SEQ_BITS) | seq


def id_time_ms(i: int, epoch_ms: int = EPOCH_MS) -> int:
    """The millisecond an id was made (wall-clock ms)."""
    return (i >> (SHARD_BITS + SEQ_BITS)) + epoch_ms


def id_shard(i: int) -> int:
    """The logical shard an id belongs to."""
    return (i >> SEQ_BITS) & MAX_SHARD


def id_seq(i: int) -> int:
    """The per-millisecond sequence number."""
    return i & MAX_SEQ


def min_id_at(ms: int, epoch_ms: int = EPOCH_MS) -> int:
    """The smallest id that can be made at ``ms`` (a cursor for "posts after time t")."""
    return max(0, ms - epoch_ms) << (SHARD_BITS + SEQ_BITS)


class SnowflakeIds:
    """Generates ids per logical shard; thread-safe; never goes backwards."""

    def __init__(self, clock: Clock, epoch_ms: int = EPOCH_MS) -> None:
        """Bind to a clock (``FakeClock`` in tests)."""
        self.clock = clock
        self.epoch_ms = epoch_ms
        self._last: dict[int, tuple[int, int]] = {}  # shard -> (last ms used, last sequence)
        self._lock = threading.Lock()
        self.clock_backwards = 0  # times the clock was seen behind the last id
        self.borrowed_ms = 0  # ms taken ahead of the clock (sequence exhausted or clock behind)

    def next_id(self, shard: int) -> int:
        """A new id for ``shard``; strictly greater than every id made for it before."""
        now = int(self.clock.now_ms())
        with self._lock:
            last_ms, last_seq = self._last.get(shard, (-1, MAX_SEQ))
            if now < last_ms:
                self.clock_backwards += 1
            ms = max(now, last_ms)
            if ms == last_ms:
                seq = last_seq + 1
                if seq > MAX_SEQ:  # 512 ids in this ms already: borrow the next ms
                    ms, seq = last_ms + 1, 0
                    self.borrowed_ms += 1
            else:
                seq = 0
            self._last[shard] = (ms, seq)
        return make_id(ms, shard, seq, self.epoch_ms)
