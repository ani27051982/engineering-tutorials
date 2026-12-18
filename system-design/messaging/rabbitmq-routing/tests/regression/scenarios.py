"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in
routing, redelivery or replication shows up as a JSON diff in review before
it shows up in production as a lost order.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from amqp_broker.examples import durability, flow_control, ordering, queue_semantics, routing, topic_matching
from amqp_broker.simulation import run_all


def load_simulation():
    """The virtual-clock load test (``make load-test`` part 1)."""
    return run_all()


SCENARIOS = {
    "routing": routing,
    "topic_matching": topic_matching,
    "queue_semantics": queue_semantics,
    "durability": durability,
    "ordering": ordering,
    "flow_control": flow_control,
    "load_simulation": load_simulation,
}
