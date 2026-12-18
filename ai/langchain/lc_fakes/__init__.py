"""Offline stand-ins shared by every LangChain lesson (no API keys, no network).

Author: Animesh Kumar Dubey

* :mod:`lc_fakes.chat` - ``ToolCallingFakeChatModel`` (LangChain's ``GenericFakeChatModel`` plus
  ``bind_tools``) and ``RuleChatModel`` (reply computed from the input).
* :mod:`lc_fakes.embeddings` - ``KeywordEmbeddings``, a deterministic embedding that keeps
  word overlap, for retrieval tests where LangChain's ``DeterministicFakeEmbedding`` is too random.
* :mod:`lc_fakes.responders` - grounded answering and query rewriting for RAG lessons.
* :mod:`lc_fakes.tokens` - a deterministic token counter.
* :mod:`lc_fakes.corpus` - the small engineering handbook every RAG lesson indexes.
"""

from lc_fakes.chat import RuleChatModel, ToolCallingFakeChatModel, echo_responder, last_human_text, with_usage
from lc_fakes.embeddings import KeywordEmbeddings, content_words
from lc_fakes.responders import ABSTAIN, grounded_answer_responder, query_rewrite_responder
from lc_fakes.tokens import count_tokens, tokenize

__all__ = [
    "ABSTAIN",
    "KeywordEmbeddings",
    "RuleChatModel",
    "ToolCallingFakeChatModel",
    "content_words",
    "count_tokens",
    "echo_responder",
    "grounded_answer_responder",
    "last_human_text",
    "query_rewrite_responder",
    "tokenize",
    "with_usage",
]
