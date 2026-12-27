"""Named bug regressions: each test pins a real mistake made (or easy to make) in these lessons.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import asyncio
import logging
from typing import Any
from uuid import uuid4

import pytest
from langchain.messages import AIMessage, HumanMessage
from langchain.tools import tool
from langchain_core.caches import InMemoryCache
from langchain_core.callbacks import BaseCallbackHandler, get_usage_metadata_callback
from langchain_core.documents import Document
from langchain_core.exceptions import OutputParserException
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import BaseMessage, trim_messages
from langchain_core.outputs import ChatGeneration, LLMResult
from langchain_core.retrievers import BaseRetriever
from langchain_core.runnables import RunnableLambda

from lc_cost.budget import BudgetExceeded, CostBudget, Price
from lc_cost.usage import billable
from lc_fakes import KeywordEmbeddings, RuleChatModel, ToolCallingFakeChatModel, echo_responder
from lc_fakes.corpus import HANDBOOK_DIR
from lc_lcel.lcel import with_backup
from lc_models.messages import history_tokens, support_conversation, tool_pairing_problems, trim_history
from lc_models.streaming import stream_until_failure
from lc_rag.chain import verify
from lc_rag.indexing import async_driver_url, handbook_chunks
from lc_rag.loaders import MarkdownFolderLoader
from lc_rag.splitting import token_aware_split
from lc_retrieval.hybrid import BM25Retriever, reciprocal_rank_fusion
from lc_retrieval.multi_query import MultiQueryRetriever, query_generator
from lc_retrieval.parent_document import build_parent_retriever
from lc_retrieval.rerank import LexicalReranker
from lc_structured.structured import triage_with_raw, triage_with_repair, triage_with_tools
from lc_testing.evaluation import DATASET, EvalCase, evaluate
from lc_testing.patterns import ScriptExhausted, strict_script
from lc_testing.tracing import RunTreeRecorder
from lc_tools.executor import aexecute_tool_calls, execute_tool_call, run_with_tools
from lc_tools.fakes import stubborn_responder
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
    # Before SQLAlchemy 2.1, whose default driver is psycopg 3.
    assert async_driver_url("postgresql://postgres:postgres@localhost:5432/ai").startswith("postgresql+psycopg://")


def test_bug_reranker_wrote_scores_into_shared_documents() -> None:
    shared = Document(page_content="refund", id="r", metadata={})
    LexicalReranker(top_n=1).compress_documents([shared], "refund")
    assert shared.metadata == {}


def test_bug_unbounded_tool_loop() -> None:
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


def test_bug_partial_text_was_lost_on_every_real_stream_failure() -> None:
    # Only the error class of LangChain's own fake was caught, so a connection reset went
    # straight through and took the text that the user had already seen with it.
    class Breaks(RuleChatModel):
        def _stream(self, messages, stop=None, run_manager=None, **kwargs):  # type: ignore[no-untyped-def]
            for index, chunk in enumerate(super()._stream(messages, stop, run_manager, **kwargs)):
                if index == 2:
                    raise ConnectionResetError("peer closed")
                yield chunk

    partial = stream_until_failure(Breaks(responder=lambda m, k: "half an answer"), "q")
    assert partial.text == "half " and partial.error == "ConnectionResetError after 2 chunks"


def test_bug_backup_chain_retried_without_any_wait() -> None:
    # with_backup hard-coded the setting that tests use: three attempts within a millisecond.
    chain = with_backup(RuleChatModel(responder=echo_responder), RuleChatModel(responder=echo_responder))
    assert chain.runnable.wait_exponential_jitter is True  # type: ignore[attr-defined]


def test_bug_reply_without_a_tool_call_became_none() -> None:
    # The parser returns None when the model answers in prose. The caller was promised a
    # TicketTriage or an exception.
    model = ToolCallingFakeChatModel(messages=iter([AIMessage("I cannot help with that.")] * 2))
    with pytest.raises(OutputParserException, match="did not call"):
        triage_with_tools(model).invoke({"ticket": "x"})
    raw = triage_with_raw(model).invoke({"ticket": "x"})
    assert (raw["parsed"], raw["parsing_error"]) == (None, None)  # so check parsed, not only the error


def test_bug_repair_message_named_one_error_or_quoted_the_model() -> None:
    # Lines 2 and 3 of the exception text: the first field only, or two lines of the model's prose.
    two = triage_with_repair(RuleChatModel(responder=lambda m, k: '{"category": "nope", "priority": 9, "summary": "a"}'), "x", 1)
    assert "category" in two.errors[0] and "priority" in two.errors[0]
    prose = triage_with_repair(RuleChatModel(responder=lambda m, k: "Sure!\nHere is the triage:\nbilling, priority two"), "x", 1)
    assert prose.errors == ["the reply is not valid JSON"]


def _call(name: str, args: dict[str, Any], call_id: str = "c1") -> dict[str, Any]:
    return {"name": name, "args": args, "id": call_id, "type": "tool_call"}


def test_bug_refund_limit_and_amount_paid_were_checked_per_call() -> None:
    # Two refunds of 490 on an order of 980 passed the 500 dollar limit; a third one paid
    # back more than the customer had paid.
    by_name = {t.name: t for t in TOOLS}
    refund = {"order_id": 43, "amount": 490.0, "reason": "late"}
    first, second = (execute_tool_call(_call("refund_order", refund), by_name, "u1") for _ in range(2))
    assert first.status == "success"
    assert second.status == "error" and "needs human approval" in second.text


def test_bug_one_failing_tool_threw_away_the_results_of_the_others() -> None:
    # handle_tool_error covers ToolException only. Any other error left gather() and the loop,
    # together with the results of calls that had already run.
    @tool
    def stock(title: str) -> str:
        """Stock of a title."""
        raise ConnectionError("db-7.internal refused")

    by_name = {t.name: t for t in [*TOOLS, stock]}
    calls = [_call("list_orders", {}, "a"), _call("stock", {"title": "Dune"}, "b")]
    results = asyncio.run(aexecute_tool_calls(calls, by_name, "u1"))
    assert [(r.tool_call_id, r.status) for r in results] == [("a", "success"), ("b", "error")]
    assert results[1].text == "stock failed (ConnectionError)"  # the host name stays in the log


def test_bug_tool_call_with_broken_json_ended_the_loop_with_an_empty_answer() -> None:
    # LangChain puts such a call in invalid_tool_calls, and tool_calls stays empty.
    broken = AIMessage("", invalid_tool_calls=[{"name": "order_status", "args": '{"order_id": 4', "id": "x1", "error": "bad json", "type": "invalid_tool_call"}])
    model = ToolCallingFakeChatModel(messages=iter([broken, AIMessage("order 42 is shipped")]))
    run = run_with_tools(model, TOOLS, "Where is order 42?", user_id="u1")
    assert run.answer == "order 42 is shipped"
    assert [(m.tool_call_id, m.status) for m in run.messages if m.type == "tool"] == [("x1", "error")]


def test_bug_last_tool_result_was_returned_as_the_answer() -> None:
    run = run_with_tools(RuleChatModel(responder=stubborn_responder), TOOLS, "x", user_id="u1", max_steps=2)
    assert run.stopped_by_limit and run.answer == ""


@pytest.mark.parametrize("cited", ["[SLA_policy#7]", "[refunds#1, SLA_policy#7]", "[refunds#1; SLA_policy#7]"])
def test_bug_invented_citation_was_not_seen(cited: str) -> None:
    # The pattern allowed lower-case ids and one id per bracket. Other citations were not
    # "supported": they were invisible, so the answer passed the check.
    docs = [Document(page_content="x", id="refunds#1", metadata={"chunk_id": "refunds#1", "source": "refunds.md"})]
    result = verify({"question": "q", "answer": f"Seven days {cited}.", "docs": docs})
    assert result["unsupported_citations"] == ["SLA_policy#7"]


def test_bug_documents_without_an_id_were_merged_into_one() -> None:
    # Document.id is optional. str(None) is one key for all of them.
    docs = [Document(page_content=text) for text in ("a", "b", "c")]
    assert [d.page_content for d in reciprocal_rank_fusion([docs, docs[:1]])] == ["a", "b", "c"]
    base = BM25Retriever(docs=[Document(page_content="refund window"), Document(page_content="refund form")])
    multi = MultiQueryRetriever(base=base, generator=query_generator(RuleChatModel(responder=lambda m, k: "refund")))
    assert len(multi.invoke("refund")) == 2


def test_bug_parallel_calls_all_fitted_into_the_same_budget() -> None:
    # The guide says that the worst case is reserved. It was only compared, so every call that
    # started before the first one ended saw the full budget.
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.CRITICAL)
    budget = CostBudget(limit_usd=0.25, prices={"m": Price(1.0, 1.0)}, max_output_tokens=100)
    model = RuleChatModel(responder=lambda m, k: "ok " * 100, model_name="m", latency_s=0.05, callbacks=[budget])
    results = model.batch([f"q{i}" for i in range(8)], config={"max_concurrency": 8}, return_exceptions=True)
    assert model.calls == 2 and budget.refused == 6
    assert sum(isinstance(r, BudgetExceeded) for r in results) == 6
    assert budget.spent_usd <= budget.limit_usd


def test_bug_timeouts_and_broken_streams_were_free() -> None:
    # The reservation was given back after every error. A timeout does not say that nothing was
    # written or billed, and a loop of timeouts never reached the limit.
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.CRITICAL)

    def times_out(messages: Any, kwargs: Any) -> str:
        raise TimeoutError("read timed out")

    budget = CostBudget(limit_usd=0.25, prices={"m": Price(1.0, 1.0)}, max_output_tokens=100)
    model = RuleChatModel(responder=times_out, model_name="m", callbacks=[budget])
    results = model.batch(["q"] * 5, return_exceptions=True)
    assert [type(r) for r in results].count(BudgetExceeded) == 3 and model.calls == 2

    budget = CostBudget(limit_usd=1.0, prices={"m": Price(1.0, 1.0)}, max_output_tokens=100)
    stream = RuleChatModel(responder=lambda m, k: "one two three", model_name="m", callbacks=[budget]).stream("q")
    next(stream)
    stream.close()  # type: ignore[attr-defined]
    assert budget.spent_usd == pytest.approx(0.101)


def test_bug_reply_without_usage_was_free() -> None:
    # Some providers send no usage with a streamed reply. Unknown cost was booked as zero.
    budget = CostBudget(limit_usd=1.0, prices={"m": Price(1.0, 1.0)}, max_output_tokens=100)
    budget.on_chat_model_start({}, [[HumanMessage("a b")]], run_id=(run := uuid4()), invocation_params={"model_name": "m"})
    budget.on_llm_end(LLMResult(generations=[[ChatGeneration(message=AIMessage("hi"))]]), run_id=run)
    assert budget.spent_usd == pytest.approx(0.102)


def test_bug_dated_model_name_in_the_reply_discarded_a_paid_answer() -> None:
    # Providers answer with a dated name ("m-2026-11-01"). Looking up its price raised after
    # the call had been paid for. The price of the requested model is known since the start.
    budget = CostBudget(limit_usd=1.0, prices={"m": Price(1.0, 1.0)})
    dated = lambda m, k: AIMessage("ok", response_metadata={"model_name": "m-2026-11-01"})  # noqa: E731
    assert RuleChatModel(responder=dated, model_name="m", callbacks=[budget]).invoke("q").text == "ok"
    assert budget.spent_usd > 0


def test_bug_citations_on_unanswerable_questions_did_not_count() -> None:
    # A chain that invents an answer with a source is wrong twice, but precision stayed at 1.0.
    cases = [EvalCase("a", "x#0", ("yes",)), EvalCase("b", None)]
    chain = RunnableLambda(lambda q: {"retrieved": ["x#0"], "citations": ["x#0"], "answer": "yes [x#0]", "unsupported_citations": []})
    assert evaluate(chain, cases)["citation_precision"] == 0.5


def test_bug_failed_retriever_and_tool_looked_healthy_in_the_run_tree() -> None:
    class Down(BaseRetriever):
        def _get_relevant_documents(self, query: str, *, run_manager: Any) -> list[Document]:
            raise ConnectionError("index offline")

    @tool
    def broken() -> str:
        """Always fails."""
        raise ValueError("x")

    recorder = RunTreeRecorder()
    for step in (Down(), broken):
        with pytest.raises((ConnectionError, ValueError)):
            step.invoke({} if step is broken else "q", config={"callbacks": [recorder]})
    assert recorder.tree() == ["retriever:Down !ConnectionError", "tool:broken !ValueError"]


def test_bug_history_budget_ignored_tool_arguments() -> None:
    # A call with a long argument counted as 3 tokens, so the "trimmed" history was still too long.
    call = AIMessage("", tool_calls=[_call("search", {"query": "word " * 200})])
    assert history_tokens([call]) > 200
