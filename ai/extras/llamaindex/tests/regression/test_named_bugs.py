"""Named regressions: each test pins one behaviour that bit someone once.

Author: Animesh Kumar Dubey
"""

import subprocess
import sys
from pathlib import Path

import pytest
from llama_index.core.response_synthesizers import ResponseMode, get_response_synthesizer

from corpus import handbook_documents
from fakes import RuleLLM
from indexes import synthesizer
from ingestion import build_pipeline

pytestmark = pytest.mark.regression
ROOT = Path(__file__).resolve().parents[2]


def test_bug_no_text_synthesizer_ignores_the_llm_argument():
    """get_response_synthesizer(llm=..., response_mode=NO_TEXT) drops llm and resolves
    Settings.llm (OpenAI by default). Offline that is an ImportError; with the OpenAI
    integration installed it would be a real client."""
    llm = RuleLLM()
    try:
        broken = get_response_synthesizer(llm=llm, response_mode=ResponseMode.NO_TEXT)
    except ImportError:
        pass
    else:  # only when llama-index-llms-openai is installed
        assert broken._llm is not llm
    assert synthesizer(llm, ResponseMode.NO_TEXT)._llm is llm


def test_bug_python_hash_is_salted_so_the_fake_embedding_uses_blake2b():
    code = "from fakes import HashingEmbedding; print(HashingEmbedding(dim=32).get_text_embedding('refund window'))"
    outputs = {
        subprocess.run([sys.executable, "-c", code], cwd=ROOT, env={"PYTHONHASHSEED": seed}, capture_output=True, text=True, check=True).stdout
        for seed in ("1", "2")
    }
    assert len(outputs) == 1


def test_bug_upserts_without_a_vector_store_silently_fall_back():
    from llama_index.core.ingestion import DocstoreStrategy, IngestionPipeline

    pipeline = IngestionPipeline(transformations=build_pipeline().transformations, docstore=build_pipeline().docstore, docstore_strategy=DocstoreStrategy.UPSERTS)
    with pytest.warns(UserWarning, match="falling back to 'duplicates_only'"):
        pipeline.run(documents=handbook_documents())
    assert build_pipeline().docstore_strategy == DocstoreStrategy.DUPLICATES_ONLY  # lesson code says it explicitly


def test_bug_keyword_postprocessor_needs_spacy():
    """It builds fine and fails only on first use, in production, unless spaCy is installed."""
    from llama_index.core.postprocessor import KeywordNodePostprocessor
    from llama_index.core.schema import NodeWithScore, TextNode

    processor = KeywordNodePostprocessor(exclude_keywords=["x"])
    with pytest.raises(ImportError, match="pip install spacy"):
        processor.postprocess_nodes([NodeWithScore(node=TextNode(text="a"), score=1.0)])


def test_bug_metadata_warning_goes_to_stdout_not_logging(capsys):
    from llama_index.core.node_parser import SentenceSplitter

    SentenceSplitter(chunk_size=40, chunk_overlap=0).get_nodes_from_documents(handbook_documents(["ops/sla.md"]))
    assert "Metadata length" in capsys.readouterr().out


def test_bug_default_settings_never_fall_back_silently():
    """Without llama-index-llms-openai, touching Settings.llm fails loudly; tests rely on it."""
    from llama_index.core import Settings

    with pytest.raises(ImportError):
        _ = Settings.llm


def test_bug_rerank_drops_nodes_the_llm_does_not_mention():
    from llama_index.core.postprocessor import LLMRerank
    from llama_index.core.schema import NodeWithScore, QueryBundle, TextNode

    nodes = [NodeWithScore(node=TextNode(text=t), score=0.5) for t in ["refund policy", "outage runbook", "refund for duplicate charge"]]
    kept = LLMRerank(llm=RuleLLM(), top_n=3).postprocess_nodes(nodes, query_bundle=QueryBundle("duplicate charge refund"))
    assert [n.node.get_content() for n in kept] == ["refund for duplicate charge", "refund policy"]


def test_bug_markdown_parser_id_func_collides_across_sections():
    """MarkdownNodeParser passes i == 0 for every section, so an id_func built from
    (parent id, i) gives every section of a document the same id. In a vector store
    the sections then overwrite each other. The lesson renumbers ids afterwards."""
    from llama_index.core.node_parser import MarkdownNodeParser

    from corpus import stable_node_id
    from ingestion import StableIds

    sections = MarkdownNodeParser(id_func=stable_node_id).get_nodes_from_documents(handbook_documents(["billing/refunds.md"]))
    assert [n.node_id for n in sections] == ["billing/refunds.md#0", "billing/refunds.md#0"]
    fixed = StableIds()(MarkdownNodeParser().get_nodes_from_documents(handbook_documents(["billing/refunds.md"])))
    assert [n.node_id for n in fixed] == ["billing/refunds.md#0", "billing/refunds.md#1"]


def test_bug_random_node_ids_make_score_ties_flip_between_runs():
    """Nodes with equal scores are ordered by node id; random ids can shuffle them.
    With stable ids the order of the tied tail is the same on every build."""
    from llama_index.core import VectorStoreIndex
    from llama_index.core.node_parser import SentenceSplitter

    from corpus import stable_node_id
    from fakes import HashingEmbedding

    def tail_order():
        splitter = SentenceSplitter(chunk_size=128, chunk_overlap=16, id_func=stable_node_id)
        index = VectorStoreIndex.from_documents(handbook_documents(), embed_model=HashingEmbedding(), transformations=[splitter])
        results = index.as_retriever(similarity_top_k=6).retrieve("When do reset links expire?")
        assert results[1].score == results[2].score == 0.0  # a real tie
        return tuple(r.node.node_id for r in results[1:])

    assert len({tail_order() for _ in range(5)}) == 1
