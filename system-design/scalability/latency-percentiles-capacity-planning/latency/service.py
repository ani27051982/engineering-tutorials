"""The latency service: ingest latency samples, answer percentile and SLO queries, plan capacity.

What ``make run`` serves (see :mod:`latency.http_api`). Each *series* (an
endpoint, a dependency, a load-test configuration) has one windowed
log-linear histogram per reporting *host*. The design choices this lesson
is about, in code:

* **Merge, never average.** A query merges the hosts' histograms bucket by
  bucket and reads the percentile from the merged one. The average of the
  hosts' p99s is also returned when asked (``per_host``), labelled as the
  wrong answer, so the difference can be seen.
* **Aligned event-time windows.** Samples go into the 10 s slot of their
  own timestamp, counted from time 0 of the shared clock, so every host's
  slots line up and merge. Samples older than the 10 minute ring count only
  in the cumulative histogram (``late``); timestamps more than 5 s in the
  future are refused (a host with a wrong clock).
* **Read-your-writes.** An ingest is applied before it is acknowledged, so a
  query after a 200 sees the batch (the consistency model of one service;
  a scrape-based pipeline is only eventually consistent, see the README).
* **Idempotent batches.** A ``batch_id`` is remembered for 10 minutes: a
  retried batch is acknowledged again but counted once; the same id with
  different samples is a conflict.
* **Coordinated-omission correction on ingest.** A batch may carry
  ``expected_interval_ms`` (the generator's intended spacing): each sample
  then also records the samples a stalled closed-loop generator never sent.
* **Sharding.** Series are spread over shards by :class:`ShardMap` (stable
  hash plus overrides); each shard has its own lock. ``rebalance`` moves the
  busiest series off the hottest shard.
* **Bounded cardinality.** At most ``max_series`` series and
  ``max_hosts_per_series`` hosts per series, so ``/metrics`` cannot explode.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import json
import logging
import math
import re
import threading
from dataclasses import asdict, dataclass, field

from latency.capacity import Forecast, plan
from latency.clock import Clock
from latency.histogram import LogLinearHistogram, WindowedHistogram, ms_to_us, quantile_name
from latency.metrics import Registry, log_event
from latency.partitioning import ShardMap, plan_rebalance
from latency.queueing import mmc, mmc_response_quantile, mmc_wait_quantile
from latency.sketches import PROMETHEUS_DEFAULT_BUCKETS_S

LOGGER = logging.getLogger("latency.service")

NAME = re.compile(r"^[A-Za-z0-9._:-]{1,64}$")


@dataclass
class Config:
    """Limits and layout of the service."""

    shards: int = 8
    interval_ms: int = 10_000
    slots: int = 60  # 10 minutes of 10 s slots
    significant_digits: int = 2
    highest_ms: float = 3_600_000.0
    max_samples_per_batch: int = 10_000
    max_series: int = 1_000
    max_hosts_per_series: int = 256
    max_future_skew_ms: float = 5_000.0
    dedupe_ttl_ms: float = 600_000.0
    stale_host_ms: float = 30_000.0
    shard_capacity_samples_per_s: float = 50_000.0  # what one shard is sized for (for rebalancing)
    rate_window_ms: float = 60_000.0


@dataclass
class IngestResult:
    """What an ingest did (``status`` maps to an HTTP status in the API)."""

    status: str  # ok, duplicate, conflict, invalid, too_large, future, series_limit, host_limit
    series: str = ""
    host: str = ""
    batch_id: str | None = None
    shard: int | None = None
    accepted: int = 0
    late: int = 0
    clamped: int = 0
    corrected_added: int = 0
    message: str = ""

    def view(self) -> dict:
        """JSON-ready dict."""
        return asdict(self)


@dataclass
class _HostSeries:
    hist: WindowedHistogram
    last_seen_ms: float = 0.0


@dataclass
class _Series:
    hosts: dict[str, _HostSeries] = field(default_factory=dict)
    counts: dict[int, int] = field(default_factory=dict)  # samples per rate slot (for rebalancing)


class _Shard:
    def __init__(self, index: int) -> None:
        self.index = index
        self.lock = threading.Lock()
        self.series: dict[str, _Series] = {}
        self.batches: dict[tuple[str, str, str], tuple[str, float, IngestResult]] = {}  # -> (fingerprint, expiry, result)


def _fingerprint(latencies_ms: list[float], timestamp_ms: float | None, expected_interval_ms: float | None) -> str:
    raw = json.dumps([latencies_ms, timestamp_ms, expected_interval_ms], separators=(",", ":"))
    return hashlib.blake2b(raw.encode(), digest_size=16).hexdigest()


class LatencyService:
    """Thread-safe store of windowed latency histograms with percentile, SLO and planning queries."""

    def __init__(self, clock: Clock, config: Config | None = None) -> None:
        """Create an empty service on ``clock``."""
        self.clock = clock
        self.config = config or Config()
        c = self.config
        self.shard_map = ShardMap(c.shards)
        self.shards = [_Shard(i) for i in range(c.shards)]
        self._series_count = 0
        self._count_lock = threading.Lock()
        self.highest_us = ms_to_us(c.highest_ms)
        self.registry = Registry()
        r = self.registry
        self.m_requests = r.counter("http_requests_total", "HTTP requests by method, route and status",
                                    ("method", "route", "status"))
        self.m_http_latency = r.histogram("http_request_duration_seconds", "Server time per HTTP request")
        self.m_samples = r.counter("latency_samples_total",
                                   "Latency samples by result (accepted, late, clamped, corrected_added, "
                                   "duplicate, rejected)", ("result",))
        self.m_batches = r.counter("latency_batches_total", "Ingest batches by result", ("result",))
        self.m_moves = r.counter("latency_series_moves_total", "Series moved between shards by rebalancing")
        self.m_shard_rate = r.gauge("latency_shard_samples_per_second",
                                    "Samples per second ingested by each shard over the last minute", ("shard",))
        r.gauge("latency_series", "Series held", fn=lambda: self._series_count)
        r.gauge("latency_histogram_memory_bytes", "Memory of all histogram counters held", fn=self._memory)
        r.histogram_family("ingested_latency_seconds",
                           "Ingested latency per series, all hosts merged, since start (Prometheus buckets; a "
                           "bucket counts samples certainly at or below le)", ("series",), self._expose_series)

    # ------------------------------------------------------------------ helpers
    def _shard_of(self, series: str) -> _Shard:
        return self.shards[self.shard_map.owner(series)]

    def _new_windowed(self) -> WindowedHistogram:
        c = self.config
        return WindowedHistogram(c.interval_ms, c.slots, c.significant_digits, self.highest_us)

    def _memory(self) -> int:
        total = 0
        for sh in self.shards:
            with sh.lock:
                total += sum(h.hist.memory_bytes for s in sh.series.values() for h in s.hosts.values())
        return total

    def _reject(self, status: str, series: str, host: str, batch_id, n: int, message: str) -> IngestResult:
        self.m_batches.inc(result=status)
        self.m_samples.inc(n, result="rejected")
        return IngestResult(status, series, host, batch_id, message=message)

    # ------------------------------------------------------------------ ingest
    def ingest(self, series: str, host: str, latencies_ms: list[float], batch_id: str | None = None,
               timestamp_ms: float | None = None, expected_interval_ms: float | None = None,
               request_id: str | None = None) -> IngestResult:
        """Record a batch of latencies (ms) from one host at one event time (default: now)."""
        c = self.config
        n = len(latencies_ms) if isinstance(latencies_ms, list) else 0
        if not isinstance(series, str) or not NAME.match(series) or not isinstance(host, str) or not NAME.match(host):
            return self._reject("invalid", str(series), str(host), batch_id, n,
                                "series and host: 1 to 64 of letters, digits and . _ : -")
        if batch_id is not None and (not isinstance(batch_id, str) or not NAME.match(batch_id)):
            return self._reject("invalid", series, host, None, n, "batch_id: 1 to 64 of letters, digits and . _ : -")
        if not isinstance(latencies_ms, list) or not latencies_ms:
            return self._reject("invalid", series, host, batch_id, n, "latencies_ms must be a non-empty list")
        if n > c.max_samples_per_batch:
            return self._reject("too_large", series, host, batch_id, n,
                                f"at most {c.max_samples_per_batch} samples per batch")
        values = []
        for v in latencies_ms:
            if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v) or v < 0:
                return self._reject("invalid", series, host, batch_id, n,
                                    "every latency must be a finite number >= 0 (ms)")
            values.append(ms_to_us(v))
        if expected_interval_ms is not None and (isinstance(expected_interval_ms, bool) or
                                                 not isinstance(expected_interval_ms, (int, float)) or
                                                 not math.isfinite(expected_interval_ms) or
                                                 expected_interval_ms <= 0):
            return self._reject("invalid", series, host, batch_id, n, "expected_interval_ms must be > 0")
        now = self.clock.now_ms()
        if timestamp_ms is not None and (isinstance(timestamp_ms, bool) or not isinstance(timestamp_ms, (int, float))
                                         or not math.isfinite(timestamp_ms)):
            return self._reject("invalid", series, host, batch_id, n, "timestamp_ms must be a number")
        t = now if timestamp_ms is None else float(timestamp_ms)
        if t > now + c.max_future_skew_ms:
            return self._reject("future", series, host, batch_id, n,
                                f"timestamp {t - now:.0f} ms in the future (limit {c.max_future_skew_ms:.0f} ms): "
                                "check the host's clock")
        fp = _fingerprint(latencies_ms, timestamp_ms, expected_interval_ms) if batch_id else ""
        shard = self._shard_of(series)
        with shard.lock:
            if shard is not self._shard_of(series):  # moved while we waited for the lock
                return self.ingest(series, host, latencies_ms, batch_id, timestamp_ms, expected_interval_ms,
                                   request_id)
            if batch_id:
                key = (series, host, batch_id)
                seen = shard.batches.get(key)
                if seen is not None and seen[1] > now:
                    if seen[0] != fp:
                        log_event(LOGGER, "batch_conflict", request_id, series=series, host=host, batch_id=batch_id)
                        self.m_batches.inc(result="conflict")
                        return IngestResult("conflict", series, host, batch_id, shard.index,
                                            message="batch_id reused with different samples")
                    self.m_batches.inc(result="duplicate")
                    self.m_samples.inc(n, result="duplicate")
                    log_event(LOGGER, "batch_duplicate", request_id, series=series, host=host, batch_id=batch_id)
                    first = seen[2]
                    return IngestResult("duplicate", series, host, batch_id, shard.index, first.accepted, first.late,
                                        first.clamped, first.corrected_added, "already counted")
            s = shard.series.get(series)
            if s is None:
                with self._count_lock:
                    if self._series_count >= c.max_series:
                        self.m_batches.inc(result="series_limit")
                        self.m_samples.inc(n, result="rejected")
                        return IngestResult("series_limit", series, host, batch_id, shard.index,
                                            message=f"at most {c.max_series} series")
                    self._series_count += 1
                s = shard.series[series] = _Series()
            hs = s.hosts.get(host)
            if hs is None:
                if len(s.hosts) >= c.max_hosts_per_series:
                    self.m_batches.inc(result="host_limit")
                    self.m_samples.inc(n, result="rejected")
                    return IngestResult("host_limit", series, host, batch_id, shard.index,
                                        message=f"at most {c.max_hosts_per_series} hosts per series")
                hs = s.hosts[host] = _HostSeries(self._new_windowed())
            result = IngestResult("ok", series, host, batch_id, shard.index)
            interval_us = ms_to_us(expected_interval_ms) if expected_interval_ms else 0
            for v in values:
                outcome = hs.hist.record(v, t, now)
                if outcome == "late":
                    result.late += 1
                else:
                    result.accepted += 1
                    if outcome == "clamped":
                        result.clamped += 1
                if interval_us:
                    missing = min(v, self.highest_us) - interval_us
                    while missing >= interval_us:
                        hs.hist.record(missing, t, now)
                        result.corrected_added += 1
                        missing -= interval_us
            hs.last_seen_ms = max(hs.last_seen_ms, now)
            slot = int(now // c.interval_ms)
            s.counts[slot] = s.counts.get(slot, 0) + n
            for old in [k for k in s.counts if k < slot - int(c.rate_window_ms // c.interval_ms)]:
                del s.counts[old]
            if batch_id:
                shard.batches[(series, host, batch_id)] = (fp, now + c.dedupe_ttl_ms, result)
                if len(shard.batches) > 50_000:
                    for k in [k for k, v in shard.batches.items() if v[1] <= now]:
                        del shard.batches[k]
        self.m_batches.inc(result="ok")
        self.m_samples.inc(result.accepted - result.clamped, result="accepted")
        if result.clamped:
            self.m_samples.inc(result.clamped, result="clamped")
        if result.late:
            self.m_samples.inc(result.late, result="late")
        if result.corrected_added:
            self.m_samples.inc(result.corrected_added, result="corrected_added")
        if result.late or result.clamped:
            log_event(LOGGER, "ingest_adjusted", request_id, series=series, host=host, late=result.late,
                      clamped=result.clamped)
        return result

    # ------------------------------------------------------------------ queries
    def _host_histograms(self, series: str, window_ms: float | None,
                         hosts: list[str] | None) -> tuple[dict[str, LogLinearHistogram], list[str], int] | None:
        now = self.clock.now_ms()
        shard = self._shard_of(series)
        with shard.lock:
            s = shard.series.get(series)
            if s is None:
                return None
            out, stale = {}, []
            for name, hs in sorted(s.hosts.items()):
                if hosts and name not in hosts:
                    continue
                out[name] = hs.hist.window(now, window_ms) if window_ms else hs.hist.cumulative.copy()
                if now - hs.last_seen_ms > self.config.stale_host_ms:
                    stale.append(name)
            return out, stale, shard.index

    def query(self, series: str, quantiles: tuple[float, ...] = (0.5, 0.95, 0.99, 0.999),
              window_ms: float | None = None, hosts: list[str] | None = None, per_host: bool = False) -> dict | None:
        """Percentiles of one series, all (or the given) hosts merged. ``None`` if the series is unknown.

        ``window_ms=None`` means since start (cumulative); otherwise the
        aligned slots that end inside the last ``window_ms``.
        """
        got = self._host_histograms(series, window_ms, hosts)
        if got is None:
            return None
        per, stale, shard = got
        merged = LogLinearHistogram(self.config.significant_digits, self.highest_us)
        for h in per.values():
            merged.merge(h)
        out = {
            "series": series,
            "shard": shard,
            "window_s": None if window_ms is None else window_ms / 1000,
            "hosts": sorted(per),
            "stale_hosts": stale,
            "count": merged.total,
            "min_ms": (merged.min or 0) / 1000,
            "max_ms": merged.max / 1000,
            "mean_ms": round(merged.mean() / 1000, 6),
            "percentiles_ms": {k: round(v / 1000, 6) for k, v in merged.percentiles(quantiles).items()},
            "relative_error": merged.relative_error,
            "method": "merged histogram",
        }
        if per_host:
            host_view = {}
            for name, h in per.items():
                host_view[name] = {"count": h.total,
                                   "percentiles_ms": {k: round(v / 1000, 6)
                                                      for k, v in h.percentiles(quantiles).items()}}
            out["per_host"] = host_view
            live = [v for v in host_view.values() if v["count"]]
            out["average_of_host_percentiles_ms"] = {
                quantile_name(q): round(sum(v["percentiles_ms"][quantile_name(q)] for v in live) / len(live), 6)
                if live else 0.0 for q in quantiles}
            out["average_warning"] = ("an average of per-host percentiles is not a percentile of anything; "
                                      "use percentiles_ms (merged histogram)")
        return out

    def slo(self, series: str, threshold_ms: float, objective: float, window_ms: float | None = None) -> dict | None:
        """Latency SLI from the histogram: share of samples at or below ``threshold_ms``, and the burn rate."""
        got = self._host_histograms(series, window_ms, None)
        if got is None:
            return None
        merged = LogLinearHistogram(self.config.significant_digits, self.highest_us)
        for h in got[0].values():
            merged.merge(h)
        good = merged.count_le(ms_to_us(threshold_ms))
        total = merged.total
        bad_ratio = (total - good) / total if total else 0.0
        return {"series": series, "threshold_ms": threshold_ms, "objective": objective,
                "window_s": None if window_ms is None else window_ms / 1000, "good": good, "total": total,
                "good_ratio": good / total if total else 1.0, "burn_rate": bad_ratio / (1 - objective),
                "meets_objective": (good / total if total else 1.0) >= objective}

    def series_view(self) -> list[dict]:
        """Every series with its shard, hosts and total count."""
        out = []
        for sh in self.shards:
            with sh.lock:
                for name, s in sh.series.items():
                    out.append({"series": name, "shard": sh.index, "hosts": len(s.hosts),
                                "count": sum(h.hist.cumulative.total for h in s.hosts.values())})
        return sorted(out, key=lambda r: r["series"])

    # ------------------------------------------------------------------ sharding
    def _series_rates(self) -> dict[str, float]:
        now = self.clock.now_ms()
        c = self.config
        first = int(now // c.interval_ms) - int(c.rate_window_ms // c.interval_ms) + 1
        rates = {}
        for sh in self.shards:
            with sh.lock:
                for name, s in sh.series.items():
                    rates[name] = sum(v for k, v in s.counts.items() if k >= first) / (c.rate_window_ms / 1000)
        return rates

    def shard_view(self) -> list[dict]:
        """Per shard: series held, samples per second over the last minute, and utilisation."""
        rates = self._series_rates()
        out = []
        for sh in self.shards:
            with sh.lock:
                names = list(sh.series)
            rate = sum(rates.get(n, 0.0) for n in names)
            out.append({"shard": sh.index, "series": len(names), "samples_per_s": rate,
                        "utilisation": rate / self.config.shard_capacity_samples_per_s})
        return out

    def move_series(self, series: str, to: int, request_id: str | None = None) -> bool:
        """Move one series (all hosts, windows and batch ids) to shard ``to``. False if unknown."""
        src = self._shard_of(series)
        dst = self.shards[to]
        if src is dst:
            return True
        first, second = sorted((src, dst), key=lambda s: s.index)
        with first.lock, second.lock:
            if self._shard_of(series) is not src:
                return False
            s = src.series.pop(series, None)
            if s is None:
                return False
            dst.series[series] = s
            for key in [k for k in src.batches if k[0] == series]:
                dst.batches[key] = src.batches.pop(key)
            self.shard_map.move(series, to)
        self.m_moves.inc()
        log_event(LOGGER, "series_moved", request_id, series=series, from_shard=src.index, to_shard=to)
        return True

    def rebalance(self, target: float = 0.7, request_id: str | None = None) -> dict:
        """Plan moves from the per-series ingest rates of the last minute, then apply them."""
        rates = self._series_rates()
        planned = plan_rebalance(rates, self.shard_map.owner, self.config.shards,
                                 self.config.shard_capacity_samples_per_s, target)
        applied = [m for m in planned["moves"] if self.move_series(m["key"], m["to"], request_id)]
        planned.pop("placement")
        planned["applied"] = len(applied)
        return planned

    # ------------------------------------------------------------------ planning
    @staticmethod
    def plan_capacity(params: dict) -> dict:
        """:func:`latency.capacity.plan` from a JSON object of :class:`Forecast` fields."""
        allowed = set(Forecast.__dataclass_fields__)
        unknown = sorted(set(params) - allowed)
        if unknown:
            raise ValueError(f"unknown fields: {unknown}")
        return plan(Forecast(**params))

    @staticmethod
    def queueing(arrival_per_s: float, service_ms: float, servers: int) -> dict:
        """M/M/c prediction for one instance: utilisation, chance to wait, mean and p99 times (ms)."""
        if arrival_per_s < 0 or service_ms <= 0 or servers < 1:
            raise ValueError("need arrival_per_s >= 0, service_ms > 0, servers >= 1")
        mu = 1000 / service_ms
        m = mmc(arrival_per_s, mu, servers)
        out = {"arrival_per_s": arrival_per_s, "service_ms": service_ms, "servers": servers,
               "utilisation": m["rho"], "stable": m["stable"]}
        if m["stable"]:
            out.update({"p_wait": m["p_wait"], "mean_wait_ms": m["mean_wait"] * 1000,
                        "mean_response_ms": m["mean_response"] * 1000,
                        "p99_wait_ms": mmc_wait_quantile(arrival_per_s, mu, servers, 0.99) * 1000,
                        "p99_response_ms": mmc_response_quantile(arrival_per_s, mu, servers, 0.99) * 1000,
                        "mean_in_system": m["mean_in_system"]})
        return out

    # ------------------------------------------------------------------ metrics
    def _expose_series(self):
        rows = []
        for sh in self.shards:
            with sh.lock:
                items = [(n, [h.hist.cumulative.copy() for h in s.hosts.values()]) for n, s in sh.series.items()]
            for name, hists in items:
                merged = LogLinearHistogram(self.config.significant_digits, self.highest_us)
                for h in hists:
                    merged.merge(h)
                buckets = [(le, merged.count_le(le * 1_000_000)) for le in PROMETHEUS_DEFAULT_BUCKETS_S]
                rows.append(({"series": name}, buckets, merged.sum / 1_000_000, merged.total))
        return sorted(rows, key=lambda r: r[0]["series"])

    def refresh_metrics(self) -> None:
        """Update the gauges that are set rather than read by callback."""
        for row in self.shard_view():
            self.m_shard_rate.set(row["samples_per_s"], shard=str(row["shard"]))
