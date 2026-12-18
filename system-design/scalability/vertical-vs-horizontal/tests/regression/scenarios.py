"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in
how the model scales shows up as a JSON diff, not as a surprise in a
capacity review.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from scaling.examples import consistency, cost_and_availability, horizontal_scaling, partitioning, vertical_scaling
from scaling.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part (a))."""
    return run_all()


SCENARIOS = {
    "vertical_scaling": vertical_scaling,
    "horizontal_scaling": horizontal_scaling,
    "partitioning": partitioning,
    "consistency": consistency,
    "cost_and_availability": cost_and_availability,
    "load_simulation": load_simulation,
}
