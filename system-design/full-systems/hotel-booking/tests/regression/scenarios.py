"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in the
booking flow, the overbooking maths or the simulation shows up as a JSON diff
in review before it shows up as an oversold night.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from hotel.examples import booking_flow, channels, inventory_model, last_room, overbooking, search_cache
from hotel.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part a)."""
    return run_all()


SCENARIOS = {
    "inventory_model": inventory_model,
    "last_room": last_room,
    "overbooking": overbooking,
    "search_cache": search_cache,
    "channels": channels,
    "booking_flow": booking_flow,
    "load_simulation": load_simulation,
}
