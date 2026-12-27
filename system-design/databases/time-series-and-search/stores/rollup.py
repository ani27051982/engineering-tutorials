"""Downsampling: 1 minute and 1 hour rollups, retention tiers, and which tier answers a query.

Raw samples at a 10 s interval are 8,640 samples a day per series. Nobody
plots a year of them at that resolution, and keeping them costs storage. So
long-term stores (Thanos, Mimir, InfluxDB, TimescaleDB continuous aggregates,
Graphite) **downsample**: per series and per window they keep a few
aggregates instead of every sample, and keep each resolution for its own
retention period:

==========  ===============  ==========================================
tier        resolution       kept for (this lesson's defaults)
==========  ===============  ==========================================
raw         every sample     15 days
1m          one row/minute   90 days
1h          one row/hour     2 years
==========  ===============  ==========================================

Each rollup row holds ``count``, ``sum``, ``min``, ``max``, ``last`` and
``counter``: the value of the series as a counter with resets removed (the
running total), so ``rate()`` and ``increase()`` over rollups stay correct
across counter resets, as in Thanos' downsampling. ``avg`` is ``sum / count``.

What does **not** roll up is a percentile: the 99th percentile of an hour is
not any function of the 60 minutes' rows. :func:`Rollups.query` refuses
``quantile_over_time`` on a rollup tier instead of returning a wrong number
(keep histograms or sketches if you need percentiles over long ranges).

Rollups are fed only with samples of **closed** windows: :class:`stores.tsdb.TSDB`
calls :meth:`Rollups.add` when it cuts a block, which happens after the
out-of-order window has passed. Rolling up the head as samples arrive would
miss late samples (see the regression test about early rollups).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from stores.tsdb import Labels, Matcher, QueryLimitError

MINUTE_MS = 60_000
HOUR_MS = 3_600_000
DAY_MS = 24 * HOUR_MS

#: Default tiers: (name, resolution in ms or 0 for raw, retention in ms).
DEFAULT_TIERS = (("raw", 0, 15 * DAY_MS), ("1m", MINUTE_MS, 90 * DAY_MS), ("1h", HOUR_MS, 730 * DAY_MS))

#: A rollup row: count, sum, min, max, last, counter (reset-adjusted running total).
ROW_FIELDS = ("count", "sum", "min", "max", "last", "counter")
#: Modelled bytes per stored row (six 8-byte values plus an 8-byte timestamp, before compression).
ROW_BYTES = 56


class Rollups:
    """Per-series rollup rows at several resolutions, with their own retention."""

    def __init__(self, resolutions: tuple[int, ...] = (MINUTE_MS, HOUR_MS)) -> None:
        """``resolutions`` in milliseconds."""
        self.resolutions = resolutions
        self.rows: dict[int, dict[Labels, dict[int, list[float]]]] = {r: {} for r in resolutions}
        self._counter_state: dict[Labels, tuple[float, float]] = {}  # labels -> (last raw value, offset)

    def add(self, labels: Labels, samples: list[tuple[int, float]]) -> None:
        """Fold samples (in time order, of closed windows only) into every resolution."""
        last_raw, offset = self._counter_state.get(labels, (None, 0.0))
        adjusted = []
        for t, v in samples:
            if last_raw is not None and v < last_raw:
                offset += last_raw  # a counter reset: the total continues from the old value
            last_raw = v
            adjusted.append((t, v, v + offset))
        self._counter_state[labels] = (last_raw, offset)
        for res in self.resolutions:
            series = self.rows[res].setdefault(labels, {})
            for t, v, c in adjusted:
                w = (t // res) * res
                row = series.get(w)
                if row is None:
                    series[w] = [1, v, v, v, v, c]
                else:
                    row[0] += 1
                    row[1] += v
                    if v < row[2]:
                        row[2] = v
                    if v > row[3]:
                        row[3] = v
                    row[4] = v
                    row[5] = c

    def drop_before(self, resolution: int, t: int) -> int:
        """Retention for one tier: drop rows of windows that start before ``t``."""
        dropped = 0
        for labels, series in list(self.rows[resolution].items()):
            old = [w for w in series if w < t]
            for w in old:
                del series[w]
            dropped += len(old)
            if not series:  # the last row is gone: forget the series too, or churn fills the memory
                del self.rows[resolution][labels]
                if not any(labels in rows for rows in self.rows.values()):
                    self._counter_state.pop(labels, None)
        return dropped

    def row_count(self, resolution: int) -> int:
        return sum(len(s) for s in self.rows[resolution].values())

    def select(self, resolution: int, matchers: list[Matcher], start: int, end: int,
               max_series: int | None = None, max_rows: int | None = None):
        """Rows of every matching series with window start in ``[start, end]``.

        The limits are the ones of a raw query: series are counted before any row is read, a row counts as
        one sample, and :class:`~stores.tsdb.QueryLimitError` says which limit was passed.
        """
        matched = []
        for labels in sorted(self.rows[resolution]):
            d = dict(labels)
            if all(m.matches(d.get(m.name)) for m in matchers):
                matched.append(labels)
        if max_series is not None and len(matched) > max_series:
            raise QueryLimitError(f"query selects {len(matched):,} series, limit {max_series:,}")
        out, read = [], 0
        for labels in matched:
            rows = [(w, r) for w, r in sorted(self.rows[resolution][labels].items()) if start <= w <= end]
            read += len(rows)
            if max_rows is not None and read > max_rows:
                raise QueryLimitError(f"query reads more than {max_rows:,} rollup rows")
            if rows:
                out.append((labels, rows))
        return out


def choose_tier(now: int, start: int, step: int, tiers=DEFAULT_TIERS, max_resolution: int | None = None) -> str | None:
    """Pick the tier that answers a query starting at ``start`` with resolution ``step``.

    Among the tiers that still hold ``start`` (their retention covers its age),
    take the coarsest whose resolution is not coarser than the step: a 1 h step
    over last week reads the 1h tier (60 times fewer rows than 1m), a 15 s step
    over the last hour reads raw samples. If the raw data is gone and the step
    is finer than every rollup, the finest rollup that still holds the data
    answers (the step cannot be honoured). ``None`` when no tier holds it.

    ``max_resolution`` is the coarsest resolution the query's own window can use
    (:func:`stores.tsquery.max_resolution`): ``rate(m[5m])`` has no two points
    inside five minutes of 1h rows, so it would come back empty from that tier.
    """
    age = now - start
    holding = [(res, name) for name, res, retention in tiers if age <= retention]
    if not holding:
        return None
    coarsest = step if max_resolution is None else min(step, max_resolution)
    fine_enough = [x for x in holding if x[0] <= coarsest]
    return max(fine_enough)[1] if fine_enough else min(holding)[1]
