"""Unit tests for example 1: channels, fake providers and templates.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications import (
    Channel,
    FakeClock,
    FakeProvider,
    Message,
    Priority,
    ProviderError,
    Template,
    TemplateError,
    TemplateRegistry,
    render_text,
    sample_registry,
)

pytestmark = pytest.mark.unit


def msg(channel=Channel.SMS, to="+15550100"):
    return Message("n1", "ana", channel, to, None, "hi")


def test_provider_records_sends_with_clock_time():
    clock = FakeClock(500)
    p = FakeProvider(Channel.SMS, clock)
    p.send(msg())
    assert p.sent == [{"at": 500, "notification_id": "n1", "user_id": "ana", "channel": "sms",
                       "to": "+15550100", "subject": None, "body": "hi"}]
    assert p.attempts == 1


def test_provider_scripted_transient_failures_then_success():
    p = FakeProvider(Channel.SMS, FakeClock())
    p.fail_next(2)
    for _ in range(2):
        with pytest.raises(ProviderError) as err:
            p.send(msg())
        assert not err.value.permanent
    p.send(msg())
    assert p.attempts == 3 and len(p.sent) == 1


def test_provider_permanent_failures():
    p = FakeProvider(Channel.SMS, FakeClock())
    p.permanent_failures.add("+0")
    with pytest.raises(ProviderError) as err:
        p.send(msg(to="+0"))
    assert err.value.permanent
    with pytest.raises(ProviderError) as err:
        p.send(msg(channel=Channel.EMAIL))
    assert err.value.permanent


def test_provider_down():
    p = FakeProvider(Channel.PUSH, FakeClock())
    p.always_fail = True
    with pytest.raises(ProviderError):
        p.send(msg(channel=Channel.PUSH))
    assert p.sent == []


@pytest.mark.parametrize("text,expected", [("{{name}}!", "Ana!"), ("{{ name }} {{n}}", "Ana 3"), ("plain", "plain")])
def test_render_text(text, expected):
    assert render_text(text, {"name": "Ana", "n": 3}) == expected


def test_missing_variable_is_an_error_not_an_empty_string():
    with pytest.raises(TemplateError, match="code"):
        render_text("Your code is {{code}}", {})


def test_attribute_access_is_not_evaluated():
    # str.format would resolve "{name.__class__}"; our syntax only accepts bare names.
    assert render_text("{{name.__class__}}", {"name": "x"}) == "{{name.__class__}}"


def test_registry_renders_per_channel_with_email_subject():
    reg = sample_registry()
    vars_ = {"name": "Ana", "order_id": 42, "eta": "Friday"}
    assert reg.render("order_shipped", Channel.EMAIL, vars_) == (
        "Order 42 has shipped", "Hi Ana, order 42 left our warehouse and arrives Friday.")
    assert reg.render("order_shipped", Channel.SMS, vars_) == (None, "Order 42 shipped, arriving Friday.")
    assert reg.get("order_shipped").channels() == [Channel.EMAIL, Channel.SMS, Channel.PUSH]
    assert reg.get("order_shipped").variables() == {"name", "order_id", "eta"}


def test_registry_errors():
    reg = sample_registry()
    with pytest.raises(TemplateError):
        reg.render("new_follower", Channel.EMAIL, {"follower": "bo"})
    with pytest.raises(KeyError):
        reg.render("nope", Channel.EMAIL, {})
    with pytest.raises(TemplateError):
        TemplateRegistry().add(Template("empty", "x", {}))
    assert "login_code" in reg and "nope" not in reg


def test_sms_longer_than_one_segment_is_rejected():
    reg = TemplateRegistry()
    reg.add(Template("long", "x", {Channel.SMS: "{{text}}"}))
    assert reg.render("long", Channel.SMS, {"text": "a" * 160})[1] == "a" * 160
    with pytest.raises(TemplateError):
        reg.render("long", Channel.SMS, {"text": "a" * 161})


def test_priority_parse():
    assert Priority.parse("urgent") is Priority.URGENT
    assert Priority.parse(Priority.LOW) is Priority.LOW
    with pytest.raises(ValueError):
        Priority.parse("whenever")
