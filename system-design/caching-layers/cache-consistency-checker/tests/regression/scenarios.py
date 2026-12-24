"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README and the images take
their numbers from these files, so a behaviour change shows up as a JSON diff.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from cachecheck.examples import blind_checker, cheap_checks, core_check, finding_cause, planted_bugs, slow_vs_wrong
from cachecheck.simulation import load_simulation

SCENARIOS = {
    "core_check": core_check,
    "slow_vs_wrong": slow_vs_wrong,
    "cheap_checks": cheap_checks,
    "planted_bugs": planted_bugs,
    "finding_cause": finding_cause,
    "blind_checker": blind_checker,
    "load_simulation": load_simulation,
}
