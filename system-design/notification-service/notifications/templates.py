"""Example 1 (part 2): templates with variables, one body per channel.

Product teams write a notification once ("order shipped") with a version per
channel: a subject and longer body for email, a short body for SMS, a title-
length body for push. Callers send the template's name and variables, never
finished text, so wording can change without redeploying every caller.

Placeholders are ``{{name}}``. Rendering is deliberately dumb: plain string
substitution of word-character names. Python's ``str.format`` would be shorter
but it evaluates ``{user.__class__}``-style attribute and index lookups, and
templates are often edited by people outside the engineering team, so that is
an injection risk. A missing variable is an error rather than an empty string,
because "Hi , your code is " is worse than no message.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

from notifications.channels import Channel

_PLACEHOLDER = re.compile(r"\{\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*\}\}")

#: One SMS segment; longer texts are split and billed per segment, so templates must fit.
#: A segment holds 160 characters of the GSM-7 alphabet. One character outside it (most accented
#: letters, Cyrillic, an emoji) switches the whole text to UCS-2, where a segment holds only 70.
SMS_MAX_LENGTH = 160
SMS_MAX_LENGTH_UCS2 = 70
_GSM7 = frozenset("@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡ABCDEFGHIJKLMNOPQRSTUVWXYZ"
                  "ÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà")
_GSM7_DOUBLE = frozenset("^{}\\[~]|€\f")  # sent as an escape plus a character: they count twice


class TemplateError(ValueError):
    """A template is missing, does not cover the channel, or lacks a variable."""


@dataclass(frozen=True)
class Template:
    """A named notification with a body per channel and an optional email subject."""

    name: str
    category: str
    bodies: dict[Channel, str]
    subject: str | None = None

    def channels(self) -> list[Channel]:
        """Channels this template can be sent on, in the standard order."""
        return [c for c in Channel if c in self.bodies]

    def variables(self) -> set[str]:
        """Every placeholder name used anywhere in the template."""
        texts = [*self.bodies.values(), self.subject or ""]
        return {m.group(1) for t in texts for m in _PLACEHOLDER.finditer(t)}


def render_text(text: str, variables: dict[str, object]) -> str:
    """Replace every ``{{name}}`` in ``text``; raise :class:`TemplateError` if one is missing."""

    def substitute(match: re.Match) -> str:
        name = match.group(1)
        if name not in variables:
            raise TemplateError(f"missing variable {name!r}")
        return str(variables[name])

    return _PLACEHOLDER.sub(substitute, text)


def sms_length(text: str) -> tuple[int, int]:
    """``(length, limit)`` of an SMS body as the network counts it: GSM-7 if it fits that alphabet, else UCS-2."""
    if all(ch in _GSM7 or ch in _GSM7_DOUBLE for ch in text):
        return len(text) + sum(ch in _GSM7_DOUBLE for ch in text), SMS_MAX_LENGTH
    return len(text.encode("utf-16-be")) // 2, SMS_MAX_LENGTH_UCS2


@dataclass
class TemplateRegistry:
    """Templates by name."""

    _templates: dict[str, Template] = field(default_factory=dict)

    def add(self, template: Template) -> None:
        """Register (or replace) a template."""
        if not template.bodies:
            raise TemplateError(f"template {template.name!r} has no channel bodies")
        self._templates[template.name] = template

    def get(self, name: str) -> Template:
        """Return the template or raise ``KeyError``."""
        return self._templates[name]

    def render(self, name: str, channel: Channel, variables: dict[str, object]) -> tuple[str | None, str]:
        """Return ``(subject, body)`` for one channel. Subject is only set for email."""
        template = self.get(name)
        if channel not in template.bodies:
            raise TemplateError(f"template {name!r} has no {channel} version")
        body = render_text(template.bodies[channel], variables)
        if channel is Channel.SMS:
            length, limit = sms_length(body)
            if length > limit:
                raise TemplateError(f"SMS body is {length} characters; the limit is {limit}")
        subject = render_text(template.subject, variables) if channel is Channel.EMAIL and template.subject else None
        return subject, body

    def __contains__(self, name: str) -> bool:
        return name in self._templates


def sample_registry() -> TemplateRegistry:
    """The templates used by the demo server, the tests and the golden scenarios."""
    registry = TemplateRegistry()
    registry.add(Template(
        "order_shipped", "orders",
        {
            Channel.EMAIL: "Hi {{name}}, order {{order_id}} left our warehouse and arrives {{eta}}.",
            Channel.SMS: "Order {{order_id}} shipped, arriving {{eta}}.",
            Channel.PUSH: "Your order {{order_id}} is on its way",
        },
        subject="Order {{order_id}} has shipped",
    ))
    registry.add(Template(
        "login_code", "security",
        {Channel.SMS: "Your login code is {{code}}. It expires in 10 minutes.",
         Channel.EMAIL: "Your login code is {{code}}. If this was not you, reset your password."},
        subject="Your login code",
    ))
    registry.add(Template(
        "weekly_digest", "marketing",
        {Channel.EMAIL: "Hi {{name}}, here are {{count}} things you missed this week.",
         Channel.PUSH: "{{count}} new things this week"},
        subject="Your week in review",
    ))
    registry.add(Template(
        "new_follower", "social",
        {Channel.PUSH: "{{follower}} started following you"},
    ))
    return registry
