"""The handbook corpus the lessons index: plain data, no AI.

Author: Animesh Kumar Dubey

Six short documents from a fictional SaaS company's internal handbook. Each has a
stable ``id_`` (the file path). Stable ids are what make incremental ingestion work:
without them every run creates new documents and duplicates every chunk.
"""

from __future__ import annotations

from llama_index.core import Document
from llama_index.core.schema import BaseNode

HANDBOOK: dict[str, dict[str, object]] = {
    "billing/refunds.md": {
        "team": "billing",
        "updated": "2026-11-02",
        "text": (
            "# Refund policy\n\n"
            "Customers can request a refund within 30 days of an invoice. "
            "Refunds up to 50 USD are approved automatically by the billing agent. "
            "Refunds above 50 USD need approval from a billing lead.\n\n"
            "## Duplicate charges\n\n"
            "A duplicate charge is always refunded in full, regardless of the 30 day window. "
            "Check the payment processor for a second capture before issuing the refund."
        ),
    },
    "billing/invoices.md": {
        "team": "billing",
        "updated": "2026-10-15",
        "text": (
            "# Invoices\n\n"
            "Invoices are issued on the first day of each billing cycle. "
            "Annual plans are invoiced once a year and can be paid by bank transfer. "
            "An unpaid invoice moves the account to read-only mode after 14 days."
        ),
    },
    "ops/outage-runbook.md": {
        "team": "ops",
        "updated": "2026-12-01",
        "text": (
            "# Outage runbook\n\n"
            "Declare an incident when the error rate stays above 5 percent for 5 minutes. "
            "The incident commander pages the on-call engineer and opens a status page update. "
            "Post a status page update every 30 minutes until the outage is resolved.\n\n"
            "## After the outage\n\n"
            "Write a postmortem within 5 working days. Credits for an outage follow the SLA."
        ),
    },
    "ops/sla.md": {
        "team": "ops",
        "updated": "2026-09-20",
        "text": (
            "# Service level agreement\n\n"
            "The monthly uptime target is 99.9 percent. "
            "If uptime falls below the target, pro customers receive a 10 percent service credit. "
            "Credits are applied to the next invoice automatically."
        ),
    },
    "account/password-reset.md": {
        "team": "account",
        "updated": "2026-08-11",
        "text": (
            "# Password reset\n\n"
            "Users reset their password from the sign-in page. Reset links expire after 1 hour. "
            "Support staff never ask for a password and never set one for a user.\n\n"
            "## Locked accounts\n\n"
            "Five failed sign-ins lock an account for 15 minutes."
        ),
    },
    "account/data-retention.md": {
        "team": "account",
        "updated": "2026-07-30",
        "text": (
            "# Data retention\n\n"
            "Deleted workspaces are kept for 30 days and then purged. "
            "Audit logs are kept for one year on the pro plan and 90 days on the free plan."
        ),
    },
}


def handbook_documents(paths: list[str] | None = None) -> list[Document]:
    """Documents with stable ids and metadata (source path, team, last update)."""
    chosen = paths or list(HANDBOOK)
    return [
        Document(
            id_=path,
            text=str(HANDBOOK[path]["text"]),
            metadata={"source": path, "team": HANDBOOK[path]["team"], "updated": HANDBOOK[path]["updated"]},
            # The date is useful to the LLM but only noise for the embedding.
            excluded_embed_metadata_keys=["updated"],
        )
        for path in chosen
    ]


def stable_node_id(i: int, parent: BaseNode) -> str:
    """Node parser ``id_func``: ``<parent id>#<split index>`` instead of a random UUID.

    Deterministic ids let a store that is keyed by node id (``SimpleVectorStore``)
    overwrite the same entry on re-ingestion (``PGVectorStore`` is not: it inserts a
    second row, see lesson 04), and they make retrieval order stable when two nodes tie on score, because
    vector stores break ties by node id.

    Only safe for a single parser over documents. ``MarkdownNodeParser`` calls the
    id function with ``i == 0`` for every section of the same document, so this
    function would give all sections one id and they would overwrite each other.
    Multi-stage pipelines use ``ingestion.StableIds`` instead."""
    return f"{parent.node_id}#{i}"
