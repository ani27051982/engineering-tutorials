"""Prompt templates: variables, partials, history placeholders, few-shot, brace escaping.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from langchain_core.prompts import ChatPromptTemplate, FewShotChatMessagePromptTemplate, MessagesPlaceholder


def support_prompt() -> ChatPromptTemplate:
    """System + optional history + question, with the company name fixed by ``partial``.

    ``MessagesPlaceholder(optional=True)`` lets callers omit ``history`` on the first turn.
    ``partial`` bakes in values known at build time; the rest stay required and are validated
    on every call (missing variables raise ``KeyError`` before any tokens are spent).
    """
    return ChatPromptTemplate.from_messages(
        [
            ("system", "You are the {company} support assistant. Tone: {tone}."),
            MessagesPlaceholder("history", optional=True),
            ("human", "{question}"),
        ]
    ).partial(company="Orbit Shop")


def json_example_prompt_fstring() -> ChatPromptTemplate:
    """f-string templates treat ``{...}`` as variables: literal JSON braces must be doubled."""
    return ChatPromptTemplate.from_messages([("human", 'Reply as JSON like {{"category": "billing"}}. Ticket: {ticket}')])


def json_example_prompt_mustache() -> ChatPromptTemplate:
    """Mustache templates use ``{{var}}``, so JSON examples can be pasted unchanged."""
    return ChatPromptTemplate.from_messages(
        [("human", 'Reply as JSON like {"category": "billing"}. Ticket: {{ticket}}')], template_format="mustache"
    )


def few_shot_classifier_prompt() -> ChatPromptTemplate:
    """Few-shot examples rendered as alternating human/ai messages before the real input."""
    example = ChatPromptTemplate.from_messages([("human", "{ticket}"), ("ai", "{category}")])
    shots = FewShotChatMessagePromptTemplate(
        example_prompt=example,
        examples=[
            {"ticket": "I was charged twice", "category": "billing"},
            {"ticket": "The app crashes on login", "category": "bug"},
        ],
    )
    return ChatPromptTemplate.from_messages(
        [("system", "Classify the ticket as billing, bug or other. Answer with one word."), shots, ("human", "{ticket}")]
    )
