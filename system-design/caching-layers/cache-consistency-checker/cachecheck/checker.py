"""The checker: follow the writes, ask every replica what a client would see, report by age.

It works on *samples*. One sample is one write on one replica. The first look
at a sample comes a few seconds after the write. An answer that is not older
than the write closes the sample. Any other answer makes it a suspect, which is
looked at again and again, on the same replica, and is only reported when it is
still wrong at a reporting age (1, 5 and 10 minutes by default). Most suspects
are only late and clear before the first age.

Two rules keep the report honest:

* Only a look inside the short grace time after an age can decide that age. If
  the checker was too slow, or the replica did not answer, that sample is
  ``unknown`` at that age, not ``consistent``.
* The checker measures its own delay with the heartbeats on the stream. While
  it is behind, its state is ``unknown``, whatever its counters say.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import math
import threading
from collections import Counter, OrderedDict
from collections.abc import Iterator
from dataclasses import dataclass, field
from typing import Any

from cachecheck.model import Answer, Event, Row, StreamGap, SystemClient, Unreachable, stable_hash
from cachecheck.tracing import CAUSES, diagnose

MINUTE = 60_000

#: What can happen to a sample at one reporting age.
RESULTS = ("consistent", "wrong", "unknown", "superseded")


@dataclass(frozen=True)
class CheckerConfig:
    """Every knob of the checker. The defaults are the ones the README explains."""

    report_ages_ms: tuple[float, ...] = (1 * MINUTE, 5 * MINUTE, 10 * MINUTE)
    first_look_ms: float = 5_000  # longer than the slowest fill, or a stale fill lands after the look
    recheck_ms: float = 5_000  # the next look at a suspect; doubles every time
    grace: float = 0.1  # a look up to 10% after an age still decides that age
    sample_rate: float = 1.0  # share of keys checked
    sample_seed: int = 0
    events_per_tick: int = 10_000  # how much one tick can read from the stream
    looks_per_tick: int = 10_000  # how many cache reads one tick can send
    max_delay_ms: float = 30_000  # further behind than this, the state is unknown
    max_unknown_share: float = 0.01  # more unknown samples than this, and an age has no figure
    objective: float = 0.9999  # share of samples that must be right at the alert age
    alert_age_ms: float = 5 * MINUTE
    window_ms: float = 15 * MINUTE  # the report covers what was decided in this time
    shed_overdue: bool = False  # close samples that missed their first age unseen, to catch up fast
    breaker_ms: float = 1_000  # leave a silent replica alone for this long
    ask_database: str = "at_age"  # or "on_suspect", or "always" (the expensive ways)
    compare: str = "value"  # or "version", which cannot see a wrong value under the right version
    max_findings: int = 1_000

    def __post_init__(self) -> None:
        """Refuse ages whose grace times overlap: one look could then decide two of them."""
        ages = self.report_ages_ms
        if not ages or any(a * (1 + self.grace) >= b for a, b in zip(ages, ages[1:])):
            raise ValueError("report ages must grow, and by more than the grace")
        if self.alert_age_ms not in ages or self.first_look_ms > ages[0]:
            raise ValueError("the alert age must be a report age, and the first look must come before the first age")


@dataclass(slots=True)
class Sample:
    """One write on one replica, until it is closed."""

    event: Event
    replica: str
    next_age: int = 0  # index of the first reporting age not decided yet
    first_suspect_ms: float | None = None


@dataclass
class Finding:
    """A sample that was still wrong at a reporting age."""

    key: str
    replica: str
    offset: int
    expected_version: int
    seen: str  # "version 3", "another value at version 4" or "not found"
    kind: str  # "late": the replica has not processed the event; "lost": it has, and is still wrong
    commit_ms: float
    first_suspect_ms: float
    reported_ms: float
    cause: str
    wrong_at_ms: list[float] = field(default_factory=list)  # the ages it was wrong at
    cleared_ms: float | None = None

    def view(self) -> dict[str, Any]:
        """The finding as JSON, with the sentence for its cause."""
        return {**self.__dict__, "wrong_at_ms": list(self.wrong_at_ms), "cause_text": CAUSES[self.cause]}


def nines(samples: int, wrong: int) -> tuple[float, str] | None:
    """The share of right samples as a number of nines, and whether it is ``measured`` or ``at least``.

    With no wrong sample the honest statement is a limit. By the rule of three,
    0 out of ``n`` means at most ``3 / n`` wrong with 95% confidence, so 3,000
    clean samples show three nines, not ten. Rounded down to two decimals.
    """
    if samples == 0:
        return None
    share = wrong / samples if wrong else min(1.0, 3 / samples)
    # The tiny addition undoes float noise: exactly 1 in 1,000 is 3.0 nines, not 2.99.
    return math.floor(-math.log10(share) * 100 + 1e-9) / 100, "measured" if wrong else "at least"


def judge(event: Event, answer: Answer, compare: str = "value") -> str:
    """Compare one answer with one event: ``ok``, ``older``, ``mismatch`` or ``not_found``.

    A miss is ok, because the client will load the row. A newer version is ok
    too: the write that made it has its own samples.
    """
    if answer.state == "miss":
        return "ok"
    if answer.state == "not_found":
        return "ok" if event.digest is None else "not_found"
    if answer.version != event.version:
        return "older" if answer.version < event.version else "ok"
    return "ok" if compare == "version" or answer.digest == event.digest else "mismatch"


def settle(event: Event, answer: Answer, row: Row) -> str:
    """Decide a suspect with the database row: ``consistent``, ``superseded`` or ``wrong``."""
    if answer.digest == row.digest and answer.version in (None, row.version):
        return "consistent"
    if answer.state == "not_found" and row.version > event.version:
        # The row was deleted and made again since. The later write's own sample will judge this answer.
        return "superseded"
    return "wrong"


class ConsistencyChecker:
    """Follows the change stream of a :class:`~cachecheck.model.SystemClient` and reports by age.

    Call :meth:`tick` regularly. Thread-safe: reports may be read while a tick runs.
    """

    def __init__(self, client: SystemClient, clock: Any, config: CheckerConfig | None = None) -> None:
        """Start at the current time, reading the stream from offset 0."""
        self.config = cfg = config or CheckerConfig()
        self.stats: Counter[str] = Counter()
        self.totals: Counter[tuple[float, str, str]] = Counter()  # (age, replica, result) since the start
        self.findings: OrderedDict[tuple[int, str], Finding] = OrderedDict()
        self._client = client
        self._clock = clock
        self._lock = threading.RLock()
        self._replicas: list[str] = []
        self._next_offset = 0
        self._watermark = self._started = clock.now_ms()  # commit time of the newest event read
        self._stream_answers = True
        self._gap_ms: float | None = None
        self._heap: list[tuple[float, int, Sample]] = []
        self._seq = itertools.count()
        self._silent_since: dict[str, float] = {}
        self._retry_at: dict[str, float] = {}
        self._buckets: OrderedDict[int, Counter[tuple[float, str, str]]] = OrderedDict()
        self._rows: dict[str, Row | None] = {}
        last = cfg.report_ages_ms[-1]
        doubling = itertools.takewhile(lambda age: age < last, (cfg.recheck_ms * 2 ** k for k in itertools.count()))
        self._look_ages = sorted({cfg.first_look_ms, *cfg.report_ages_ms,
                                  *(age for age in doubling if age > cfg.first_look_ms)})

    # -- the work ------------------------------------------------------------------------
    def tick(self) -> None:
        """Read new events, then look at every sample that is due, within the limits of one tick."""
        with self._lock:
            now = self._clock.now_ms()
            self._rows.clear()  # one database read per key and tick is enough
            try:
                self._replicas = self._client.replicas()
            except Unreachable:
                self.stats["discovery_failures"] += 1  # go on with the last known list
            if self._replicas:
                for event in self._new_events(now):
                    self._add_samples(event)
            budget = self.config.looks_per_tick
            while budget > 0 and self._heap and self._heap[0][0] <= now:
                budget -= self._look(heapq.heappop(self._heap)[2], now)

    def _new_events(self, now: float) -> Iterator[Event]:
        budget = self.config.events_per_tick
        while budget > 0:
            try:
                events = self._client.read_stream(self._next_offset, min(budget, 500))
            except Unreachable:
                self._stream_answers = False
                self.stats["stream_failures"] += 1
                return
            except StreamGap as gap:
                # These writes can never be checked. Say so instead of skipping them quietly.
                self.stats["events_missed"] += gap.first_offset - self._next_offset
                self._next_offset = gap.first_offset
                self._gap_ms = now
                continue
            self._stream_answers = True
            if not events:
                return
            budget -= len(events)
            self._next_offset = events[-1].offset + 1
            self._watermark = events[-1].commit_ms
            self.stats["events_read"] += len(events)
            yield from events

    def _add_samples(self, event: Event) -> None:
        # Sampling by key, not by event: all writes of a key are followed, or none.
        if event.key is None or stable_hash(self.config.sample_seed, event.key) >= self.config.sample_rate * 2 ** 64:
            return
        self.stats["events_sampled"] += 1
        for replica in self._replicas:
            self._schedule(Sample(event, replica), event.commit_ms + self.config.first_look_ms)

    def _schedule(self, sample: Sample, at: float) -> None:
        heapq.heappush(self._heap, (at, next(self._seq), sample))

    def _look(self, sample: Sample, now: float) -> int:
        """One look at one sample: ask the replica, decide the age that is due, plan the next look.

        Returns what it used of the tick's budget: 1, or 0 when nobody had to be asked.
        """
        if sample.replica not in self._replicas:
            self.stats["samples_dropped"] += 1  # the replica left the fleet, no client can ask it
            return 0
        cfg = self.config
        event = sample.event
        age = now - event.commit_ms
        ages = cfg.report_ages_ms
        while sample.next_age < len(ages) and ages[sample.next_age] * (1 + cfg.grace) < age:
            self._decide(sample, "unknown", now)  # nobody looked in time, so nobody knows
        if cfg.shed_overdue and sample.next_age > 0 and sample.first_suspect_ms is None:
            self.stats["samples_shed"] += 1
            while sample.next_age < len(ages):
                self._decide(sample, "unknown", now)
        if sample.next_age == len(ages):
            return 0
        due = ages[sample.next_age] <= age
        result = self._ask(sample, due, now)
        if result in ("consistent", "superseded"):
            finding = self.findings.get((event.offset, sample.replica))
            if finding is not None:
                finding.cleared_ms = now
            while sample.next_age < len(ages):
                self._decide(sample, result, now)
            return 1
        if due:
            self._decide(sample, result, now)
        following = next((a for a in self._look_ages if a > age), None)
        if following is not None:
            self.stats["requeues"] += 1
            self._schedule(sample, event.commit_ms + following)
        return 1

    def _ask(self, sample: Sample, due: bool, now: float) -> str:
        """The result of one look. ``wrong`` before a reporting age only means "still a suspect"."""
        cfg, event = self.config, sample.event
        if cfg.ask_database == "always":
            self._database_row(event.key)
        answer = self._cache_read(sample.replica, event, now)
        if answer is None:
            return "unknown"
        verdict = judge(event, answer, cfg.compare)
        if verdict == "ok":
            return "consistent"
        if sample.first_suspect_ms is None:
            sample.first_suspect_ms = now
            self.stats["suspects"] += 1
        if not due and cfg.ask_database == "at_age":
            return "wrong"
        row = self._database_row(event.key)
        if row is None:
            return "unknown"
        result = settle(event, answer, row)
        if result == "wrong" and due:
            self._report(sample, answer, verdict, now)
        return result

    def _cache_read(self, replica: str, event: Event, now: float) -> Answer | None:
        """One client read. A replica that fails is left alone for ``breaker_ms`` (a circuit breaker)."""
        if now < self._retry_at.get(replica, 0.0):
            self.stats["breaker_skips"] += 1
            return None
        self.stats["cache_reads"] += 1
        try:
            answer = self._client.get(replica, event.key, event.offset)
        except Unreachable:
            self.stats["unanswered"] += 1
            self._silent_since.setdefault(replica, now)
            self._retry_at[replica] = now + self.config.breaker_ms
            return None
        self._silent_since.pop(replica, None)
        return answer

    def _database_row(self, key: str) -> Row | None:
        if key not in self._rows:
            self.stats["database_reads"] += 1
            try:
                self._rows[key] = self._client.read_database(key)
            except Unreachable:
                self._rows[key] = None
        return self._rows[key]

    def _decide(self, sample: Sample, result: str, now: float) -> None:
        """Count ``result`` for the sample's next reporting age."""
        slot = (self.config.report_ages_ms[sample.next_age], sample.replica, result)
        sample.next_age += 1
        self.totals[slot] += 1
        width = self.config.window_ms / 15
        bucket = int(now // width)
        if bucket not in self._buckets:
            self._buckets[bucket] = Counter()
            while next(iter(self._buckets)) <= bucket - 15:
                self._buckets.popitem(last=False)
        self._buckets[bucket][slot] += 1

    def _report(self, sample: Sample, answer: Answer, verdict: str, now: float) -> None:
        """Create or update the finding of a sample that is wrong at a reporting age."""
        event = sample.event
        kind = "lost" if answer.processed else "late"
        finding = self.findings.get((event.offset, sample.replica))
        if finding is None:
            try:
                cause = diagnose(self._client.trace(event.key), sample.replica, event.version)
            except Unreachable:
                cause = "no_trace"
            seen = {"older": f"version {answer.version}", "not_found": "not found",
                    "mismatch": f"another value at version {answer.version}"}[verdict]
            finding = Finding(event.key, sample.replica, event.offset, event.version, seen, kind, event.commit_ms,
                              sample.first_suspect_ms, now, cause)
            self.findings[event.offset, sample.replica] = finding
            if len(self.findings) > self.config.max_findings:
                self.findings.popitem(last=False)
        finding.kind = kind
        finding.wrong_at_ms.append(self.config.report_ages_ms[sample.next_age])

    # -- the report ------------------------------------------------------------------------
    def delay_ms(self) -> dict[str, float]:
        """How far the checker is behind: on the stream, in its own queue, and the larger of both."""
        with self._lock:
            now = self._clock.now_ms()
            stream = max(0.0, now - self._watermark)
            queue = max(0.0, now - self._heap[0][0]) if self._heap else 0.0
            return {"stream": stream, "queue": queue, "delay": max(stream, queue)}

    def report(self) -> dict[str, Any]:
        """The state, the reasons for doubt, and the nines at each age over the window."""
        with self._lock:
            cfg = self.config
            now = self._clock.now_ms()
            delay = self.delay_ms()
            oldest = now // (cfg.window_ms / 15) - 15
            window: Counter[tuple[float, str, str]] = Counter()
            for bucket, counts in self._buckets.items():
                if bucket > oldest:
                    window.update(counts)
            doubts = []
            if delay["delay"] > cfg.max_delay_ms:
                doubts.append("behind" if self._stream_answers else "stream_lost")
            if self._gap_ms is not None and now - self._gap_ms <= cfg.window_ms:
                doubts.append("events_missed")
            blind = bool(doubts)
            silent = {name for name in self._replicas if now - self._silent_since.get(name, now) > cfg.max_delay_ms}
            doubts += [f"replica_silent:{name}" for name in sorted(silent)]
            ages = [self._figures(window, age, self._replicas, blind or bool(silent)) for age in cfg.report_ages_ms]
            by_replica = {name: self._figures(window, cfg.alert_age_ms, [name], blind or name in silent)
                          for name in self._replicas}
            judged = self._figures(window, cfg.alert_age_ms, self._replicas, False)
            known = judged["consistent"] + judged["wrong"]
            if judged["unknown_share"] > cfg.max_unknown_share:
                doubts.append("unknown_samples")
            if known == 0:
                doubts.append("no_samples")
            if known and judged["wrong"] / known > 1 - cfg.objective:
                state = "inconsistent"  # a proven fault stays a fault, even with doubts on top
            else:
                state = "unknown" if doubts else "ok"
            alerts = []
            if state == "inconsistent":
                alerts.append({"name": "CacheInconsistent", "severity": "page"})
            if doubts:
                alerts.append({"name": "CheckerBlind", "severity": "page" if blind else "ticket"})
            return {"state": state, "doubts": doubts, "delay_ms": delay["delay"], "stream_delay_ms": delay["stream"],
                    "queue_delay_ms": delay["queue"], "pending": len(self._heap),
                    "events_missed": self.stats["events_missed"], "ages": ages, "replicas": by_replica,
                    "alerts": alerts, "samples_to_prove_objective": math.ceil(round(3 / (1 - cfg.objective), 6))}

    def _figures(self, window: Counter, age: float, replicas: list[str], blind: bool) -> dict[str, Any]:
        """Counts and nines for one age. No nines while blind or with too many unknown samples."""
        counts = {result: sum(window[age, name, result] for name in replicas) for result in RESULTS}
        known = counts["consistent"] + counts["wrong"]
        asked = known + counts["unknown"]
        share = counts["unknown"] / asked if asked else 0.0
        figure = None if blind or share > self.config.max_unknown_share else nines(known, counts["wrong"])
        return {"age_ms": age, **counts, "unknown_share": round(share, 6),
                "nines": figure[0] if figure else None, "bound": figure[1] if figure else "unknown"}

    def findings_view(self) -> list[dict[str, Any]]:
        """Every finding held, oldest first."""
        with self._lock:
            return [finding.view() for finding in self.findings.values()]
