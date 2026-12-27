"""A small offline evaluation of the lesson 05 RAG chain.

Author: Animesh Kumar Dubey

Unit tests say "the code does what I wrote"; an evaluation says "the system answers well
enough". Keep a fixed set of questions with known answers, run the chain, compute metrics,
compare configurations, and fail CI if a metric drops below a floor. Offline and deterministic
here (fake models), so it can gate every commit; with a real model, run it nightly and compare
against the last accepted report, since real outputs vary.

Metrics (each in 0..1):

* ``retrieval_hit_rate``: the expected chunk was retrieved (recall at k).
* ``mrr``: mean reciprocal rank of the expected chunk (1 = always first).
* ``answer_accuracy``: the answer contains every required fact; for unanswerable questions,
  the chain abstained.
* ``citation_precision``: cited chunks that are the expected one, over all citations.
* ``unsupported_citation_rate``: answers citing something that was not retrieved.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any

from langchain_core.runnables import Runnable

from lc_fakes import ABSTAIN


@dataclass(frozen=True)
class EvalCase:
    question: str
    expected_chunk: str | None  # None: the handbook does not answer it, the chain must abstain
    must_include: tuple[str, ...] = ()


#: Ten questions over the handbook: plain wording, paraphrases, exact tokens, and two the
#: handbook cannot answer. Change it deliberately: every edit moves the baseline.
DATASET: tuple[EvalCase, ...] = (
    EvalCase("How many business days until an approved refund is paid?", "refunds#1", ("5 business days",)),
    EvalCase("Can digital gift cards be refunded?", "refunds#0", ("never refundable",)),
    EvalCase("How many days until I get my money back?", "refunds#1", ("5 business days",)),
    EvalCase("When is the deploy freeze?", "deployments#0", ("20 December",)),
    EvalCase("Which command rolls back a deploy?", "deployments#2", ("deployctl rollback",)),
    EvalCase("How quickly must the on-call engineer acknowledge a SEV1 page?", "incidents#1", ("5 minutes",)),
    EvalCase("How many requests per second does the public API allow?", "rate-limits#0", ("100 requests",)),
    EvalCase("How long are payment records retained?", "data-retention#1", ("7 years",)),
    EvalCase("What is the office wifi password?", None),
    EvalCase("Which pizza place caters the offsite?", None),
)


@dataclass(frozen=True)
class CaseResult:
    question: str
    retrieved: list[str]
    citations: list[str]
    answer: str
    hit: bool
    reciprocal_rank: float
    correct: bool
    unsupported: bool


def score_case(case: EvalCase, output: dict[str, Any]) -> CaseResult:
    retrieved = list(output["retrieved"])
    answer = output["answer"]
    if case.expected_chunk is None:
        hit, rr, correct = True, 1.0, answer == ABSTAIN
    else:
        hit = case.expected_chunk in retrieved
        rr = 1.0 / (retrieved.index(case.expected_chunk) + 1) if hit else 0.0
        correct = answer != ABSTAIN and all(fact.lower() in answer.lower() for fact in case.must_include)
    return CaseResult(case.question, retrieved, list(output["citations"]), answer, hit, rr, correct, bool(output["unsupported_citations"]))


def evaluate(chain: Runnable[str, dict[str, Any]], dataset: Sequence[EvalCase] = DATASET) -> dict[str, Any]:
    """Run the chain over the dataset (as one batch) and aggregate the metrics."""
    outputs = chain.batch([case.question for case in dataset])
    results = [score_case(case, out) for case, out in zip(dataset, outputs, strict=True)]
    answerable = [(c, r) for c, r in zip(dataset, results, strict=True) if c.expected_chunk is not None]
    # All cases: a source given for a question the handbook cannot answer is a wrong citation.
    citations = [(c, cited) for c, r in zip(dataset, results, strict=True) for cited in r.citations]
    n = len(results)
    return {
        "cases": n,
        "retrieval_hit_rate": round(sum(r.hit for _, r in answerable) / len(answerable), 3),
        "mrr": round(sum(r.reciprocal_rank for _, r in answerable) / len(answerable), 3),
        "answer_accuracy": round(sum(r.correct for r in results) / n, 3),
        "citation_precision": round(sum(cited == c.expected_chunk for c, cited in citations) / len(citations), 3) if citations else 0.0,
        "unsupported_citation_rate": round(sum(r.unsupported for r in results) / n, 3),
        "failures": [r.question for r in results if not r.correct],
    }


#: The floor CI enforces. Raise it when the system improves; never lower it to make CI green.
QUALITY_FLOOR = {"retrieval_hit_rate": 0.85, "answer_accuracy": 0.85, "citation_precision": 0.85}


def below_floor(report: dict[str, Any], floor: dict[str, float] = QUALITY_FLOOR) -> list[str]:
    return [f"{metric}={report[metric]} < {minimum}" for metric, minimum in floor.items() if report[metric] < minimum]
