"""Integration: lessons working together in memory (no database needed).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging

import pytest
from langchain.messages import AIMessage
from langchain_core.caches import InMemoryCache
from langchain_core.callbacks import get_usage_metadata_callback
from langchain_core.runnables import RunnableLambda

from lc_cost.budget import BudgetExceeded, CostBudget, Price
from lc_cost.rate_limit import limiter, virtual_time
from lc_fakes import ABSTAIN, KeywordEmbeddings, RuleChatModel, ToolCallingFakeChatModel, grounded_answer_responder, query_rewrite_responder
from lc_lcel.lcel import with_backup
from lc_lcel.fakes import Flaky
from lc_models.callbacks import ModelCallRecorder
from lc_rag.chain import cited_answer_chain
from lc_rag.indexing import handbook_chunks, memory_store
from lc_retrieval.hybrid import BM25Retriever, HybridRetriever
from lc_retrieval.multi_query import MultiQueryRetriever, query_generator
from lc_retrieval.rerank import LexicalReranker, RerankingRetriever
from lc_structured.fakes import triage_tool_call
from lc_structured.structured import triage_with_tools
from lc_testing.evaluation import below_floor, evaluate
from lc_testing.tracing import RunTreeRecorder
from lc_tools.executor import run_with_tools
from lc_tools.fakes import support_agent_responder
from lc_tools.tools import TOOLS

pytestmark = pytest.mark.integration

#: How far the 0.25 dollar budget gets through the question list (each call is reserved up front).
ANSWERED_WITHIN_BUDGET = [["deployments#0"], ["data-retention#1"]]

PRICES = {"answer-model": Price(0.5, 1.5), "rewrite-model": Price(0.1, 0.2)}


@pytest.fixture(scope="module")
def store():  # type: ignore[no-untyped-def]
    return memory_store(handbook_chunks(), KeywordEmbeddings())


def advanced_chain(store, answerer, rewriter):  # type: ignore[no-untyped-def]
    """05 chain on top of 06 retrieval: multi-query over hybrid, then rerank."""
    chunks = handbook_chunks()
    hybrid = HybridRetriever(retrievers=[BM25Retriever(docs=chunks, k=4), store.as_retriever(search_kwargs={"k": 4})], k=4)
    multi = MultiQueryRetriever(base=hybrid, generator=query_generator(rewriter))
    return cited_answer_chain(RerankingRetriever(base=multi, reranker=LexicalReranker(top_n=3)), answerer)


def test_advanced_rag_answers_with_budget_usage_and_trace(store) -> None:  # type: ignore[no-untyped-def]
    budget = CostBudget(limit_usd=1.0, prices=PRICES)
    answerer = RuleChatModel(responder=grounded_answer_responder, model_name="answer-model", callbacks=[budget])
    rewriter = RuleChatModel(responder=query_rewrite_responder, model_name="rewrite-model", callbacks=[budget])
    recorder = RunTreeRecorder()
    with get_usage_metadata_callback() as usage:
        result = advanced_chain(store, answerer, rewriter).invoke(
            "How many days until I get my money back?", config={"callbacks": [recorder]}
        )
    assert result["citations"] == ["refunds#1"]
    assert "5 business days" in result["answer"]
    assert result["unsupported_citations"] == []
    assert set(usage.usage_metadata) == {"answer-model", "rewrite-model"}
    assert budget.calls == 2 and 0 < budget.spent_usd < 1.0
    assert recorder.count("llm") == 2
    assert recorder.count("retriever", "MultiQueryRetriever") == 1
    assert recorder.count("retriever", "BM25Retriever") == 4  # original question + 3 rewrites


def test_budget_stops_a_question_loop_part_way(store) -> None:  # type: ignore[no-untyped-def]
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.CRITICAL)
    budget = CostBudget(limit_usd=0.25, prices=PRICES, max_output_tokens=20)
    answerer = RuleChatModel(responder=grounded_answer_responder, model_name="answer-model", callbacks=[budget])
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), answerer)
    questions = ["When is the deploy freeze?", "How long are payment records retained?", "Which command rolls back a deploy?"] * 3
    answered = []
    with pytest.raises(BudgetExceeded):
        for question in questions:
            answered.append(chain.invoke(question)["citations"])
    assert answered == ANSWERED_WITHIN_BUDGET
    assert budget.spent_usd <= budget.limit_usd


def test_evaluation_gate_on_the_in_memory_index(store) -> None:  # type: ignore[no-untyped-def]
    answerer = RuleChatModel(responder=grounded_answer_responder)
    good = evaluate(cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), answerer))
    stingy = evaluate(cited_answer_chain(store.as_retriever(search_kwargs={"k": 1}), answerer))
    assert below_floor(good) == []
    assert below_floor(stingy) != []


def test_cache_stampede_then_warm_hits(store) -> None:  # type: ignore[no-untyped-def]
    answerer = RuleChatModel(responder=grounded_answer_responder, cache=InMemoryCache())
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), answerer)
    first = chain.batch(["When is the deploy freeze?"] * 3 + ["Which command rolls back a deploy?"])
    assert answerer.calls <= 4  # concurrent identical misses may all reach the model ...
    chain.batch(["When is the deploy freeze?", "Which command rolls back a deploy?"])
    calls_after_warm = answerer.calls
    chain.invoke("When is the deploy freeze?")
    assert answerer.calls == calls_after_warm  # ... but once warm, every repeat is a hit
    assert len({r["answer"] for r in first[:3]}) == 1


def test_rate_limited_answerer_inside_the_chain(store) -> None:  # type: ignore[no-untyped-def]
    with virtual_time() as clock:
        answerer = RuleChatModel(responder=grounded_answer_responder, rate_limiter=limiter(requests_per_second=2))
        chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), answerer)
        for question in ("When is the deploy freeze?", "How long are payment records retained?"):
            chain.invoke(question)
    assert clock.now == 1.0  # 0.5 s per call at 2 rps, first call included


@pytest.mark.asyncio
async def test_streaming_events_through_the_rag_chain(store) -> None:  # type: ignore[no-untyped-def]
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 2}), RuleChatModel(responder=grounded_answer_responder))
    kinds: list[str] = []
    tokens: list[str] = []
    async for event in chain.astream_events("When is the deploy freeze?", version="v2"):
        kinds.append(event["event"])
        if event["event"] == "on_chat_model_stream":
            tokens.append(event["data"]["chunk"].text)
    assert "on_retriever_end" in kinds
    assert "".join(tokens).endswith("[deployments#0]")


def test_structured_triage_routes_billing_tickets_to_the_tool_loop() -> None:
    triage = triage_with_tools(
        ToolCallingFakeChatModel(
            messages=iter([AIMessage("", tool_calls=[triage_tool_call({"category": "billing", "priority": 2, "summary": "refund", "order_id": 42})])])
        )
    )
    agent = RuleChatModel(responder=support_agent_responder)

    def handle(ticket: str) -> str:
        triaged = triage.invoke({"ticket": ticket})
        if triaged.category != "billing":
            return "routed to the general queue"
        return run_with_tools(agent, TOOLS, f"Please refund 20 dollars on order {triaged.order_id}", user_id="u1").answer

    assert RunnableLambda(handle).invoke("I want 20 dollars back on order 42") == "Here is what I found. refund_order: refunded 20.00 on order 42 (damaged)"


def test_answer_model_fallback_inside_the_rag_chain(store) -> None:  # type: ignore[no-untyped-def]
    primary_down = Flaky(failures=99)
    primary = RuleChatModel(responder=primary_down, model_name="primary")
    backup = RuleChatModel(responder=grounded_answer_responder, model_name="backup")
    recorder = ModelCallRecorder()
    resilient = with_backup(primary, backup, backoff=False)
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), resilient)  # type: ignore[arg-type]
    result = chain.invoke("When is the deploy freeze?", config={"callbacks": [recorder]})
    assert "20 December" in result["answer"]
    assert primary_down.attempts == 3
    assert recorder.events.count("error: TransientError") == 3


def test_unanswerable_question_abstains_end_to_end(store) -> None:  # type: ignore[no-untyped-def]
    answerer = RuleChatModel(responder=grounded_answer_responder)
    rewriter = RuleChatModel(responder=query_rewrite_responder)
    result = advanced_chain(store, answerer, rewriter).invoke("Which pizza place caters the offsite?")
    assert result["answer"] == ABSTAIN
    assert result["citations"] == []
