"""Unit tests for mongodb/indexes: reading explain() output and the ESR rule.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "indexes" / "indexes.py")

CLASSIC = {"queryPlanner": {"winningPlan": {"stage": "SORT", "inputStage": {"stage": "FETCH", "inputStage": {"stage": "IXSCAN", "indexName": "a_1", "isMultiKey": False}}}}}
# The slot-based engine nests the plan tree one level deeper.
SBE = {"queryPlanner": {"winningPlan": {"queryPlan": {"stage": "FETCH", "inputStage": {"stage": "IXSCAN", "indexName": "b_1"}}, "slotBasedPlan": {}}}}
OR_PLAN = {"queryPlanner": {"winningPlan": {"stage": "SUBPLAN", "inputStage": {"stage": "OR", "inputStages": [{"stage": "IXSCAN", "indexName": "c_1"}, {"stage": "COLLSCAN"}]}}}}


def test_plan_stages_classic_and_sbe():
    assert lesson.plan_stages(CLASSIC) == "SORT > FETCH > IXSCAN"
    assert lesson.plan_stages(SBE) == "FETCH > IXSCAN"
    assert lesson.plan_stages({"queryPlanner": {"winningPlan": {"stage": "COLLSCAN"}}}) == "COLLSCAN"


def test_find_ixscan():
    assert lesson.find_ixscan(CLASSIC)["indexName"] == "a_1"
    assert lesson.find_ixscan(SBE)["indexName"] == "b_1"
    assert lesson.find_ixscan(OR_PLAN)["indexName"] == "c_1"
    assert lesson.find_ixscan({"queryPlanner": {"winningPlan": {"stage": "COLLSCAN"}}}) is None


def test_esr_order():
    assert lesson.esr_order(["status"], ["order_date"], ["total"]) == ["status", "order_date", "total"]
    # a field already placed is not repeated
    assert lesson.esr_order(["a"], ["a", "b"], ["c"]) == ["a", "b", "c"]


def test_esr_index_matches_the_rule():
    assert [k for k, _ in lesson.ESR_INDEX] == lesson.esr_order(["status"], ["order_date"], ["total"])
    assert [k for k, _ in lesson.ERS_INDEX] != [k for k, _ in lesson.ESR_INDEX]
