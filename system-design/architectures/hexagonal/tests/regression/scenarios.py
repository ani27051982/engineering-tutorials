"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a behaviour
change shows up as a JSON diff in review, not as a customer paid twice.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from bank.examples import anti_corruption, concurrency, ports_and_adapters, sharding, testing_pyramid, transactions
from bank.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "ports_and_adapters": ports_and_adapters,
    "concurrency": concurrency,
    "transactions": transactions,
    "anti_corruption": anti_corruption,
    "sharding": sharding,
    "testing_pyramid": testing_pyramid,
    "load_simulation": load_simulation,
}
