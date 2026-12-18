"""Lesson 03: output validators, union outputs and streaming structured output.

Author: Animesh Kumar Dubey

Schema validation answers "is this the right shape?". Business rules ("is this
refund allowed for this invoice?") need data the schema cannot see, so they live in
an output validator: a function that receives the run context (deps included) and
the parsed output, and either returns it (possibly changed) or raises ``ModelRetry``
to send the model back with a correction.

Union outputs let the model choose between outcomes. With the default tool output
mode each member becomes its own output tool (``approve_refund`` and ``escalate``
here), which is the most portable mode. ``NativeOutput`` (provider JSON schema mode)
and ``PromptedOutput`` (schema in the instructions, plain text back) are the other
two modes; ``output_modes`` shows what the model is actually given in each.

Streaming: ``run_stream`` / ``run_stream_sync`` validate partial JSON as it arrives,
so a UI can render a draft reply while it is being written. Output validators run on
every partial too, with ``ctx.partial_output`` set: never raise ``ModelRetry`` for an
incomplete draft.
"""

from __future__ import annotations

import offline  # noqa: F401  (must run before pydantic_ai is imported)

from decimal import Decimal
from typing import Literal

from pydantic import BaseModel, Field
from pydantic_ai import Agent, AgentRetries, ModelRetry, NativeOutput, PromptedOutput, RunContext, ToolOutput
from pydantic_ai.messages import ModelMessage, ModelResponse, TextPart, ToolCallPart
from pydantic_ai.models import Model
from pydantic_ai.models.function import AgentInfo, FunctionModel

from fakes import chunked_stream_model, scripted_model
from helpdesk import HelpdeskDeps, sample_deps


class RefundDecision(BaseModel):
    invoice_id: str
    amount: Decimal = Field(gt=0, decimal_places=2)
    reason: str


class Escalation(BaseModel):
    team: Literal["billing", "fraud", "legal"]
    reason: str


Decision = RefundDecision | Escalation


def build_decision_agent(model: Model | str | None = None) -> Agent[HelpdeskDeps, Decision]:
    agent: Agent[HelpdeskDeps, Decision] = Agent(
        model,
        deps_type=HelpdeskDeps,
        output_type=[
            ToolOutput(RefundDecision, name="approve_refund", description="Approve a refund"),
            ToolOutput(Escalation, name="escalate", description="Hand the case to a human team"),
        ],
        instructions="Decide whether a refund request can be approved or must be escalated.",
        # Separate budgets: output validation may need more nudges than tool calls.
        retries=AgentRetries(tools=1, output=2),
        name="refund-decider",
    )

    @agent.output_validator
    def enforce_refund_policy(ctx: RunContext[HelpdeskDeps], output: Decision) -> Decision:
        if ctx.partial_output or isinstance(output, Escalation):
            return output
        invoice = ctx.deps.invoices.get(output.invoice_id)
        if invoice is None:
            raise ModelRetry(f"Invoice {output.invoice_id} does not exist. Use an id from the request.")
        if output.amount > invoice.amount:
            raise ModelRetry(f"Invoice {invoice.id} is only {invoice.amount}; the refund cannot exceed it.")
        if output.amount > ctx.deps.auto_refund_limit:
            # Rewriting the output is allowed: callers get an escalation, the model is not asked again.
            return Escalation(team="billing", reason=f"{output.amount} exceeds the auto refund limit")
        return output

    return agent


# ------------------------------------------------------------- output modes


class Draft(BaseModel):
    subject: str
    body: str


def output_modes() -> dict[str, dict[str, object]]:
    """Run one spy model per mode and record what the model was asked for."""
    report: dict[str, dict[str, object]] = {}

    def make_spy(label: str) -> FunctionModel:
        def spy(messages: list[ModelMessage], info: AgentInfo) -> ModelResponse:
            report[label] = {
                "output_mode": info.model_request_parameters.output_mode,
                "output_tools": [tool.name for tool in info.output_tools],
                "allow_text_output": info.allow_text_output,
                "schema_in_instructions": '"subject"' in (info.instructions or ""),
            }
            if info.output_tools:
                return ModelResponse(parts=[ToolCallPart(info.output_tools[0].name, {"subject": "s", "body": "b"})])
            return ModelResponse(parts=[TextPart('{"subject": "s", "body": "b"}')])

        return FunctionModel(spy, model_name=f"spy-{label}")

    for label, spec in [("tool", Draft), ("native", NativeOutput(Draft)), ("prompted", PromptedOutput(Draft))]:
        Agent(make_spy(label), output_type=spec).run_sync("write a reply")
    return report


# ---------------------------------------------------------------- streaming


def stream_draft(model: Model) -> tuple[list[Draft], Draft]:
    """Collect every validated partial draft, then the final one."""
    agent = Agent(model, output_type=Draft, instructions="Draft a short reply to the customer.")
    with agent.run_stream_sync("Customer asks when the outage will be fixed.") as result:
        # debounce_by=None: one partial per chunk. The default (0.1 s) groups chunks by
        # wall clock time, which is right for a UI but makes tests depend on timing.
        partials = list(result.stream_output(debounce_by=None))
        final = result.get_output()
    return partials, final


DRAFT = {"subject": "Status update on the outage", "body": "Our engineers have restored service in all regions."}


def main() -> None:
    deps = sample_deps()
    cases = {
        "within policy": {"invoice_id": "inv_101", "amount": "29.00", "reason": "duplicate charge"},
        "over the limit": {"invoice_id": "inv_200", "amount": "120.00", "reason": "annual plan cancelled"},
    }
    for label, args in cases.items():
        model = scripted_model([ModelResponse(parts=[ToolCallPart("approve_refund", args)])])
        print(f"{label:<15}->", repr(build_decision_agent(model).run_sync(label, deps=deps).output))

    correcting = scripted_model(
        [
            ModelResponse(parts=[ToolCallPart("approve_refund", {"invoice_id": "inv_100", "amount": "290.00", "reason": "x"})]),
            ModelResponse(parts=[ToolCallPart("approve_refund", {"invoice_id": "inv_100", "amount": "29.00", "reason": "x"})]),
        ]
    )
    print("after one retry ->", repr(build_decision_agent(correcting).run_sync("refund", deps=deps).output))

    for label, info in output_modes().items():
        print(f"mode {label:<8}", info)

    partials, final = stream_draft(chunked_stream_model(DRAFT, chunk=16))
    print(f"streamed {len(partials)} partial drafts, first body={partials[0].body!r}, final subject={final.subject!r}")


if __name__ == "__main__":
    main()
