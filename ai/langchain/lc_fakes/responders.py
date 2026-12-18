"""Responder functions for :class:`lc_fakes.chat.RuleChatModel` (STAND-INS for real LLM behaviour).

Author: Animesh Kumar Dubey

Each function plays one job an LLM does in a RAG system, deterministically:

* :func:`grounded_answer_responder` answers only from the context block it is given and cites
  the chunk id, or says it does not know. It is an extractive "model": it returns the context
  sentence that shares the most content words with the question (after mapping known
  paraphrases, its "world knowledge").
* :func:`query_rewrite_responder` writes alternative phrasings of a question, the way a
  multi-query retriever asks an LLM to. Its "world knowledge" is a small synonym table.

The prompt contracts (``Context:`` / ``[id] text`` / ``Question:``) are the ones the lessons'
prompt templates produce, so the fake and the prompt are tested together.
"""

from __future__ import annotations

import re
from typing import Any

from langchain_core.messages import BaseMessage

from lc_fakes.chat import last_human_text
from lc_fakes.embeddings import content_words

#: Returned when no context sentence is relevant enough. Tests and evaluations match on it.
ABSTAIN = "I don't know based on the provided context."

_CHUNK = re.compile(r"^\[([^\]]+)\]\s+(.*?)(?=^\[[^\]]+\]\s|^Question:|\Z)", re.MULTILINE | re.DOTALL)
_QUESTION = re.compile(r"^Question:\s*(.+)$", re.MULTILINE)
_SENTENCE_END = re.compile(r"(?<=[.!?])\s+")
#: Chunks start with "Title - Section: "; the heading helps retrieval but is not part of an answer.
_HEADING = re.compile(r"^[^:\n]{1,80}? - [^:\n]{1,80}?: ")


def parse_context(prompt: str) -> list[tuple[str, str]]:
    """``[(chunk_id, text), ...]`` from a prompt's context block, in prompt order."""
    return [(m.group(1), " ".join(m.group(2).split())) for m in _CHUNK.finditer(prompt)]


def parse_question(prompt: str) -> str:
    match = _QUESTION.search(prompt)
    return match.group(1).strip() if match else prompt.strip()


def best_sentence(question: str, chunks: list[tuple[str, str]], min_overlap: int = 2) -> tuple[str, str] | None:
    """The (chunk_id, sentence) with the largest content-word overlap; ties keep context order."""
    wanted = set(content_words(question))
    best: tuple[int, str, str] | None = None
    for chunk_id, text in chunks:
        for sentence in _SENTENCE_END.split(_HEADING.sub("", text)):
            overlap = len(wanted & set(content_words(sentence)))
            if overlap >= min_overlap and (best is None or overlap > best[0]):
                best = (overlap, chunk_id, sentence.strip())
    return (best[1], best[2]) if best else None


def grounded_answer_responder(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    """Answer from context with a ``[chunk_id]`` citation, or abstain.

    Like a real model it understands paraphrases ("money back" means "refund", via
    :func:`rewrite`), but it can only answer from the context it was given.
    """
    prompt = last_human_text(messages)
    found = best_sentence(rewrite(parse_question(prompt)), parse_context(prompt))
    if found is None:
        return ABSTAIN
    chunk_id, sentence = found
    return f"{sentence} [{chunk_id}]"


#: The rewriter's "world knowledge": phrase -> the words the handbook actually uses.
SYNONYMS: dict[str, str] = {
    "money back": "refund",
    "reimburse": "refund",
    "ship": "deploy",
    "release": "deploy",
    "outage": "incident",
    "pager": "on-call",
    "throttle": "rate limit",
    "too many requests": "throttled request 429",
    "forget": "erase",
    "wipe": "erase",
    "sudo": "break glass",
    "stale": "time to live",
}


def rewrite(question: str) -> str:
    """Replace known phrases with the handbook's vocabulary (case-insensitive)."""
    text = question
    for phrase, replacement in SYNONYMS.items():
        text = re.sub(rf"\b{re.escape(phrase)}\b", replacement, text, flags=re.IGNORECASE)
    return text


def query_rewrite_responder(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    """Three alternative phrasings, one per line, as multi-query prompts ask for."""
    question = parse_question(last_human_text(messages))
    rewritten = rewrite(question)
    keywords = " ".join(content_words(rewritten))
    return "\n".join([rewritten, keywords, f"policy for {keywords}"])
