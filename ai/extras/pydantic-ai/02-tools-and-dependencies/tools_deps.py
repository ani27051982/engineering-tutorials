"""Lesson 02: tools with RunContext, dependency injection, retries with ModelRetry.

Author: Animesh Kumar Dubey

The helpdesk agent can look a customer up, list their invoices and issue a refund.
Three production ideas carry the lesson:

1. Dependencies are a typed object passed per run (``deps=``), reached inside tools
   through ``ctx.deps``. No globals, so tests and tenants never share state.
2. A tool that gets bad arguments raises ``ModelRetry`` with a message written for
   the model. Pydantic AI sends it back as a retry prompt and the model tries again.
   Validation errors on tool arguments are turned into retries the same way.
3. Retries are bounded (``retries=`` per tool or per agent). Running out raises
   ``ToolRetriesExceeded`` (a subclass of ``UnexpectedModelBehavior``) instead of
   looping forever, and ``UsageLimits`` caps the total number of model requests.

The "model" here is ``fakes.scripted_model``: a labelled stand-in that plays a fixed
sequence of tool calls, including one deliberate mistake, so the retry path is
exercised deterministically.
"""

from __future__ import annotations

import offline  # noqa: F401  (must run before pydantic_ai is imported)

from decimal import Decimal

from pydantic import BaseModel
from pydantic_ai import Agent, ModelRetry, RunContext
from pydantic_ai.models import Model

from fakes import call, final_output, scripted_model
from helpdesk import HelpdeskDeps, Refund, sample_deps

HELPDESK_INSTRUCTIONS = (
    "You resolve billing requests. Always look the customer up by email first, "
    "then list their invoices, then act. Never refund more than the invoice amount."
)


class Resolution(BaseModel):
    customer_id: str
    action: str  # "refunded", "escalated" or "no_action"
    detail: str


def build_helpdesk_agent(model: Model | str | None = None) -> Agent[HelpdeskDeps, Resolution]:
    agent = Agent(
        model,
        deps_type=HelpdeskDeps,
        output_type=Resolution,
        instructions=HELPDESK_INSTRUCTIONS,
        retries=2,
        name="helpdesk",
    )

    @agent.instructions
    def refund_policy(ctx: RunContext[HelpdeskDeps]) -> str:
        # Dynamic instructions are rebuilt for every request from the deps of this run.
        return f"Refunds above {ctx.deps.auto_refund_limit} USD must be escalated, not issued."

    @agent.tool
    def find_customer(ctx: RunContext[HelpdeskDeps], email: str) -> dict[str, str]:
        """Find a customer by email address."""
        for customer in ctx.deps.customers.values():
            if customer.email == email.strip().lower():
                return {"id": customer.id, "name": customer.name, "plan": customer.plan}
        raise ModelRetry(f"No customer has the email {email!r}. Check the spelling and try again.")

    @agent.tool
    def list_invoices(ctx: RunContext[HelpdeskDeps], customer_id: str) -> list[dict[str, str]]:
        """List the invoices of one customer."""
        if customer_id not in ctx.deps.customers:
            raise ModelRetry(f"Unknown customer id {customer_id!r}. Call find_customer first.")
        return [
            {"id": inv.id, "amount": str(inv.amount), "status": inv.status}
            for inv in ctx.deps.invoices.values()
            if inv.customer_id == customer_id
        ]

    # sequential: tool calls of one reply otherwise run at the same time, and two refunds of the
    # same invoice would both read "0 already refunded" before either is written.
    @agent.tool(retries=1, sequential=True)
    def issue_refund(ctx: RunContext[HelpdeskDeps], invoice_id: str, amount: Decimal) -> str:
        """Refund part or all of a paid invoice."""
        invoice = ctx.deps.invoices.get(invoice_id)
        if invoice is None:
            raise ModelRetry(f"Invoice {invoice_id!r} does not exist.")
        if invoice.status != "paid":
            raise ModelRetry(f"Invoice {invoice_id} is {invoice.status}, not paid: there is nothing to refund.")
        already = sum((r.amount for r in ctx.deps.refunds if r.invoice_id == invoice_id), Decimal(0))
        if amount <= 0 or amount + already > invoice.amount:
            raise ModelRetry(
                f"Refund of {amount} is not allowed: invoice {invoice_id} is {invoice.amount} "
                f"and {already} was already refunded."
            )
        if amount + already > ctx.deps.auto_refund_limit:  # the total, or two small refunds beat the limit
            raise ModelRetry(f"{amount + already} in total is above the auto refund limit; escalate instead.")
        ctx.deps.refunds.append(Refund(invoice_id, amount))
        return f"refunded {amount} on {invoice_id}"

    return agent


def happy_path_script(*, with_mistake: bool = True) -> Model:
    """Stand-in model: the run a competent model would make (with one typo first)."""
    steps = []
    if with_mistake:
        steps.append(call("find_customer", email="ana@exmaple.com"))  # typo, tool raises ModelRetry
    steps += [
        call("find_customer", email="ana@example.com"),
        call("list_invoices", customer_id="cus_1"),
        call("issue_refund", invoice_id="inv_101", amount="29.00"),
        final_output({"customer_id": "cus_1", "action": "refunded", "detail": "Duplicate charge on inv_101"}),
    ]
    return scripted_model(steps, name="helpdesk-script")


def stubborn_script() -> Model:
    """Stand-in model that keeps asking for an impossible refund."""
    return scripted_model([call("issue_refund", invoice_id="inv_100", amount="500")] * 5, name="stubborn")


def main() -> None:
    deps = sample_deps()
    agent = build_helpdesk_agent(happy_path_script())
    result = agent.run_sync("ana@example.com says inv_101 was a duplicate charge", deps=deps)
    print("output:", result.output.model_dump())
    print("refunds recorded in deps:", [(r.invoice_id, str(r.amount)) for r in deps.refunds])
    print("model requests:", result.usage.requests, "tool calls:", result.usage.tool_calls)

    from pydantic_ai.exceptions import ToolRetriesExceeded

    try:
        build_helpdesk_agent(stubborn_script()).run_sync("refund 500 on inv_100", deps=sample_deps())
    except ToolRetriesExceeded as error:
        print("stubborn model stopped:", type(error).__name__)


if __name__ == "__main__":
    main()
