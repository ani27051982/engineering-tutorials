"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. The README's worked examples and
the numbers drawn in ``docs/*.png`` come from these files, so a change in how
a feed is assembled, a counter is split or a capacity plan is computed shows
up as a JSON diff before it shows up in production.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from photofeed.capacity import plan, scaled
from photofeed.examples import fanout_strategies, likes_at_scale, partitioning, privacy_and_delivery, \
    ranking_pagination, upload_pipeline
from photofeed.simulation import run_all


def load_simulation():
    """The virtual-clock evening peak with a celebrity post (``make load-test`` part 1)."""
    return run_all()


def capacity_plan():
    """The back-of-the-envelope plan and its 10x and 100x versions."""
    return {**plan(), "at_10x": scaled(10), "at_100x": scaled(100)}


SCENARIOS = {
    "upload_pipeline": upload_pipeline,
    "fanout_strategies": fanout_strategies,
    "ranking_pagination": ranking_pagination,
    "likes_at_scale": likes_at_scale,
    "privacy_and_delivery": privacy_and_delivery,
    "partitioning": partitioning,
    "capacity_plan": capacity_plan,
    "load_simulation": load_simulation,
}
