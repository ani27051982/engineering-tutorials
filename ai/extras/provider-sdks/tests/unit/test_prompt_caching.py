"""Unit tests for lesson 03 (prompt caching).

Author: Animesh Kumar Dubey
"""

import pytest

from anthropic.types import Usage
from openai.types.responses import ResponseUsage
from prompt_caching import (
    CacheReport,
    anthropic_cache_report,
    anthropic_cached_request,
    anthropic_conversation_request,
    cacheable_prefix_fingerprint,
    contract_text,
    openai_cache_report,
    openai_cached_request,
    validate_breakpoints,
)

pytestmark = pytest.mark.unit


def test_breakpoint_sits_on_the_last_static_block():
    request = anthropic_cached_request("DOC", "Q")
    assert request["system"][-1] == {"type": "text", "text": "DOC", "cache_control": {"type": "ephemeral"}}
    assert request["messages"] == [{"role": "user", "content": "Q"}]
    assert validate_breakpoints(request) == 1


def test_one_hour_ttl_is_explicit():
    request = anthropic_cached_request("DOC", "Q", ttl="1h")
    assert request["system"][-1]["cache_control"] == {"type": "ephemeral", "ttl": "1h"}


def test_conversation_request_adds_top_level_automatic_caching():
    request = anthropic_conversation_request("DOC", [{"role": "user", "content": "hi"}])
    assert request["cache_control"] == {"type": "ephemeral"}
    assert validate_breakpoints(request) == 2


def test_more_than_four_breakpoints_is_rejected_before_sending():
    request = anthropic_cached_request("DOC", "Q")
    request["messages"] = [
        {"role": "user", "content": [{"type": "text", "text": str(i), "cache_control": {"type": "ephemeral"}}]}
        for i in range(4)
    ]
    with pytest.raises(ValueError, match="5 cache breakpoints"):
        validate_breakpoints(request)


def test_long_ttl_after_short_ttl_is_rejected():
    request = anthropic_cached_request("DOC", "Q")  # 5m on the system prompt
    request["cache_control"] = {"type": "ephemeral", "ttl": "1h"}
    with pytest.raises(ValueError, match="1h cache breakpoint cannot follow"):
        validate_breakpoints(request)


def test_anthropic_report_adds_three_disjoint_counts():
    usage = Usage(input_tokens=26, output_tokens=18, cache_creation_input_tokens=0, cache_read_input_tokens=6120)
    report = anthropic_cache_report(usage)
    assert report == CacheReport(uncached=26, written=0, read=6120)
    assert report.total_input == 6146 and report.hit_ratio == 0.9958
    assert report.billed_equivalent() == 638.0


def test_anthropic_report_treats_missing_cache_fields_as_zero():
    assert anthropic_cache_report(Usage(input_tokens=10, output_tokens=1)) == CacheReport(10, 0, 0)


def test_openai_report_subtracts_cached_from_the_total():
    usage = ResponseUsage.model_validate({
        "input_tokens": 6152, "output_tokens": 18, "total_tokens": 6170,
        "input_tokens_details": {"cached_tokens": 6016, "cache_write_tokens": 0},
        "output_tokens_details": {"reasoning_tokens": 0},
    })
    report = openai_cache_report(usage)
    assert report == CacheReport(uncached=136, written=0, read=6016)
    assert report.total_input == usage.input_tokens


def test_openai_request_puts_the_question_last_and_sets_a_cache_key():
    request = openai_cached_request("DOC", "Q", cache_key="k1")
    assert request["input"][0]["content"][-1] == {"type": "input_text", "text": "Q"}
    assert request["prompt_cache_key"] == "k1"


@pytest.mark.parametrize("provider", ["anthropic", "openai"])
def test_prefix_fingerprint_ignores_the_question_but_not_the_document(provider):
    def build(doc, q):
        if provider == "anthropic":
            return anthropic_cached_request(doc, q)
        return openai_cached_request(doc, q, cache_key="k")

    assert cacheable_prefix_fingerprint(build("DOC", "a"), provider) == cacheable_prefix_fingerprint(build("DOC", "b"), provider)
    assert cacheable_prefix_fingerprint(build("DOC", "a"), provider) != cacheable_prefix_fingerprint(build("DOC2", "a"), provider)


def test_contract_text_is_deterministic():
    assert contract_text() == contract_text() and contract_text().count("\n") == 59
