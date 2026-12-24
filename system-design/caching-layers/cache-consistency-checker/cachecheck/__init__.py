"""A cache consistency checker: it measures how often a live cache is wrong, and why.

* :mod:`cachecheck.model`: events, answers and the four calls the checker may make
* :mod:`cachecheck.checker`: samples, re-checks, reporting ages, nines, the checker's own delay
* :mod:`cachecheck.tracing`: the trace log of the risky window, and the diagnosis
* :mod:`cachecheck.system`: the system under test, with five bugs to plant
* :mod:`cachecheck.simulation`, :mod:`cachecheck.examples`: seeded traffic, ground truth, worked examples
* :mod:`cachecheck.demo`, :mod:`cachecheck.loadtest`: ``make run-all`` and ``make load-test``
* :mod:`cachecheck.service`, :mod:`cachecheck.http_api`: the HTTP service

Author: Animesh Kumar Dubey
"""

from cachecheck.checker import CheckerConfig, ConsistencyChecker, Finding, judge, nines, settle
from cachecheck.clock import FakeClock, SystemClock
from cachecheck.model import Answer, Event, Row, StreamGap, SystemClient, Unreachable
from cachecheck.system import BUGS, Fleet
from cachecheck.tracing import Tracer, diagnose

__all__ = [
    "BUGS",
    "Answer",
    "CheckerConfig",
    "ConsistencyChecker",
    "Event",
    "FakeClock",
    "Finding",
    "Fleet",
    "Row",
    "StreamGap",
    "SystemClient",
    "SystemClock",
    "Tracer",
    "Unreachable",
    "diagnose",
    "judge",
    "nines",
    "settle",
]
