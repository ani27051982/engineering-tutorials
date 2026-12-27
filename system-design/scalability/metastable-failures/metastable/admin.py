"""The operators' door: look, press the button, move a lever by hand.

Every order is written down before it is carried out, and everybody who is turned away as well, in a list of their
own: a thousand refused calls must not push out the one order that matters.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from collections.abc import Callable
from dataclasses import asdict
from typing import Any

from metastable.doors import Problem, Request, Respond, Response, answer_problems, fields
from metastable.guard import Guard
from metastable.keys import Keys, Refused, read_login
from metastable.watching import STATES

ROLES = {"viewer": 0, "operator": 1}
#: What each call of the laboratory may be told. Which numbers make sense is checked by the call itself.
LAB_FIELDS: dict[str, dict[str, Any]] = {
    "shock": {"depth": (int, float), "seconds": (int, float), "flush": (int, float), "where": str},
    "people": {"per_second": (int, float)}}


class AdminDoor:
    """``/admin/...`` with logins of its own. A viewer reads, an operator changes."""

    def __init__(self, guard: Guard, keys: Keys, lab: dict[str, Callable[..., Any]] | None = None,
                 set_price: Callable[[int, str, int], Any] | None = None) -> None:
        """``lab`` holds the calls that break something on purpose. Only ``make run`` and the tests give any."""
        self._guard, self._keys, self._lab, self._set_price = guard, keys, lab or {}, set_price
        self.audit: deque[dict[str, Any]] = deque(maxlen=1_000)
        self.turned_away: deque[dict[str, Any]] = deque(maxlen=1_000)

    def _enter(self, request: Request, role: str) -> str:
        try:
            claims = read_login(self._keys.admin, request.headers.get("authorization"), self._guard.now())
        except Refused as refused:
            # Who it was nobody knows: what a bad login says about itself is not written down as if it were true.
            self.turned_away.append(self._line("nobody we know", request, str(refused)))
            raise
        name = claims["name"]
        if ROLES.get(claims.get("role"), -1) < ROLES[role]:
            self.turned_away.append(self._line(name, request, "role"))
            raise Problem(403, "role", f"this needs the role {role}")
        if role != "viewer":
            # Written before it is done. An order that fails half way must be in the log as well.
            self.audit.append(self._line(name, request, "allowed"))
        return name

    def _line(self, name: str, request: Request, outcome: str) -> dict[str, Any]:
        return {"at": round(self._guard.now(), 3), "who": name, "what": f"{request.method} {request.path[:200]}",
                "body": request.body.decode("utf-8", "replace")[:200], "outcome": outcome}

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> None:
        """Answer one request of an operator."""
        path = [part for part in request.path.partition("?")[0].split("/") if part][1:]
        if request.method == "GET":
            self._enter(request, "viewer")
            with self._guard.lock:
                seen = self._look(path)
            respond(Response(200, seen))
        else:
            name = self._enter(request, "operator")
            with self._guard.lock:
                changed = self._change(name, path, request.body)
            respond(Response(200, changed))

    def _look(self, path: list[str]) -> Any:
        guard = self._guard
        match path:
            case ["status"]:
                limits = guard.judge.capacity() if guard.judge.last else None
                return {"state": guard.state, "meaning": STATES[guard.state], "guard": "on" if guard.on else "off",
                        "in_charge": guard.notebook.leader(guard.now()), "term": guard.notebook.term,
                        "advertised": round(limits.advertised, 1) if limits else None,
                        "hidden": round(limits.hidden, 1) if limits else None,
                        "load": round(guard.judge.load(), 1) if limits else None,
                        "recovery": asdict(guard.notebook.recovery)}
            case ["audit"]:
                return {"audit": list(self.audit), "turned_away": list(self.turned_away)}
            case ["log"]:
                return {"steps": list(guard.log)[-100:]}
        raise Problem(404, "no_such_page")

    def _change(self, name: str, path: list[str], body: bytes) -> Any:
        guard = self._guard
        match path:
            case ["recover"]:
                fields(body)
                if guard.on and guard.notebook.recovery.step != "idle":
                    # With the guard switched off nobody goes on with it, and the button may begin it again.
                    raise Problem(409, "already_recovering")
                if not guard.judge.last:
                    raise Problem(409, "not_ready", "the guard has not seen the shop yet, and does not know how far to close the door")
                term = self._take_over(name)
                try:
                    began = guard.begin(term, f"asked for by {name}")
                finally:
                    guard.notebook.release(term)  # a person begins, and the guard goes on
                return {"began": began, "goes_on_by_itself": began and guard.on}
            case ["levers"]:
                wanted = fields(body, limit=(int, float, type(None)), retries=bool)
                if not wanted:
                    raise Problem(400, "bad_request", "name a lever: limit, retries, or both")
                limit = wanted.get("limit")
                if limit is not None and not 0 < limit <= 1_000_000:
                    raise Problem(400, "bad_request", "limit is a rate above 0, or null for none")
                term = self._take_over(name)
                ended = guard.leave_it_to(term, name)
                # Only what is named moves. Whoever switches the retries on must not open the door by accident.
                if "limit" in wanted:
                    guard.fleet.set_limit(term, limit)
                if "retries" in wanted:
                    guard.fleet.set_retries(term, wanted["retries"])
                return {**wanted, "ended_a_recovery": ended}
            case ["empty"]:
                fields(body)
                return {"thrown_away": guard.fleet.empty(self._take_over(name))}
            case ["warm"]:
                wanted = fields(body, popular=int, lanes=int)
                popular, lanes = wanted.get("popular", guard.plan.popular), wanted.get("lanes", 1)
                if not (0 < popular <= 100_000 and 0 < lanes <= guard.settings.db_limit):
                    raise Problem(400, "bad_request", "popular from 1, lanes from 1 to the limit of the database")
                return {"still_to_load": guard.fleet.warm(self._take_over(name), popular, lanes)}
            case ["guard", ("on" | "off") as position]:
                guard.on = position == "on"
                return {"guard": position}
            case ["products", product] if self._set_price:
                price = fields(body, price_cents=int).get("price_cents", 0)
                if not 0 < price <= 10_000_000:
                    raise Problem(400, "bad_request", "price_cents is from 1 to 10000000")
                row = self._set_price(guard.notebook.term, product, price)
                if row is None:
                    raise Problem(404, "no_such_product")
                return row
            case ["lab", what] if what in self._lab:
                return self._lab[what](**fields(body, **LAB_FIELDS[what]))
        raise Problem(404, "no_such_page")

    def _take_over(self, name: str) -> int:
        """A person outranks the guard: a new term, so that no older order of a guard is taken any more."""
        return self._guard.notebook.take_over(f"operator {name}", self._guard.now(), self._guard.plan.lease)
