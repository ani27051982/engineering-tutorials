"""Leaderboards with sorted sets: scores, top N, ranks, neighbours, ties, time windows.

Author: Animesh Kumar Dubey

What it teaches
    A sorted set keeps unique members ordered by a float score, in a skip list plus a hash.
    Adding a score, reading a rank and reading a page of the top are all O(log n), so a
    leaderboard of millions of players answers "what is my rank?" in microseconds, where a
    SQL ``COUNT(*) WHERE score > mine`` would scan.

How to run
    python redis/leaderboards/leaderboards.py    (REDIS_URL, default redis://localhost:6379/0)

Gotchas worth remembering
    - Ranks from ZRANK / ZREVRANK are 0-based. Add 1 before showing them to people.
    - Equal scores are ordered by member name (byte order). Ascending that is A..Z, but in a
      descending board (ZRANGE ... REV) ties come out Z..A. If ties should go to whoever got
      there first, encode the time into the score (see ``tie_break_score``).
    - Scores are IEEE doubles: integers are exact only up to 2**53. A composite score must
      stay below that or the tie-breaker silently disappears.
    - redis-py: ``zrange(..., desc=True)`` sends the old ZREVRANGE; pass ``use_rev=True`` to
      send ``ZRANGE ... REV`` (Redis 6.2+). Both return the same rows.
"""

from __future__ import annotations

import os
import sys

import redis

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:leaderboards:"
MAX_EXACT = 2**53  # largest integer a double holds exactly


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def reset(r: redis.Redis) -> int:
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    return len(keys)


def add_score(r: redis.Redis, board: str, player: str, points: float) -> float:
    """ZINCRBY creates the player at 0 if needed and returns the new total."""
    return r.zincrby(board, points, player)


def top(r: redis.Redis, board: str, n: int) -> list[tuple[str, float]]:
    """The best n players: ZRANGE board 0 n-1 REV WITHSCORES."""
    if n <= 0:
        return []  # ZRANGE 0 -1 would be the whole board
    return r.zrange(board, 0, n - 1, desc=True, withscores=True, use_rev=True)


def rank_of(r: redis.Redis, board: str, player: str) -> int | None:
    """1-based position in the descending board (ZREVRANK + 1), None if not on the board."""
    rank = r.zrevrank(board, player)
    return None if rank is None else rank + 1


def competition_rank(r: redis.Redis, board: str, player: str) -> int | None:
    """Sports-style rank: tied players share a rank ("1, 2, 2, 4").

    It is 1 + the number of players with a strictly higher score: ZCOUNT board (score +inf.
    """
    score = r.zscore(board, player)
    if score is None:
        return None
    return r.zcount(board, f"({score}", "+inf") + 1


def around(r: redis.Redis, board: str, player: str, radius: int) -> list[tuple[int, str, float]]:
    """Players ranked just above and below ``player``: (rank, name, score) rows."""
    rank = r.zrevrank(board, player)
    if rank is None:
        return []
    start = max(rank - radius, 0)
    rows = r.zrange(board, start, rank + radius, desc=True, withscores=True, use_rev=True)
    return [(start + i + 1, name, score) for i, (name, score) in enumerate(rows)]


def tie_break_score(points: int, achieved_at: int, horizon: int = 10**10) -> int:
    """Pack points and time into one score so that, on equal points, EARLIER wins.

    score = points * horizon + (horizon - 1 - achieved_at); ``achieved_at`` (for example epoch
    seconds) must be below ``horizon``. The result must stay below 2**53 to be exact in a double.
    """
    if not 0 <= achieved_at < horizon:
        raise ValueError("achieved_at must be in [0, horizon)")
    score = points * horizon + (horizon - 1 - achieved_at)
    if score >= MAX_EXACT:
        raise ValueError("score too large to be stored exactly in a double")
    return score


def points_from_score(score: float, horizon: int = 10**10) -> int:
    """Undo ``tie_break_score`` for display."""
    return int(score) // horizon


def combine_boards(r: redis.Redis, dest: str, boards: list[str], aggregate: str = "SUM",
                   weights: list[float] | None = None, ttl: int | None = None) -> int:
    """ZUNIONSTORE dest: the members of all boards, scores combined by SUM, MIN or MAX.

    Used for "this week" = union of seven daily boards. ``weights`` multiply each board's
    scores first (decay older days). Returns the size of the result.
    """
    sources = dict(zip(boards, weights)) if weights else boards
    pipe = r.pipeline(transaction=True)
    pipe.zunionstore(dest, sources, aggregate=aggregate)
    if ttl:
        pipe.expire(dest, ttl)
    return pipe.execute()[0]


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    board = key("game", "alltime")
    p("== Scores with ZINCRBY ==")
    plays = [("asha", 50), ("tom", 30), ("meera", 70), ("arjun", 30), ("priya", 90),
             ("tom", 25), ("ravi", 10), ("zoe", 55), ("asha", 5)]
    for player, pts in plays:
        add_score(r, board, player, pts)
    p("ZCARD players:", r.zcard(board), "| ZSCORE tom:", r.zscore(board, "tom"))

    p("\n== Top 5 (ZRANGE 0 4 REV WITHSCORES) ==")
    for i, (player, score) in enumerate(top(r, board, 5), start=1):
        p(f"{i}. {player:6} {score:g}")

    p("\n== Ranks ==")
    p("rank of meera (ZREVRANK + 1):", rank_of(r, board, "meera"))
    p("rank of nobody:", rank_of(r, board, "nobody"))
    p("players around tom (radius 1):")
    for rank, player, score in around(r, board, "tom", 1):
        p(f"  {rank}. {player:6} {score:g}")
    p("players around priya (top of the board, radius 2):", [n for _, n, _ in around(r, board, "priya", 2)])

    p("\n== Ties ==")
    ties = key("game", "ties")
    r.zadd(ties, {"carol": 100, "alice": 100, "bob": 100, "dave": 90})
    p("ascending, equal scores A..Z:", r.zrange(ties, 0, -1))
    p("descending (REV), equal scores Z..A:", r.zrange(ties, 0, -1, desc=True, use_rev=True))
    p("ZREVRANK of alice, bob, carol:", [rank_of(r, ties, n) for n in ("alice", "bob", "carol")])
    p("competition rank of alice, bob, carol, dave:",
      [competition_rank(r, ties, n) for n in ("alice", "bob", "carol", "dave")])
    fair = key("game", "fair")
    # carol reached 100 first (t=1000), then alice (t=2000), then bob (t=3000)
    r.zadd(fair, {"carol": tie_break_score(100, 1000), "alice": tie_break_score(100, 2000),
                  "bob": tie_break_score(100, 3000), "dave": tie_break_score(90, 10)})
    p("time as tie-breaker, earliest first:",
      [(n, points_from_score(s)) for n, s in top(r, fair, 4)])

    p("\n== Time windows with ZUNIONSTORE ==")
    days = {
        "2026-12-14": {"asha": 10, "tom": 40},
        "2026-12-15": {"asha": 30, "meera": 20},
        "2026-12-16": {"tom": 5, "meera": 25, "zoe": 50},
    }
    daily = []
    for day, scores in days.items():
        k = key("game", "day", day)
        r.zadd(k, scores)
        r.expire(k, 8 * 24 * 3600)  # keep daily boards a little longer than the widest window
        daily.append(k)
    week = key("game", "week", "2026-W51")
    p("ZUNIONSTORE SUM, members:", combine_boards(r, week, daily, ttl=3600))
    p("weekly top:", [(n, int(s)) for n, s in top(r, week, 10)])
    best = key("game", "week", "best-day")
    combine_boards(r, best, daily, aggregate="MAX")
    p("AGGREGATE MAX (best single day):", [(n, int(s)) for n, s in top(r, best, 10)])
    decayed = key("game", "week", "decayed")
    combine_boards(r, decayed, daily, weights=[0.25, 0.5, 1.0])
    p("WEIGHTS 0.25 0.5 1 (recent days count more):", [(n, s) for n, s in top(r, decayed, 10)])
    p("ZINTER of the last two days (played on both, scores summed):",
      [(n, int(s)) for n, s in r.zinter(daily[1:], withscores=True)])
    r.zrem(board, "ravi")
    p("ZREM ravi, ZCARD now:", r.zcard(board), "| page 2 (ranks 4-6):", [n for n, _ in r.zrange(board, 3, 5, desc=True, withscores=True, use_rev=True)])


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)


if __name__ == "__main__":
    main()
