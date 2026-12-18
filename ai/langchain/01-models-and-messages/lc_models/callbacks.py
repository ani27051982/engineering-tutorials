"""Callbacks: observe model runs without changing the code that makes them.

Author: Animesh Kumar Dubey

Two places to attach a handler:

* per call: ``model.invoke(x, config={"callbacks": [handler]})``. Config callbacks are
  *inherited* by every child run, so one handler on a chain sees the prompt, the model and the
  parser.
* on the object: ``Model(callbacks=[handler])``. Fires for every call of that one object,
  wherever it is used, and never for anything else. Handy for a per-model meter (lesson 07's
  budget); wrong for tracing, which wants the whole tree.

Exceptions inside handlers are logged and swallowed unless the handler sets
``raise_error = True`` (lesson 07 uses that for a hard cost budget).
"""

from __future__ import annotations

from typing import Any
from uuid import UUID

from langchain_core.callbacks import BaseCallbackHandler
from langchain_core.messages import BaseMessage
from langchain_core.outputs import LLMResult


class ModelCallRecorder(BaseCallbackHandler):
    """Records what a chat model was asked, each streamed token, and what it answered."""

    def __init__(self) -> None:
        self.events: list[str] = []
        self.tokens: list[str] = []
        self.tags: list[list[str]] = []
        self.metadata: list[dict[str, Any]] = []

    def on_chat_model_start(
        self,
        serialized: dict[str, Any],
        messages: list[list[BaseMessage]],
        *,
        run_id: UUID,
        parent_run_id: UUID | None = None,
        tags: list[str] | None = None,
        metadata: dict[str, Any] | None = None,
        **kwargs: Any,
    ) -> None:
        self.events.append(f"start: {len(messages[0])} messages, last={messages[0][-1].text!r}")
        self.tags.append(sorted(tags or []))
        # metadata also carries LangChain's own keys (ls_provider, lc_versions...); keep ours.
        self.metadata.append({k: v for k, v in (metadata or {}).items() if not k.startswith(("ls_", "lc_"))})

    def on_llm_new_token(self, token: str, **kwargs: Any) -> None:
        self.tokens.append(token)

    def on_llm_end(self, response: LLMResult, **kwargs: Any) -> None:
        text = response.generations[0][0].text
        self.events.append(f"end: {text!r}")

    def on_llm_error(self, error: BaseException, **kwargs: Any) -> None:
        self.events.append(f"error: {type(error).__name__}")
