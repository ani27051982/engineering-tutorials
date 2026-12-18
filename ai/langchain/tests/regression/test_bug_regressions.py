"""Named bug regressions: each test pins a real mistake made (or easy to make) in these lessons.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging
from typing import Any

import pytest
from langchain.messages import HumanMessage
from langchain_core.caches import InMemoryCache
from langchain_core.callbacks import BaseCallbackHandler, get_usage_metadata_callback
from langchain_core.documents import Document
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import BaseMessage, trim_messages

from lc_cost.budget import BudgetExceeded, CostBudget
from lc_cost.usage import billable
from lc_fakes import KeywordEmbeddings, RuleChatModel, echo_responder
from lc_fakes.corpus import HANDBOOK_DIR
from lc_models.messages import support_conversation, tool_pairing_problems, trim_history
from lc_rag.indexing import async_driver_url, handbook_chunks
from lc_rag.loaders import MarkdownFolderLoader
from lc_rag.splitting import token_aware_split
from lc_retrieval.parent_document import build_parent_retriever
from lc_retrieval.rerank import LexicalReranker
from lc_testing.evaluation import DATASET, evaluate
from lc_testing.patterns import ScriptExhausted, strict_script
from lc_tools.executor import execute_tool_call
from lc_tools.tools import TOOLS, list_orders
from tests.support import assert_golden

pytestmark = pytest.mark.regression


def test_bug_model_could_choose_the_user_id_because_tool_args_hides_injected_args() -> None:
    # tool.args is the model-facing schema: the injected user_id is not in it, so checking it
    # skipped the override and the model-supplied "u2" reached the tool.
    assert "user_id" not in list_orders.args
    by_name = {t.name: t for t in TOOLS}
    leaked = execute_tool_call({"name": "list_orders", "args": {"user_id": "u2"}, "id": "x", "type": "tool_call"}, by_name, "u1")
    assert "77" not in leaked.text


def test_bug_trim_messages_called_a_per_message_counter_with_a_list() -> None:
    # Under `from __future__ import annotations` the annotation is a string, trim_messages
    # cannot see `BaseMessage`, and treats the counter as a list counter.
    def per_message(message: "BaseMessage") -> int:  # noqa: UP037 - the string is the point
        return len(message.text)

    with pytest.raises(AttributeError):
        trim_messages([HumanMessage("a")], max_tokens=10, token_counter=per_message)
    assert trim_history([HumanMessage("a")], max_tokens=10)


def test_bug_trimming_orphaned_a_tool_message() -> None:
    history = support_conversation() + [HumanMessage("And order 43?")]
    assert tool_pairing_problems(trim_history(history, 40, safe=False)) == ["tool result call_1 has no matching call"]
    assert tool_pairing_problems(trim_history(history, 40)) == []


def test_bug_empty_text_embedded_as_zero_vector_gave_nan_scores() -> None:
    vector = KeywordEmbeddings().embed_query("")
    assert any(vector)
    assert all(v == v for v in vector)  # no NaN


def test_bug_heading_only_children_matched_unrelated_queries() -> None:
    parents = list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load())
    raw_children = token_aware_split(parents, max_tokens=16, overlap=0)
    assert any(c.page_content.strip() == "## Rollback" for c in raw_children)  # the old way
    retriever = build_parent_retriever(parents, KeywordEmbeddings())
    assert retriever.invoke("When is the on-call handoff?")[0].metadata["doc_id"] == "oncall"


def test_bug_usage_handler_double_counts_cache_hits() -> None:
    model = RuleChatModel(responder=echo_responder, model_name="small-model", cache=InMemoryCache())
    with get_usage_metadata_callback() as usage:
        replies = [model.invoke("same"), model.invoke("same")]
    served = usage.usage_metadata["small-model"]["total_tokens"]
    assert served == 2 * billable(replies)["small-model"]


def test_bug_budget_handler_without_raise_error_never_stopped_anything() -> None:
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.CRITICAL)

    class LeakyBudget(CostBudget):
        raise_error = False

    leaky = RuleChatModel(responder=echo_responder, model_name="small-model", callbacks=[LeakyBudget(limit_usd=0)])
    assert leaky.invoke("q").text == "ECHO: Q"  # spent money despite a zero budget
    strict = RuleChatModel(responder=echo_responder, model_name="small-model", callbacks=[CostBudget(limit_usd=0)])
    with pytest.raises(BudgetExceeded):
        strict.invoke("q")


def test_bug_exhausted_script_raised_a_bare_stop_iteration() -> None:
    with pytest.raises(StopIteration):
        bare = GenericFakeChatModel(messages=iter([]))
        bare.invoke("q")
    with pytest.raises(ScriptExhausted):
        strict_script().invoke("q")


def test_bug_plain_postgres_url_loaded_psycopg2() -> None:
    assert async_driver_url("postgresql://postgres:postgres@localhost:5432/ai").startswith("postgresql+psycopg://")


def test_bug_reranker_wrote_scores_into_shared_documents() -> None:
    shared = Document(page_content="refund", id="r", metadata={})
    LexicalReranker(top_n=1).compress_documents([shared], "refund")
    assert shared.metadata == {}


def test_bug_unbounded_tool_loop() -> None:
    from lc_tools.executor import run_with_tools
    from lc_tools.fakes import stubborn_responder

    model = RuleChatModel(responder=stubborn_responder)
    assert run_with_tools(model, TOOLS, "x", user_id="u1", max_steps=2).stopped_by_limit
    assert model.calls == 2


def test_evaluation_report_matches_golden() -> None:
    from lc_fakes import grounded_answer_responder
    from lc_rag.chain import cited_answer_chain
    from lc_rag.indexing import memory_store

    store = memory_store(handbook_chunks(), KeywordEmbeddings())
    report: dict[str, Any] = evaluate(
        cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), RuleChatModel(responder=grounded_answer_responder)), DATASET
    )
    assert_golden("evaluation_vector_k3", report)
