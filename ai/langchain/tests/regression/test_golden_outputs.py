"""Regression: every lesson's demo output, the prompts, and the evaluation report, pinned as JSON.

Rewrite with ``GOLDEN_UPDATE=1 make test-regression`` (or ``make golden``) and review the diff.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import importlib
import json
import logging
from typing import Any

import pytest

from lc_lcel.prompts import few_shot_classifier_prompt, support_prompt
from lc_rag.chain import RAG_PROMPT
from lc_retrieval.multi_query import REWRITE_PROMPT
from lc_structured.structured import instructed_prompt
from lc_testing.golden import prompt_snapshot
from tests.support import assert_golden

pytestmark = pytest.mark.regression

DEMOS = {
    "01_models_and_messages": "lc_models.demo",
    "02_prompts_and_lcel": "lc_lcel.demo",
    "03_structured_output": "lc_structured.demo",
    "04_tools": "lc_tools.demo",
    "05_rag": "lc_rag.demo",
    "06_advanced_retrieval": "lc_retrieval.demo",
    "07_caching_and_cost": "lc_cost.demo",
    "08_testing_chains": "lc_testing.demo",
}


def as_json(data: Any) -> Any:
    """Normalise to what JSON can hold (tuples become lists), as the golden file will."""
    return json.loads(json.dumps(data))


@pytest.mark.parametrize("name", sorted(DEMOS))
def test_demo_output_matches_golden(name: str) -> None:
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.CRITICAL)
    module = importlib.import_module(DEMOS[name])
    assert_golden(f"demo_{name}", as_json(module.run_demo()))


def test_demo_is_deterministic_across_runs() -> None:
    module = importlib.import_module("lc_rag.demo")
    assert as_json(module.run_demo()) == as_json(module.run_demo())


def test_prompts_match_golden() -> None:
    assert_golden(
        "prompts",
        {
            "support": prompt_snapshot(support_prompt(), {"tone": "calm", "question": "Where is my parcel?"}),
            "few_shot": prompt_snapshot(few_shot_classifier_prompt(), {"ticket": "Refund please"}),
            "structured_instructions": prompt_snapshot(instructed_prompt(), {"ticket": "charged twice"}),
            "rag": prompt_snapshot(RAG_PROMPT, {"context": "[refunds#1] text", "question": "q?"}),
            "rewrite": prompt_snapshot(REWRITE_PROMPT, {"question": "q?"}),
        },
    )
