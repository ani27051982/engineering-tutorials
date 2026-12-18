"""A cost budget enforced by a callback handler: refuse a call *before* it would overspend.

Author: Animesh Kumar Dubey

Post-hoc dashboards tell you what you spent yesterday. A budget handler stops a runaway loop
(an agent retrying a tool, a batch job with a bug) at the limit you set:

* ``on_chat_model_start`` estimates the input cost and raises :class:`BudgetExceeded` if the
  call cannot fit. Output tokens are unknown until the end, so reserve ``max_output_tokens``.
* ``on_llm_end`` books the real cost from ``usage_metadata`` (cache hits cost nothing).
* ``raise_error = True`` is essential. By default LangChain logs and *swallows* exceptions
  raised inside callbacks, so a budget handler without it never stops anything.

Prices here are made-up examples per 1,000 tokens. Use your provider's price sheet, keep it in
config, and remember cached-input and reasoning tokens are often priced differently.
"""

from __future__ import annotations

import threading
from dataclasses import dataclass
from typing import Any

from langchain_core.callbacks import BaseCallbackHandler
from langchain_core.messages import AIMessage, BaseMessage
from langchain_core.outputs import ChatGeneration, LLMResult

from lc_cost.usage import is_cache_hit
from lc_fakes import count_tokens


@dataclass(frozen=True)
class Price:
    input_per_1k: float
    output_per_1k: float


#: Example price table (dollars per 1,000 tokens). Not real prices.
PRICES: dict[str, Price] = {
    "small-model": Price(input_per_1k=0.10, output_per_1k=0.40),
    "large-model": Price(input_per_1k=1.00, output_per_1k=4.00),
}


class BudgetExceeded(RuntimeError):
    """Raised before a model call that would take spend over the budget."""


class CostBudget(BaseCallbackHandler):
    raise_error = True  # without this the exception below is logged and ignored

    def __init__(self, limit_usd: float, prices: dict[str, Price] | None = None, max_output_tokens: int = 50) -> None:
        self.limit_usd = limit_usd
        self.prices = prices or PRICES
        self.max_output_tokens = max_output_tokens
        self.spent_usd = 0.0
        self.calls = 0
        self.refused = 0
        self._lock = threading.Lock()

    def _price(self, model_name: str) -> Price:
        if model_name not in self.prices:
            # Unknown model = unknown cost. Failing closed beats an unbounded bill.
            raise BudgetExceeded(f"no price configured for model {model_name!r}")
        return self.prices[model_name]

    def on_chat_model_start(self, serialized: dict[str, Any], messages: list[list[BaseMessage]], **kwargs: Any) -> None:
        model_name = (kwargs.get("invocation_params") or {}).get("model_name", "")
        price = self._price(model_name)
        input_tokens = sum(count_tokens(m.text) for m in messages[0])
        worst_case = input_tokens / 1000 * price.input_per_1k + self.max_output_tokens / 1000 * price.output_per_1k
        with self._lock:
            if self.spent_usd + worst_case > self.limit_usd:
                self.refused += 1
                raise BudgetExceeded(
                    f"call to {model_name} could cost {worst_case:.4f}, only {self.limit_usd - self.spent_usd:.4f} left"
                )

    def on_llm_end(self, response: LLMResult, **kwargs: Any) -> None:
        generation = response.generations[0][0]
        if not isinstance(generation, ChatGeneration) or not isinstance(generation.message, AIMessage):
            return
        message = generation.message
        usage = message.usage_metadata
        if usage is None or is_cache_hit(message):
            return
        price = self._price(message.response_metadata.get("model_name", ""))
        cost = usage["input_tokens"] / 1000 * price.input_per_1k + usage["output_tokens"] / 1000 * price.output_per_1k
        with self._lock:
            self.spent_usd += cost
            self.calls += 1
