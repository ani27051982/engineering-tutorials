"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in a
formula, a window or a delay shows up as a JSON diff in review before it
shows up in production as a fleet that did not scale.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from autoscaler.examples import (
    decisions,
    limits_and_scale_in,
    metric_choice,
    partitions,
    predictive_scheduled,
    stabilization,
)
from autoscaler.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "decisions": decisions,
    "metric_choice": metric_choice,
    "stabilization": stabilization,
    "predictive_scheduled": predictive_scheduled,
    "limits_and_scale_in": limits_and_scale_in,
    "partitions": partitions,
    "load_simulation": load_simulation,
}
