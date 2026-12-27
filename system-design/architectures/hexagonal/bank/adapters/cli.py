"""Driving adapter: a command line and batch-file front end for the same use cases as HTTP.

A nightly file of transfers from a partner, a migration script, an operator
at a terminal: none of them should go through HTTP to reach the business
rules, and none of them should get a second copy of those rules. This
adapter reads CSV lines and calls :class:`~bank.domain.service.BankService`
directly, with the same commands the HTTP adapter builds:

    open,<account>,<owner>,<currency>,<opening balance>
    transfer,<from>,<to>,<amount>,<currency>,<idempotency key>
    payout,<account>,<beneficiary>,<amount>,<currency>,<idempotency key>
    balance,<account>
    notify
    resume

``resume`` finishes pending payouts, but only those whose last call of the
payment port is certainly over (see ``retry_pending_after_ms`` in the core).

It prints one JSON line per input line. The idempotency keys make a batch
safe to run twice: a rerun replays every line instead of moving money again.

Usage (configuration from ``BANK_*`` variables, as for ``make run``)::

    python -m bank.adapters.cli examples/batch.csv
    BANK_STORE=sqlite BANK_SQLITE_DIR=/tmp/bank python -m bank.adapters.cli examples/batch.csv

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import csv
import json
import sys
from collections.abc import Iterable
from typing import Any, TextIO

from bank.adapters.instrument import REQUEST_ID
from bank.bootstrap import App, Config, build
from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.domain.errors import DomainError, InvalidCommand
from bank.domain.model import Outcome


def _number(value: str, name: str) -> int:
    try:
        return int(value)
    except ValueError:
        raise InvalidCommand(f"{name} must be an integer, got {value!r}") from None


def run_line(app: App, fields: list[str], request_id: str) -> dict[str, Any]:
    """Run one CSV line through the use cases; return the JSON-friendly result."""
    service = app.service
    verb, args = fields[0].strip(), [f.strip() for f in fields[1:]]
    outcome: Outcome | None = None
    try:
        if verb == "open" and len(args) == 4:
            outcome = service.open_account(OpenAccount(args[0], args[1], args[2], _number(args[3], "balance"),
                                                       request_id))
        elif verb == "transfer" and len(args) == 5:
            outcome = service.transfer(TransferMoney(args[0], args[1], _number(args[2], "amount"), args[3], args[4],
                                                     request_id))
        elif verb == "payout" and len(args) == 5:
            outcome = service.payout(RequestPayout(args[0], args[1], _number(args[2], "amount"), args[3], args[4],
                                                   request_id))
        elif verb == "balance" and len(args) == 1:
            return {"command": verb, "result": "ok", "body": service.get_account(args[0])}
        elif verb == "notify" and not args:
            return {"command": verb, "result": "ok", "body": service.dispatch_notifications()}
        elif verb == "resume" and not args:
            return {"command": verb, "result": "ok", "body": service.resume_payouts()}
        else:
            raise InvalidCommand(f"cannot read line: {','.join(fields)}")
    except DomainError as err:
        if verb in ("open", "transfer", "payout"):
            app.record({"open": "open_account"}.get(verb, verb), None, err.code, getattr(err, "attempts", 0))
        return {"command": verb, "result": "error", "error": err.code, "message": err.message}
    app.record({"open": "open_account"}.get(verb, verb), outcome)
    return {"command": verb, "result": outcome.kind, "code": outcome.code, "replayed": outcome.replayed,
            "body": outcome.body}


def run_batch(app: App, lines: Iterable[str], out: TextIO | None = None, batch_id: str = "batch") -> list[dict]:
    """Run every non-empty, non-comment CSV line; write JSON lines to ``out``; return the results."""
    results = []
    for n, fields in enumerate(csv.reader(lines), start=1):
        if not fields or not fields[0].strip() or fields[0].lstrip().startswith("#"):
            continue
        request_id = f"{batch_id}-{n:04d}"
        token = REQUEST_ID.set(request_id)
        try:
            result = {"line": n, **run_line(app, fields, request_id)}
        finally:
            REQUEST_ID.reset(token)
        results.append(result)
        if out is not None:
            out.write(json.dumps(result, sort_keys=True) + "\n")
    return results


def main(argv: list[str] | None = None) -> int:
    """``python -m bank.adapters.cli FILE [FILE...]`` (``-`` reads stdin).

    Exit 1 if any line was malformed or invalid (``invalid_command``). A business
    answer such as ``insufficient_funds`` or ``currency_mismatch`` is a result,
    not a failure of the batch: it is in the output and in the summary.
    """
    argv = sys.argv[1:] if argv is None else argv
    if not argv:
        print(__doc__.split("Usage")[1], file=sys.stderr)
        return 2
    app = build(Config.from_env(defaults={"legacy_base_ms": 2.0, "legacy_tail_ms": 1.0}))
    failed = errors = 0
    try:
        for name in argv:
            stream = sys.stdin if name == "-" else open(name, encoding="utf-8")
            with stream:
                results = run_batch(app, stream, sys.stdout, batch_id=name.rsplit("/", 1)[-1].split(".")[0])
            errors += sum(r["result"] == "error" for r in results)
            failed += sum(r.get("error") == "invalid_command" for r in results)
        summary = app.service.dispatch_notifications()
        print(json.dumps({"summary": {"adapters": app.adapters, "errors": errors, "invalid_lines": failed,
                                      "notifications_sent": summary["sent"]}}, sort_keys=True))
    finally:
        app.close()
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
