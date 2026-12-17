"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a behaviour
change shows up as a JSON diff before it shows up in production as one cache
node at 500% while fifteen others idle.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from hotkeys.examples import consistency, counters, detection, partitioning, rate_limiting
from hotkeys.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "detection": detection,
    "partitioning": partitioning,
    "consistency": consistency,
    "counters": counters,
    "rate_limiting": rate_limiting,
    "load_simulation": load_simulation,
}
