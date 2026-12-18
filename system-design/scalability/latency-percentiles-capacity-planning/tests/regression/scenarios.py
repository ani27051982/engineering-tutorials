"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in how
a percentile, a merge or a capacity plan is computed shows up as a JSON diff
before it shows up as a dashboard that says p99 is fine while users wait.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from latency.examples import aggregation, capacity_plan, coordinated_omission, measuring, queueing, tail_at_scale
from latency.simulation import run_all


def load_simulation():
    """The virtual-clock load test with a 2 s stall (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "measuring": measuring,
    "aggregation": aggregation,
    "coordinated_omission": coordinated_omission,
    "tail_at_scale": tail_at_scale,
    "queueing": queueing,
    "capacity_plan": capacity_plan,
    "load_simulation": load_simulation,
}
