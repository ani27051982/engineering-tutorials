"""The model ids every lesson uses, in one place.

Author: Animesh Kumar Dubey

Both ids are copied from the SDKs' own literal types, not from memory:
``anthropic.types.ModelParam`` (anthropic 2.22.0) lists ``claude-sonnet-5-5`` and
``openai.types.shared.ChatModel`` (openai 3.73.0) lists ``gpt-5.5``. The regression
suite re-reads those literals, so an SDK upgrade that drops either id fails a test
instead of shipping a typo. Nothing here is ever sent to a real API.
"""

ANTHROPIC_MODEL = "claude-sonnet-5-5"
OPENAI_MODEL = "gpt-5.5"
