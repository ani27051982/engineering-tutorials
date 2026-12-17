"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a behaviour
change shows up as a JSON diff before it shows up in production as a
customer paid twice.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from idempotency.examples import concurrent_duplicates, consumer_dedupe, crash_recovery, key_lifecycle, sharding
from idempotency.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "key_lifecycle": key_lifecycle,
    "concurrent_duplicates": concurrent_duplicates,
    "crash_recovery": crash_recovery,
    "sharding": sharding,
    "consumer_dedupe": consumer_dedupe,
    "load_simulation": load_simulation,
}
