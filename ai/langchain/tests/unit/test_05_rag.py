"""Unit tests for lesson 05: loaders, splitters, embeddings, in-memory store, cited answers.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

import pytest
from langchain_core.documents import Document
from langchain_core.embeddings import DeterministicFakeEmbedding

from lc_fakes import ABSTAIN, KeywordEmbeddings, RuleChatModel, count_tokens, grounded_answer_responder
from lc_fakes.corpus import HANDBOOK_DIR
from lc_rag.chain import cited_answer_chain, format_context, verify
from lc_rag.indexing import async_driver_url, handbook_chunks, memory_store, stable_uuid
from lc_rag.loaders import MarkdownFolderLoader
from lc_rag.splitting import hard_token_windows, markdown_sections, recursive_char_split, token_aware_split

pytestmark = pytest.mark.unit


@pytest.fixture(scope="module")
def docs() -> list[Document]:
    return list(MarkdownFolderLoader(HANDBOOK_DIR).lazy_load())


@pytest.fixture(scope="module")
def store():  # type: ignore[no-untyped-def]
    return memory_store(handbook_chunks(), KeywordEmbeddings())


def test_loader_is_lazy_sorted_and_adds_metadata(docs: list[Document]) -> None:
    assert len(docs) == 8
    assert [d.metadata["source"] for d in docs] == sorted(d.metadata["source"] for d in docs)
    assert docs[-1].metadata == {"doc_id": "refunds", "source": "refunds.md", "title": "Refund policy"}


def test_loader_strips_html_comments(tmp_path) -> None:  # type: ignore[no-untyped-def]
    (tmp_path / "page.md").write_text("# Page\n<!-- editor note -->\n\n## A\nBody <!-- inline --> text.\n", encoding="utf-8")
    (doc,) = MarkdownFolderLoader(tmp_path).lazy_load()
    assert "<!--" not in doc.page_content
    assert doc.metadata["title"] == "Page"
    assert all("Author" not in d.page_content for d in MarkdownFolderLoader(HANDBOOK_DIR).lazy_load())


def test_recursive_split_respects_size_and_records_offsets(docs: list[Document]) -> None:
    refunds = docs[-1]
    chunks = recursive_char_split([refunds], chunk_size=160, overlap=30)
    assert all(len(c.page_content) <= 160 for c in chunks)
    for chunk in chunks:
        start = chunk.metadata["start_index"]
        assert refunds.page_content[start : start + len(chunk.page_content)] == chunk.page_content


def test_token_aware_split_respects_token_budget(docs: list[Document]) -> None:
    chunks = token_aware_split(docs, max_tokens=40, overlap=8)
    assert all(count_tokens(c.page_content) <= 40 for c in chunks)


def test_hard_token_windows_overlap() -> None:
    windows = hard_token_windows("a b c d e f g h i j", tokens_per_chunk=4, overlap=1)
    assert windows == ["a b c d", "d e f g", "g h i j"]


def test_markdown_sections_have_stable_ids_and_headings(docs: list[Document]) -> None:
    chunks = markdown_sections(docs)
    assert len(chunks) == 24
    assert len({c.id for c in chunks}) == 24
    refund_1 = next(c for c in chunks if c.id == "refunds#1")
    assert refund_1.page_content.startswith("Refund policy - Processing: Approved refunds")
    assert refund_1.metadata["section"] == "Processing"


def test_keyword_embeddings_are_normalised_and_deterministic() -> None:
    emb = KeywordEmbeddings()
    a, b = emb.embed_query("refund approval"), emb.embed_documents(["refund approval"])[0]
    assert a == b
    assert math.isclose(sum(v * v for v in a), 1.0)
    assert any(emb.embed_query("the and of"))  # stop words only: still a usable vector


def test_keyword_embeddings_ignore_digit_tokens() -> None:
    emb = KeywordEmbeddings()
    assert emb.embed_query("error 429") == emb.embed_query("error")


def test_keyword_embeddings_keep_meaning_random_ones_do_not(store) -> None:  # type: ignore[no-untyped-def]
    query = "refund approval by a manager"
    assert store.similarity_search(query, k=1)[0].id == "refunds#1"
    random_store = memory_store(handbook_chunks(), DeterministicFakeEmbedding(size=64))
    assert not random_store.similarity_search(query, k=3)[0].id.startswith("refunds")


def test_in_memory_scores_are_similarities_higher_is_better(store) -> None:  # type: ignore[no-untyped-def]
    scores = [s for _, s in store.similarity_search_with_score("refund approval by a manager", k=3)]
    assert scores == sorted(scores, reverse=True)


def test_in_memory_filter_is_a_callable(store) -> None:  # type: ignore[no-untyped-def]
    hits = store.similarity_search("days", k=5, filter=lambda d: d.metadata["doc_id"] == "data-retention")
    assert {d.metadata["doc_id"] for d in hits} == {"data-retention"}


def test_reindexing_with_stable_ids_does_not_duplicate() -> None:
    chunks = handbook_chunks()
    store = memory_store(chunks, KeywordEmbeddings())
    store.add_documents(chunks, ids=[c.metadata["chunk_id"] for c in chunks])
    assert len(store.store) == 24


def test_stable_uuid_is_deterministic() -> None:
    assert stable_uuid("refunds#1") == stable_uuid("refunds#1") != stable_uuid("refunds#2")


@pytest.mark.parametrize(
    ("url", "expected"),
    [
        ("postgresql://postgres@localhost:5432/ai", "postgresql+psycopg://postgres@localhost:5432/ai"),
        ("postgres://u:p@h/db", "postgresql+psycopg://u:p@h/db"),
        ("postgresql+psycopg://h/db", "postgresql+psycopg://h/db"),
    ],
)
def test_async_driver_url(url: str, expected: str) -> None:
    assert async_driver_url(url) == expected


def test_async_driver_url_rejects_other_databases() -> None:
    with pytest.raises(ValueError):
        async_driver_url("mysql://h/db")


def test_context_format_puts_ids_first() -> None:
    docs = [Document(page_content="text a", metadata={"chunk_id": "x#0"}), Document(page_content="text b", id="y#1")]
    assert format_context(docs) == "[x#0] text a\n[y#1] text b"


def test_cited_answer_chain_answers_and_cites(store) -> None:  # type: ignore[no-untyped-def]
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), RuleChatModel(responder=grounded_answer_responder))
    result = chain.invoke("What is the time to live for cached catalog entries?")
    assert result["citations"] == ["caching#0"]
    assert "5 minutes" in result["answer"]
    assert result["unsupported_citations"] == []
    assert result["sources"] == ["caching.md"]


def test_chain_abstains_when_context_is_irrelevant(store) -> None:  # type: ignore[no-untyped-def]
    chain = cited_answer_chain(store.as_retriever(search_kwargs={"k": 3}), RuleChatModel(responder=grounded_answer_responder))
    result = chain.invoke("What is the office wifi password?")
    assert result["answer"] == ABSTAIN
    assert result["citations"] == []


def test_verify_flags_citations_that_were_not_retrieved() -> None:
    state = {
        "question": "q",
        "answer": "Made up [refunds#9] and real [caching#0].",
        "docs": [Document(page_content="t", id="caching#0", metadata={"chunk_id": "caching#0", "source": "caching.md"})],
    }
    result = verify(state)
    assert result["citations"] == ["refunds#9", "caching#0"]
    assert result["unsupported_citations"] == ["refunds#9"]
    assert result["sources"] == ["caching.md"]
