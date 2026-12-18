"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in
how a model stores or reads the shop shows up as a JSON diff (one more round
trip, ten times the items read) before it shows up in production.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from sqlnosql.examples import access_patterns, consistency, failures, scaling, schema_changes
from sqlnosql.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "access_patterns": access_patterns,
    "consistency": consistency,
    "scaling": scaling,
    "schema_changes": schema_changes,
    "failures": failures,
    "load_simulation": load_simulation,
}
