"""The names of all worked examples and simulations, and the function that computes each.

The golden files, the demo, the README and the images all use these names.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from serving.sim.batches import long_prompts, memory_full, running_batch
from serving.sim.choosing import choosing, new_server, old_reports
from serving.sim.day import day
from serving.sim.front import front_door, one_request
from serving.sim.growth import signals, spares
from serving.sim.limits import limits
from serving.sim.paper import capacity_on_paper
from serving.sim.trouble import flood, server_dies

SCENARIOS: dict[str, Callable[[], dict[str, Any]]] = {
    "one_request": one_request,
    "front_door": front_door,
    "limits": limits,
    "running_batch": running_batch,
    "long_prompts": long_prompts,
    "memory_full": memory_full,
    "choosing": choosing,
    "old_reports": old_reports,
    "new_server": new_server,
    "signals": signals,
    "spares": spares,
    "server_dies": server_dies,
    "flood": flood,
    "capacity_on_paper": capacity_on_paper,
    "day": day,
}
#: What ``make load-test`` prints. The others are the worked examples.
LOAD_TEST = ("day",)
