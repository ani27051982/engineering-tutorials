"""The names of all worked examples and simulations, and the function that computes each.

The golden files, the demo, the README and the images all use these names.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from metastable.sim.day import capacity_plan, day
from metastable.sim.drill import guard_alone, recovery_drill
from metastable.sim.early import early_warning
from metastable.sim.fixes import danger_map, which_fix
from metastable.sim.front import front_door
from metastable.sim.loops import cold_cache, late_work, one_request, retries, together

SCENARIOS: dict[str, Callable[[], dict[str, Any]]] = {
    "one_request": one_request,
    "front_door": front_door,
    "retries": retries,
    "cold_cache": cold_cache,
    "late_work": late_work,
    "together": together,
    "danger_map": danger_map,
    "which_fix": which_fix,
    "early_warning": early_warning,
    "recovery_drill": recovery_drill,
    "guard_alone": guard_alone,
    "day": day,
    "capacity_plan": capacity_plan,
}
#: What ``make load-test`` prints. The others are the worked examples.
LOAD_TEST = ("day", "capacity_plan")
