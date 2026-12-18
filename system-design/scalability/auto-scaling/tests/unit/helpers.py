"""Small builders shared by the unit tests.

Author: Animesh Kumar Dubey
"""

from autoscaler.clock import FakeClock
from autoscaler.fleet import Fleet, FleetConfig
from autoscaler.signals import Aggregate, Sample


def fleet(initial: int = 2, **kw) -> tuple[Fleet, FakeClock]:
    """A fleet on a fake clock (boot 60 s, ready at 70 s by default)."""
    clock = FakeClock(0)
    cfg = FleetConfig(initial=initial, **{"min_size": 1, "max_size": 20, **kw})
    return Fleet(clock, cfg), clock


def agg(ready: int, cpu: float = 0.0, rps: float = 0.0, p95: float | None = None, backlog: float = 0.0,
        t: float = 0.0, age: float = 0.0) -> Aggregate:
    """A hand-made metrics window: per-instance values on ``ready`` instances."""
    totals = (cpu * ready, 0.0, backlog * ready, rps * ready)
    return Aggregate(t, age, 4, ready, cpu, 0.0, 0.0, backlog, p95, rps, totals)


def sample(t: float, ready: int, cpu: float = 0.0, rps: float = 0.0) -> Sample:
    """A scrape with the fleet totals filled in."""
    return Sample(t, ready, cpu, 0.0, 0, 0.0, None, rps, (cpu * ready, 0.0, 0.0, rps * ready))
