"""Unit tests for the Factory Method pattern (creational/factorymethod).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from creational.factorymethod import (
    EmailNotifier,
    NotificationFactory,
    Notifier,
    PushNotifier,
    SmsNotifier,
    UnknownChannelError,
)

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("channel", "cls", "expected"),
    [
        ("email", EmailNotifier, "EMAIL to ann@example.com: Hi"),
        ("sms", SmsNotifier, "SMS to ann@example.com: Hi"),
        ("push", PushNotifier, "PUSH to ann@example.com: Hi"),
    ],
)
def test_create_returns_matching_notifier(channel: str, cls: type[Notifier], expected: str) -> None:
    notifier = NotificationFactory().create(channel)
    assert isinstance(notifier, cls)
    assert notifier.send("ann@example.com", "Hi") == expected


def test_channel_name_is_case_and_space_insensitive() -> None:
    assert isinstance(NotificationFactory().create("  EMAIL "), EmailNotifier)


def test_unknown_channel_raises() -> None:
    with pytest.raises(UnknownChannelError, match="fax"):
        NotificationFactory().create("fax")


def test_unknown_channel_error_is_a_value_error() -> None:
    with pytest.raises(ValueError):
        NotificationFactory().create("")


def test_each_create_returns_a_new_object() -> None:
    factory = NotificationFactory()
    assert factory.create("sms") is not factory.create("sms")


def test_sms_is_truncated_to_160_characters() -> None:
    receipt = NotificationFactory().create("sms").send("+1555", "x" * 200)
    assert receipt == "SMS to +1555: " + "x" * 160


def test_blank_recipient_is_rejected() -> None:
    with pytest.raises(ValueError):
        NotificationFactory().create("push").send("   ", "hello")


def test_register_adds_a_new_channel_without_editing_the_factory() -> None:
    class SlackNotifier(Notifier):
        channel = "slack"

        def _format(self, to: str, message: str) -> str:
            return f"SLACK #{to}: {message}"

    factory = NotificationFactory()
    factory.register("Slack", SlackNotifier)
    assert factory.create("slack").send("general", "deployed") == "SLACK #general: deployed"
    assert factory.channels() == ["email", "push", "slack", "sms"]


def test_register_rejects_blank_channel() -> None:
    with pytest.raises(ValueError):
        NotificationFactory().register(" ", EmailNotifier)
