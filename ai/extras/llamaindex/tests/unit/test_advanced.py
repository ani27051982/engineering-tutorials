"""Unit tests for lesson 03 (postprocessors, reranking, router, sub-questions).

Author: Animesh Kumar Dubey
"""

import pytest
from llama_index.core.postprocessor import LongContextReorder
from llama_index.core.schema import NodeWithScore, TextNode

from advanced import handbook_tools, postprocess, reranking_engine, router_engine, sub_answers, sub_question_engine, team_index, wide_retrieve
from fakes import RuleLLM

pytestmark = pytest.mark.unit

QUERY = "Is a duplicate charge refunded after 30 days?"


@pytest.fixture(scope="module")
def index():
    return team_index()


def test_wide_retrieval_alone_ranks_the_wrong_document_first(index):
    assert wide_retrieve(index, QUERY)[0].node.metadata["source"] == "account/data-retention.md"


def test_postprocessing_narrows_and_reranks(index):
    steps = postprocess(wide_retrieve(index, QUERY), QUERY, RuleLLM())
    assert [len(v) for v in steps.values()] == [8, 4, 3, 3]
    assert steps["llm_rerank"][0].startswith("billing/refunds.md")


def test_similarity_cutoff_depends_on_the_embedding_scale(index):
    nodes = wide_retrieve(index, QUERY)
    assert len(postprocess(nodes, QUERY, RuleLLM(), cutoff=0.0)["similarity_cutoff"]) == 8
    assert postprocess(nodes, QUERY, RuleLLM(), cutoff=0.99)["similarity_cutoff"] == []


def test_keyword_exclude_removes_nodes_before_reranking(index):
    steps = postprocess(wide_retrieve(index, QUERY), QUERY, RuleLLM(), exclude=["WORKSPACES"])
    assert len(steps["keyword_exclude"]) == len(steps["similarity_cutoff"]) - 1
    assert not any("data-retention" in n for n in steps["keyword_exclude"])


def test_rerank_prompt_is_the_library_default_and_is_batched(index):
    llm = RuleLLM()
    postprocess(wide_retrieve(index, QUERY), QUERY, llm)
    rerank_prompts = [p for skill, p in llm.calls if skill == "rerank"]
    assert len(rerank_prompts) == 1  # all survivors fit in one choice batch of 10
    assert rerank_prompts[0].startswith("A list of documents is shown below.")


def test_long_context_reorder_puts_best_nodes_at_both_ends():
    nodes = [NodeWithScore(node=TextNode(text=str(i), id_=str(i)), score=s) for i, s in enumerate([0.9, 0.8, 0.7, 0.6, 0.5])]
    reordered = [n.score for n in LongContextReorder().postprocess_nodes(nodes)]
    assert reordered == [0.9, 0.7, 0.5, 0.6, 0.8]  # best first, second best last, weakest in the middle


def test_reranking_engine_answers_from_the_best_node():
    response = reranking_engine(team_index("billing"), RuleLLM()).query("Is a duplicate charge always refunded in full?")
    assert response.response == "A duplicate charge is always refunded in full, regardless of the 30 day window."
    assert len(response.source_nodes) <= 2


def test_tools_carry_names_and_descriptions():
    names = [t.metadata.name for t in handbook_tools(RuleLLM())]
    assert names == ["billing_handbook", "ops_handbook"]


@pytest.mark.parametrize(
    ("question", "choice"),
    [("How often is the status page updated during an outage?", 1), ("When are annual plans invoiced?", 0)],
)
def test_router_picks_one_engine_per_question(question, choice):
    llm = RuleLLM()
    response = router_engine(llm).query(question)
    assert response.metadata["selector_result"].selections[0].index == choice
    assert llm.skills_used()[0] == "select"


def test_sub_question_engine_asks_each_relevant_tool():
    llm = RuleLLM()
    response = sub_question_engine(llm).query("What SLA credits apply after an outage and how are refunds issued for billing?")
    answers = sub_answers(response)
    assert len(answers) == 2
    assert answers[0].endswith("(billing handbook) | Response: Refunds up to 50 USD are approved automatically by the billing agent.")
    assert llm.skills_used()[0] == "sub_question"


def test_sub_question_engine_skips_tools_the_question_does_not_touch():
    response = sub_question_engine(RuleLLM()).query("How are refunds issued for a duplicate charge?")
    answers = sub_answers(response)
    assert len(answers) == 1 and "(billing handbook)" in answers[0]
