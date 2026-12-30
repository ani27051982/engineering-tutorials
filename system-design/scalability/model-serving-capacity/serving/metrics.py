"""Prometheus text for the whole system: what was asked, what was kept, and what the servers did for it.

No customer and no prompt is named here. Who used how much is in the usage log.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import Counter
from typing import TYPE_CHECKING, Any

from serving.gateway import EDGES, Gateway

if TYPE_CHECKING:
    from serving.live import LiveSystem

BREAKER = {"closed": 0, "open": 1, "half_open": 2}
STATES = ("machine", "weights", "warming", "ready", "draining")


class Requests:
    """HTTP requests by service and status. Thread-safe. All servers of one model count as one service: servers come and go,
    and a series for each would stay for ever."""

    def __init__(self) -> None:
        """Nothing yet."""
        self._count: Counter[tuple[str, int]] = Counter()
        self._lock = threading.Lock()

    def count(self, service: str, status: int) -> None:
        """One request has its answer, or the beginning of one."""
        with self._lock:
            self._count[service, status] += 1

    def samples(self) -> list[tuple[dict[str, str], float]]:
        """All counts with their labels."""
        with self._lock:
            return [({"service": s, "status": str(c)}, n) for (s, c), n in sorted(self._count.items())]


def _line(name: str, labels: dict[str, str], value: float) -> str:
    number = f"{value:.15g}"  # with fewer digits a counter above a million would stand still and then jump
    inside = ",".join(f'{key}="{text}"' for key, text in labels.items())
    return f"{name}{{{inside}}} {number}" if inside else f"{name} {number}"


def expose(system: LiveSystem, requests: Requests) -> str:
    """The body of ``GET /metrics``."""
    with system.loop.lock:
        families = _families(system, requests)
    lines = []
    for name, kind, text, samples in families:
        lines += [f"# HELP {name} {text}", f"# TYPE {name} {kind}"]
        lines += [_line(sample.get("__name__", name), {k: v for k, v in sample.items() if k != "__name__"}, value) for sample, value in samples]
    return "\n".join(lines) + "\n"


def _families(system: LiveSystem, requests: Requests) -> list[tuple[str, str, str, list[tuple[dict[str, str], Any]]]]:
    gateway, router, fleet, scaler, now = system.gateway, system.router, system.fleet, system.autoscaler, system.loop.now
    load, servers = router.load(), fleet.servers()

    def total(name: str) -> float:
        return getattr(fleet.before, name) + sum(getattr(s.count, name) for s in servers)

    seen, buckets = 0, []
    for edge, n in zip([*map(str, EDGES), "+Inf"], gateway.first):
        seen += n
        buckets.append(({"__name__": "first_word_seconds_bucket", "le": edge}, seen))
    buckets += [({"__name__": "first_word_seconds_sum"}, gateway.first_sum), ({"__name__": "first_word_seconds_count"}, seen)]
    here = [(m.name, m) for m in fleet.members.values() if m.server is not None and m.server.alive]
    return [
        ("http_requests_total", "counter", "Requests by service and status", requests.samples()),
        ("answers_total", "counter", "Requests of customers by how they ended",
         [({"finish": f}, gateway.count[f]) for f in [*Gateway.STATUS, *sorted(gateway.count.keys() - Gateway.STATUS.keys() - {"asked"})]]),
        ("answers_asked_total", "counter", "Requests of customers", [({}, gateway.count["asked"])]),
        ("answers_inside", "gauge", "Requests that have no end yet", [({}, gateway.inside)]),
        ("chats_kept_total", "counter", "Chats that were answered as promised", [({}, gateway.kept)]),
        ("chats_missed_total", "counter", "Chats that were let in and were too late, too slow or not answered", [({}, gateway.missed)]),
        ("first_word_seconds", "histogram", "Seconds until the first word of a chat", buckets),
        ("customer_tokens_total", "counter", "Tokens of all requests that have ended",
         [({"kind": k}, gateway.tokens[k]) for k in ("prompt", "cached", "written")]),
        ("line", "gauge", "Requests that wait in front of all servers", [({}, load["waiting"])]),
        ("requests_inside", "gauge", "Requests for the large model, waiting or running", [({"kind": k}, load[k]) for k in ("chat", "job")]),
        ("moved_total", "counter", "Requests that went on at another server", [({}, router.count["moved"])]),
        ("smaller_total", "counter", "Chats that were given to the smaller model", [({}, router.count["smaller"])]),
        ("servers", "gauge", "Servers by model and state",
         [({"model": m.name, "state": s}, len(fleet.here(m.name, s))) for m in (system.settings.model, system.settings.small) for s in STATES]),
        ("servers_gone_total", "counter", "Servers that stopped answering", [({}, router.count["gone"])]),
        ("breaker_open", "gauge", "1 if the router sends nothing to this server, 2 if one request may look whether it is well again",
         [({"server": e.name}, BREAKER[e.breaker.state(now)]) for e in router.entries.values()]),
        ("batch", "gauge", "Answers that this server is reading for or writing", [({"server": n}, len(m.server.batch)) for n, m in here]),
        ("memory_held_tokens", "gauge", "Prompt memory that is in use", [({"server": n}, m.server.memory.held) for n, m in here]),
        ("memory_limit_tokens", "gauge", "Prompt memory that there is", [({"server": n}, m.server.memory.limit) for n, m in here]),
        ("steps_total", "counter", "Steps of all servers", [({}, total("steps"))]),
        ("busy_seconds_total", "counter", "Seconds in which a step ran", [({}, total("busy"))]),
        ("read_tokens_total", "counter", "Prompt tokens that were read", [({}, total("read"))]),
        ("read_again_tokens_total", "counter", "Of these, for a second time", [({}, total("again"))]),
        ("cached_tokens_total", "counter", "Prompt tokens that need not be read", [({}, total("cached"))]),
        ("written_words_total", "counter", "Words that were written", [({}, total("written"))]),
        ("put_back_total", "counter", "Requests that had to leave a batch before their end", [({}, total("put_back"))]),
        ("autoscaler_on", "gauge", "1 if the autoscaler may order and retire", [({}, scaler.on)]),
        ("autoscaler_want", "gauge", "Servers that it asked for at its last look", [({}, scaler.want)]),
        ("autoscaler_seconds_since_look", "gauge", "Grows when it is switched off or dead", [({}, now - scaler.looked)]),
        ("usage_waiting", "gauge", "Lines of the usage log that wait for their store", [({}, len(system.usage.waiting))]),
        ("usage_lost_total", "counter", "Lines of the usage log that were given up", [({}, system.usage.lost)]),
    ]


def parse(text: str) -> dict[str, float]:
    """``name{labels}`` to value, for tests and the load test."""
    pairs = (line.rpartition(" ") for line in text.splitlines() if line and not line.startswith("#"))
    return {series: float(value) for series, _, value in pairs}
