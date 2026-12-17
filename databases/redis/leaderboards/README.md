# Leaderboards with sorted sets: top N, ranks, neighbours, ties, time windows

Author: Animesh Kumar Dubey

A sorted set stores unique members, each with a floating-point score, kept in order by a skip
list next to a hash table. Adding points (`ZINCRBY`), reading a rank (`ZREVRANK`) and reading
a page of the board (`ZRANGE ... REV`) are all O(log n), which is why a sorted set answers
"what is my rank among ten million players?" in microseconds. The same structure serves any
ranking: most viewed articles, slowest endpoints, jobs ordered by run time.

| Script | [`leaderboards.py`](leaderboards.py) (Python, redis-py) |
|---|---|
| Keys used | `t:leaderboards:*` only |
| Tests | `tests/unit/test_redis_leaderboards.py` (composite score maths), `tests/integration/test_redis_leaderboards_integration.py`, golden output `tests/regression/golden/redis-leaderboards.txt` |

## How it works

| Question | Command | Note |
|---|---|---|
| Add points | `ZINCRBY board 25 tom` | creates the member at 0 first; returns the new total |
| Top 5 | `ZRANGE board 0 4 REV WITHSCORES` | old spelling: `ZREVRANGE board 0 4 WITHSCORES` |
| My rank | `ZREVRANK board meera` | 0-based: show `+ 1` |
| Around me | `ZREVRANK`, then `ZRANGE board rank-r rank+r REV` | clamp the start at 0 |
| Page 2 | `ZRANGE board 3 5 REV` | ranks 4 to 6 |
| Sports rank with ties | `ZCOUNT board (score +inf` + 1 | "1, 1, 1, 4" |
| Weekly board | `ZUNIONSTORE week 7 day1 ... day7 AGGREGATE SUM` | `MAX` for best day, `WEIGHTS` to decay |
| Played every day | `ZINTER 2 day1 day2 WITHSCORES` | Redis 6.2+ (`ZINTERSTORE` to keep it) |

**Ties.** Members with equal scores are ordered by member name in byte order. Ascending that is
A to Z, so in a descending board (`REV`) tied players come out **Z to A**: in the demo carol,
bob and alice all have 100 and `ZREVRANK` gives carol rank 1. Two fixes:

- Show a **competition rank** (players with equal scores share it): 1 + the number of players
  with a strictly higher score, `ZCOUNT board (100 +inf`.
- Make the score unique with a **tie-breaker**: `points * 10^10 + (10^10 - 1 - achieved_at)`
  puts the earlier achiever first among equal points. A double stores integers exactly only
  up to 2^53 (about 9.007 * 10^15), so with a 10^10 time range the points must stay below
  about 900 000. `tie_break_score` refuses anything larger instead of silently rounding.

**Time windows.** Keep one board per day with a TTL a bit longer than the widest window
(eight days for a weekly board), and build the week on demand with `ZUNIONSTORE`. The result
is a normal sorted set: cache it with a short TTL.

## Syntax side by side

| | Redis | SQL (PostgreSQL, MySQL, Oracle, SQL Server) | MongoDB |
|---|---|---|---|
| Top N | `ZRANGE b 0 N-1 REV` | `ORDER BY score DESC` with `LIMIT` / `FETCH FIRST` / `TOP` | `sort({score: -1}).limit(N)` |
| My rank | `ZREVRANK` O(log n) | `RANK() OVER (ORDER BY score DESC)` or `COUNT(*) WHERE score > mine` (scans or walks an index) | `$setWindowFields` with `$rank`, or a count |
| Ties | lexicographic by member | `RANK` / `DENSE_RANK` / `ROW_NUMBER` choose ([`../../sql/ranking`](../../sql/ranking)) | `$rank` / `$denseRank` |
| Weekly totals | `ZUNIONSTORE ... AGGREGATE SUM` | `SUM` with `GROUP BY player` over a date range | `$group` |

SQL is the source of truth for scores; Redis is how you answer rank questions fast for
millions of players.

## Run it

```bash
python3 redis/leaderboards/leaderboards.py
DBS=redis python3 -m pytest -q tests -k redis_leaderboards
```

## When to use it

- Real-time rankings and "around me" views that a database would compute with a scan.
- Any top-K by a number: scores, view counts, latencies, prices.
- Not for complex multi-column ordering (sort by points, then wins, then name): pack the
  columns into one score, or keep that ranking in SQL.

## Common mistakes

- Showing `ZREVRANK` directly: it is 0-based.
- Using plain `ZRANGE board 0 9` for a top 10: that is the bottom 10.
- Expecting ties to be ordered by who got there first: they are ordered by member name, Z to
  A in a descending board.
- In redis-py, assuming `zrange(..., desc=True)` sends `ZRANGE ... REV`: it sends `ZREVRANGE`
  unless `use_rev=True`. Same rows, but worth knowing when reading the server's slow log.
- Building composite scores that exceed 2^53 and silently lose the tie-breaker.
- One huge never-expiring board per day: give daily boards a TTL.
