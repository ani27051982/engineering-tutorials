"""Deterministic stand-ins for an embedding model and an LLM (no network, no keys).

Author: Animesh Kumar Dubey

LlamaIndex ships ``MockEmbedding`` (the same vector for every text) and ``MockLLM``
(echoes the prompt). Both are fine for plumbing, useless for retrieval behaviour:
with a constant embedding every node ties. The two stand-ins below are clearly
labelled fakes that still behave enough like the real thing for meaningful tests.

* ``HashingEmbedding``: bag of words, feature-hashed into ``dim`` buckets with a
  stable hash (blake2b, never Python's salted ``hash``), L2 normalised. Texts that
  share words get high cosine similarity; unrelated texts score near zero.
* ``RuleLLM``: a ``CustomLLM`` that recognises LlamaIndex's own default prompt
  templates (question answering, refine, LLM rerank, single selector, sub-question
  generation) and answers each with a simple word-overlap rule. Every call is logged
  in ``RuleLLM.calls`` as ``(skill, prompt)`` so tests can see what was asked.
"""

from __future__ import annotations

import hashlib
import json
import math
import re
from typing import Any

from llama_index.core.base.embeddings.base import BaseEmbedding
from llama_index.core.base.llms.types import CompletionResponse, CompletionResponseGen, LLMMetadata
from llama_index.core.llms import CustomLLM
from llama_index.core.llms.callbacks import llm_completion_callback
from pydantic import Field, PrivateAttr

STOPWORDS = frozenset(
    """a an and are as at be by can do does for from has have how i if in is it its
    of on or our should the their this to was we what when where which who why will
    with you your after before than then there these they about into over must not""".split()
)
WORD = re.compile(r"[a-z0-9]+")


def words(text: str) -> list[str]:
    """Lower-case content words, with a crude plural fold (invoices -> invoice)."""
    out = []
    for word in WORD.findall(text.lower()):
        if word in STOPWORDS:
            continue
        if len(word) > 3 and word.endswith("s") and not word.endswith("ss"):
            word = word[:-1]
        out.append(word)
    return out


def overlap(query: str, text: str) -> int:
    return len(set(words(query)) & set(words(text)))


class HashingEmbedding(BaseEmbedding):
    """Stand-in embedding model: hashed bag of words, deterministic across processes."""

    dim: int = Field(default=256, gt=8)

    def __init__(self, dim: int = 256, **kwargs: Any) -> None:
        super().__init__(dim=dim, model_name=f"hashing-bow-{dim}", **kwargs)

    @classmethod
    def class_name(cls) -> str:
        return "HashingEmbedding"

    def _vector(self, text: str) -> list[float]:
        vector = [0.0] * self.dim
        for word in words(text):
            digest = hashlib.blake2b(word.encode(), digest_size=8).digest()
            bucket = int.from_bytes(digest[:4], "big") % self.dim
            sign = 1.0 if digest[4] & 1 else -1.0
            vector[bucket] += sign
        norm = math.sqrt(sum(v * v for v in vector)) or 1.0
        return [v / norm for v in vector]

    def _get_query_embedding(self, query: str) -> list[float]:
        return self._vector(query)

    def _get_text_embedding(self, text: str) -> list[float]:
        return self._vector(text)

    async def _aget_query_embedding(self, query: str) -> list[float]:
        return self._vector(query)


# ------------------------------------------------------------------------- LLM

_QA = re.compile(r"Context information is below\.\n-+\n(?P<context>.*)\n-+\n.*?Query: (?P<query>.*?)\nAnswer:", re.S)
_REFINE = re.compile(r"The original query is as follows: (?P<query>.*?)\nWe have provided an existing answer: (?P<answer>.*?)\n", re.S)
_RERANK = re.compile(r"Document (\d+):\n(.*?)(?=\nDocument \d+:\n|\nQuestion: )", re.S)
_RERANK_QUESTION = re.compile(r"Let's try this now:.*\nQuestion: (?P<query>.*?)\nAnswer:", re.S)
_SELECT = re.compile(r"Some choices are given below\..*?-+\n(?P<choices>.*?)\n-+\n.*?question: '(?P<query>.*)'", re.S)
_SUBQ = re.compile(r"# Example 2\n<Tools>\n```json\n(?P<tools>.*?)\n```\n\n<User Question>\n(?P<query>.*?)\n\n<Output>", re.S)


def _sentences(text: str) -> list[str]:
    """Candidate answer sentences from a QA context.

    Skips metadata lines (``team: ops``) and the ``Sub question:`` lines that the
    sub-question engine puts before each partial answer; keeps the answers."""
    out = []
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("Sub question:") or re.match(r"^[a-z_]+: \S+$", line):
            continue
        line = line.removeprefix("Response:").strip()
        out += [p.strip() for p in re.split(r"(?<=[.!?])\s+", line) if p.strip()]
    return out


class RuleLLM(CustomLLM):
    """Stand-in LLM: word-overlap rules behind LlamaIndex's real prompt templates."""

    model_name: str = "rule-llm"
    context_window: int = 8192
    num_output: int = 256
    _calls: list[tuple[str, str]] = PrivateAttr(default_factory=list)

    @property
    def metadata(self) -> LLMMetadata:
        return LLMMetadata(context_window=self.context_window, num_output=self.num_output, model_name=self.model_name)

    @property
    def calls(self) -> list[tuple[str, str]]:
        return self._calls

    def skills_used(self) -> list[str]:
        return [skill for skill, _ in self._calls]

    def _answer(self, prompt: str) -> tuple[str, str]:
        if m := _SUBQ.search(prompt):
            tools = json.loads(m["tools"])
            query = m["query"].strip()
            items = [
                {"sub_question": f"{query} ({name.replace('_', ' ')})", "tool_name": name}
                for name, description in tools.items()
                if overlap(query, f"{name.replace('_', ' ')} {description}")
            ]
            return "sub_question", "```json\n" + json.dumps({"items": items}) + "\n```"
        if m := _SELECT.search(prompt):
            choices = re.findall(r"\((\d+)\) (.*?)(?=\n\(\d+\) |\Z)", m["choices"], re.S)
            best = max(choices, key=lambda c: (overlap(m["query"], c[1]), -int(c[0])))
            return "select", json.dumps([{"choice": int(best[0]), "reason": "most words in common with the question"}])
        if "A list of documents is shown below" in prompt and (q := _RERANK_QUESTION.search(prompt)):
            tail = prompt[prompt.index("Let's try this now:") :]
            scored = [(int(n), overlap(q["query"], body)) for n, body in _RERANK.findall(tail + "\nQuestion: ")]
            ranked = sorted((s for s in scored if s[1] > 0), key=lambda s: (-s[1], s[0]))
            return "rerank", "\n".join(f"Doc: {n}, Relevance: {min(10, score * 2)}" for n, score in ranked)
        if m := _REFINE.search(prompt):
            return "refine", m["answer"].strip()
        if m := _QA.search(prompt):
            sentences = _sentences(m["context"])
            scored = [(overlap(m["query"], s), -i, s) for i, s in enumerate(sentences)]
            best = max(scored, default=(0, 0, ""))
            return "qa", best[2] if best[0] > 0 else "The context does not answer this."
        return "unknown", "I do not know."

    @llm_completion_callback()
    def complete(self, prompt: str, formatted: bool = False, **kwargs: Any) -> CompletionResponse:
        skill, text = self._answer(prompt)
        self._calls.append((skill, prompt))
        return CompletionResponse(text=text)

    @llm_completion_callback()
    def stream_complete(self, prompt: str, formatted: bool = False, **kwargs: Any) -> CompletionResponseGen:
        response = self.complete(prompt, formatted=formatted, **kwargs)
        so_far = ""
        for token in re.findall(r"\S+\s*", response.text):
            so_far += token
            yield CompletionResponse(text=so_far, delta=token)
