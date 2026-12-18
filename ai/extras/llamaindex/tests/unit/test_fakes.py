"""Unit tests for the labelled stand-ins in fakes.py.

Author: Animesh Kumar Dubey
"""

import math

import pytest
from llama_index.core.prompts.default_prompts import DEFAULT_CHOICE_SELECT_PROMPT, DEFAULT_TEXT_QA_PROMPT

from fakes import HashingEmbedding, RuleLLM, words

pytestmark = pytest.mark.unit


def cosine(a, b):
    return sum(x * y for x, y in zip(a, b))


def test_embedding_is_normalised_and_deterministic():
    emb = HashingEmbedding()
    v = emb.get_text_embedding("Refunds are issued within 30 days")
    assert len(v) == 256
    assert math.isclose(sum(x * x for x in v), 1.0)
    assert v == HashingEmbedding().get_text_embedding("Refunds are issued within 30 days")


def test_shared_words_mean_higher_similarity():
    emb = HashingEmbedding()
    q = emb.get_query_embedding("refund for a duplicate charge")
    near = emb.get_text_embedding("A duplicate charge is always refunded in full")
    far = emb.get_text_embedding("Reset links expire after one hour")
    assert cosine(q, near) > cosine(q, far)


def test_words_drop_stopwords_and_fold_plurals():
    assert words("The invoices of the customers") == ["invoice", "customer"]
    assert words("access") == ["access"]


def test_empty_text_embeds_to_a_zero_vector_not_nan():
    assert set(HashingEmbedding(dim=16).get_text_embedding("the of and")) == {0.0}


def test_rule_llm_answers_the_default_qa_prompt_extractively():
    llm = RuleLLM()
    prompt = DEFAULT_TEXT_QA_PROMPT.format(context_str="team: ops\nInvoices go out monthly. Refunds take 5 days.", query_str="How long do refunds take?")
    assert llm.complete(prompt).text == "Refunds take 5 days."
    assert llm.skills_used() == ["qa"]


def test_rule_llm_scores_documents_for_the_default_rerank_prompt():
    llm = RuleLLM()
    context = "Document 1:\nOutage runbook steps\n\nDocument 2:\nRefund policy for duplicate charges"
    out = llm.complete(DEFAULT_CHOICE_SELECT_PROMPT.format(context_str=context, query_str="duplicate charge refund")).text
    assert out == "Doc: 2, Relevance: 6"


def test_rule_llm_says_so_when_nothing_matches():
    llm = RuleLLM()
    prompt = DEFAULT_TEXT_QA_PROMPT.format(context_str="Invoices go out monthly.", query_str="What colour is the logo?")
    assert llm.complete(prompt).text == "The context does not answer this."
    assert llm.complete("free text").text == "I do not know."
    assert llm.skills_used() == ["qa", "unknown"]
