"""Lesson 03: prompt caching, and how to prove from usage fields that it worked.

Author: Animesh Kumar Dubey

Both providers cache a *prefix* of the request: any byte change before the cache
point makes everything after it a miss. The request builders below therefore put
the large, stable part first and the per-request part last.

* Anthropic is opt-in: ``cache_control: {"type": "ephemeral"}`` marks a breakpoint
  (at most 4 per request; render order is tools, then system, then messages). The
  SDK also accepts a top-level ``cache_control`` (automatic caching) that places a
  breakpoint on the last cacheable block and moves it as a conversation grows.
  Usage reports three disjoint input counts: ``input_tokens`` (after the last
  breakpoint), ``cache_creation_input_tokens`` (written), ``cache_read_input_tokens``.
* OpenAI caches long prompts automatically. ``prompt_cache_key`` routes requests that
  share a prefix to the same cache. Usage reports ``input_tokens`` as the *total*,
  with ``input_tokens_details.cached_tokens`` (read) and ``cache_write_tokens``
  inside it. Same idea, opposite bookkeeping: do not add the OpenAI numbers up.
"""

from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from typing import Any, Literal

import anthropic
import openai

from provider_models import ANTHROPIC_MODEL, OPENAI_MODEL

MAX_ANTHROPIC_BREAKPOINTS = 4

INSTRUCTIONS = (
    "You review contracts. Quote the clause number you rely on. "
    "If the contract does not answer the question, say so."
)


def contract_text(clauses: int = 60) -> str:
    """A deterministic stand-in for a long document (the thing worth caching)."""
    return "\n".join(
        f"Clause {i // 10 + 1}.{i % 10}: The parties agree to obligation number {i}, "
        f"performed in good faith and reviewed every {i % 12 + 1} months."
        for i in range(clauses)
    )


# ---------------------------------------------------------------- Anthropic


def anthropic_cached_request(
    document: str, question: str, *, ttl: Literal["5m", "1h"] = "5m"
) -> dict[str, Any]:
    """kwargs for ``client.messages.create``: one explicit breakpoint at the end of
    the system prompt. Because tools render before system, that one breakpoint
    caches tools + instructions + document together. The question stays after it."""
    marker: dict[str, Any] = {"type": "ephemeral"} if ttl == "5m" else {"type": "ephemeral", "ttl": "1h"}
    return {
        "model": ANTHROPIC_MODEL,
        "max_tokens": 512,
        "system": [
            {"type": "text", "text": INSTRUCTIONS},
            {"type": "text", "text": document, "cache_control": marker},
        ],
        "messages": [{"role": "user", "content": question}],
    }


def anthropic_conversation_request(document: str, history: list[dict[str, Any]]) -> dict[str, Any]:
    """For a growing conversation: the explicit breakpoint on the static prefix plus
    top-level automatic caching for the tail (it uses one of the 4 slots)."""
    request = anthropic_cached_request(document, "")
    request["messages"] = history
    request["cache_control"] = {"type": "ephemeral"}
    return request


def _markers(request: dict[str, Any]) -> list[dict[str, Any]]:
    """Every cache_control marker in render order (tools, system, messages, top level)."""
    found: list[dict[str, Any]] = []
    found += [t["cache_control"] for t in request.get("tools", []) if "cache_control" in t]
    system = request.get("system", [])
    if isinstance(system, list):
        found += [b["cache_control"] for b in system if "cache_control" in b]
    for message in request.get("messages", []):
        content = message.get("content")
        if isinstance(content, list):
            found += [b["cache_control"] for b in content if isinstance(b, dict) and "cache_control" in b]
    if "cache_control" in request:
        found.append(request["cache_control"])
    return found


def validate_breakpoints(request: dict[str, Any]) -> int:
    """Fail fast on what the API would reject with a 400: more than 4 breakpoints,
    or a 1-hour entry after a 5-minute one (longer TTLs must come first)."""
    markers = _markers(request)
    if len(markers) > MAX_ANTHROPIC_BREAKPOINTS:
        raise ValueError(f"{len(markers)} cache breakpoints; the API allows {MAX_ANTHROPIC_BREAKPOINTS}")
    seen_short = False
    for marker in markers:
        ttl = marker.get("ttl", "5m")
        if ttl == "1h" and seen_short:
            raise ValueError("a 1h cache breakpoint cannot follow a 5m one")
        seen_short = seen_short or ttl == "5m"
    return len(markers)


@dataclass(frozen=True)
class CacheReport:
    """Input tokens split three ways, plus what they cost in 'uncached token' units."""

    uncached: int
    written: int
    read: int

    @property
    def total_input(self) -> int:
        return self.uncached + self.written + self.read

    @property
    def hit_ratio(self) -> float:
        return round(self.read / self.total_input, 4) if self.total_input else 0.0

    def billed_equivalent(self, *, write_multiplier: float = 1.25, read_multiplier: float = 0.1) -> float:
        """Cost in units of one uncached input token. 1.25x write / 0.1x read are the
        standard Anthropic 5-minute multipliers (1h writes are 2x). Some models read cheaper:
        claude-sonnet-5-5, the model of this lesson, at 0.05x. Pass the numbers from the
        current pricing page for your model."""
        return round(self.uncached + self.written * write_multiplier + self.read * read_multiplier, 2)


def anthropic_cache_report(usage: anthropic.types.Usage) -> CacheReport:
    # The cache fields are Optional: None means "not reported", treat it as 0.
    return CacheReport(
        uncached=usage.input_tokens,
        written=usage.cache_creation_input_tokens or 0,
        read=usage.cache_read_input_tokens or 0,
    )


# ---------------------------------------------------------------- OpenAI


def openai_cached_request(document: str, question: str, *, cache_key: str) -> dict[str, Any]:
    """kwargs for ``client.responses.create``. Caching is automatic for long prompts;
    the job here is ordering (stable instructions and document first, question last)
    and a ``prompt_cache_key`` shared by requests with the same prefix."""
    return {
        "model": OPENAI_MODEL,
        "instructions": INSTRUCTIONS,
        "input": [
            {
                "role": "user",
                "content": [
                    {"type": "input_text", "text": document},
                    {"type": "input_text", "text": question},
                ],
            }
        ],
        "prompt_cache_key": cache_key,
        "store": False,
    }


def openai_cache_report(usage: openai.types.responses.ResponseUsage) -> CacheReport:
    details = usage.input_tokens_details
    read = details.cached_tokens or 0
    written = details.cache_write_tokens or 0
    # input_tokens is the TOTAL here, so the uncached part is what is left over.
    return CacheReport(uncached=usage.input_tokens - read - written, written=written, read=read)


# ---------------------------------------------------------------- prefix stability


def cacheable_prefix_fingerprint(request: dict[str, Any], provider: Literal["anthropic", "openai"]) -> str:
    """A hash of the part of a request body that must be byte-identical across calls
    for the cache to hit. Two requests that differ only in the question must share
    it; if they do not, something volatile (a timestamp, a request id, unsorted
    keys) leaked into the prefix and every call pays for a cache write."""
    if provider == "anthropic":
        prefix: Any = {"model": request["model"], "tools": request.get("tools"), "system": request.get("system")}
    else:
        first = request["input"][0]
        prefix = {
            "model": request["model"],
            "tools": request.get("tools"),
            "instructions": request.get("instructions"),
            "leading_input": first["content"][:-1],
            "prompt_cache_key": request.get("prompt_cache_key"),
        }
    # No sort_keys here: the cache compares bytes, so a changed key order must change the hash.
    return hashlib.sha256(json.dumps(prefix).encode()).hexdigest()[:16]


# ---------------------------------------------------------------- demo


def main() -> None:
    import respx

    from fakes import ANTHROPIC_BASE_URL, OPENAI_BASE_URL, offline_anthropic, offline_openai, recording

    document = contract_text()
    router = respx.Router(assert_all_called=False)
    router.post(f"{ANTHROPIC_BASE_URL}/v1/messages").side_effect = [
        respx.MockResponse(200, json=recording("anthropic_cache_write")),
        respx.MockResponse(200, json=recording("anthropic_cache_read")),
    ]
    router.post(f"{OPENAI_BASE_URL}/responses").side_effect = [
        respx.MockResponse(200, json=recording("openai_cache_cold")),
        respx.MockResponse(200, json=recording("openai_cache_warm")),
    ]
    a_client, o_client = offline_anthropic(router), offline_openai(router)
    for question in ("What caps liability?", "How can either party terminate?"):
        request = anthropic_cached_request(document, question)
        validate_breakpoints(request)
        report = anthropic_cache_report(a_client.messages.create(**request).usage)
        print(f"anthropic prefix={cacheable_prefix_fingerprint(request, 'anthropic')} {report} "
              f"hit={report.hit_ratio} cost={report.billed_equivalent(read_multiplier=0.05)}")
    for question in ("What caps liability?", "How can either party terminate?"):
        request = openai_cached_request(document, question, cache_key="contract-review-v1")
        report = openai_cache_report(o_client.responses.create(**request).usage)
        print(f"openai    prefix={cacheable_prefix_fingerprint(request, 'openai')} {report} hit={report.hit_ratio}")


if __name__ == "__main__":
    main()
