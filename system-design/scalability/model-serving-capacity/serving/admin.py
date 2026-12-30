"""The operators' door: look at the servers, order and retire them, set limits, switch the autoscaler.

Every order is written down before it is carried out, and afterwards how it ended. Everybody who is turned away is written
down as well, in a list of their own: a thousand refused calls must not push out the one order that matters.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from dataclasses import asdict, replace
from typing import TYPE_CHECKING, Any
from urllib.parse import unquote

from serving.doors import Door, Problem, Request, Respond, Response, answer_problems, fields
from serving.keys import Refused, read_login

if TYPE_CHECKING:
    from serving.live import LiveSystem

ROLES = {"viewer": 0, "operator": 1}
_NUMBER = (int, float)


class AdminDoor(Door):
    """``/admin/...`` with logins of its own. A viewer looks, an operator changes."""

    def __init__(self, system: LiveSystem, lab: bool = False) -> None:
        """``lab`` opens the calls that break something on purpose. Only ``make run`` and the tests do that."""
        self._system, self._lab = system, lab
        self.audit: deque[dict[str, Any]] = deque(maxlen=1_000)
        self.turned_away: deque[dict[str, Any]] = deque(maxlen=1_000)

    def _enter(self, request: Request, role: str) -> dict[str, Any]:
        """The line that says who is coming. For orders it is in the audit list."""
        now = self._system.loop.now
        try:
            claims = read_login(self._system.keys.admin, request.headers.get("authorization"), now)
        except Refused as refused:
            # Who it was nobody knows: what a bad login says about itself is not written down as if it were true.
            self.turned_away.append(self._line("nobody we know", request, str(refused)))
            raise
        if ROLES.get(claims.get("role", ""), -1) < ROLES[role]:
            self.turned_away.append(self._line(claims["name"], request, "role"))
            raise Problem(403, "role", f"this needs the role {role}")
        line = self._line(claims["name"], request, "begun")
        if role != "viewer":
            # Written before it is done. An order that fails half way must be in the log as well.
            self.audit.append(line)
        return line

    def _line(self, name: str, request: Request, outcome: str) -> dict[str, Any]:
        return {"at": round(self._system.loop.now, 3), "who": name, "what": f"{request.method} {request.path[:200]}",
                "body": request.body.decode("utf-8", "replace")[:200], "outcome": outcome}

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> None:
        """Answer one request of an operator."""
        # Split first: the name of a customer may have a slash in it, or anything else that a path has to write as %2F.
        path = [unquote(part) for part in request.path.partition("?")[0].split("/") if part]
        look = request.method == "GET"
        line = self._enter(request, "viewer" if look else "operator")
        try:
            if path[:1] != ["admin"]:
                raise Problem(404, "no_such_page")
            found = self._look(path[1:]) if look else self._change(path[1:], request.body)
        except Problem as problem:
            line["outcome"] = problem.response.body["error"]
            raise
        except Exception:
            line["outcome"] = "failed"
            raise
        line["outcome"] = "done"
        respond(Response(200, found))

    def _look(self, path: list[str]) -> Any:
        s = self._system
        match path:
            case ["status"]:
                return {"servers": self._servers(), "line": s.router.load()["waiting"], "inside": s.gateway.inside,
                        "autoscaler": {"on": s.autoscaler.on, "signal": s.settings.scaling.signal, "want": s.autoscaler.want,
                                       "looked": round(s.autoscaler.looked, 3)},
                        "weights": {"up": s.weights.up, "slow": s.weights.slow}, "usage_waiting": len(s.usage.waiting)}
            case ["audit"]:
                return {"audit": list(self.audit), "turned_away": list(self.turned_away)}
            case ["orders"]:
                return {"orders": list(s.autoscaler.log)[-100:]}
            case ["usage"]:
                try:
                    return {"last": s.usage.store.last(100)}
                except ConnectionError:
                    raise Problem(503, "usage_away", "the lines wait at the gateway") from None
        raise Problem(404, "no_such_page")

    def _servers(self) -> list[dict[str, Any]]:
        rows = []
        for member in self._system.fleet.members.values():
            entry = self._system.router.entries.get(member.name)
            row = {"name": member.name, "model": member.model.name, "state": member.state, "since": round(member.ordered, 3)}
            if entry is not None:
                report = self._system.router.view(entry)
                row |= {"inside": len(entry.trips), "unread": entry.unread, "breaker": entry.breaker.state(self._system.loop.now),
                        "memory_free_pct": round(100 * report.free / report.limit, 1), "pace": report.pace}
            rows.append(row)
        return rows

    def _change(self, path: list[str], body: bytes) -> Any:
        s = self._system
        match path:
            case ["servers"]:
                name = fields(body, model=str).get("model", s.settings.model.name)
                model = {m.name: m for m in (s.settings.model, s.settings.small)}.get(name)
                if model is None:
                    raise Problem(404, "no_such_model")
                if len(s.fleet.members) >= 2 * s.settings.scaling.most:
                    raise Problem(409, "too_many", "there are twice as many servers as the autoscaler may have")
                return {"server": s.fleet.order(model), "ready_in_s": round(model.start, 3)}
            case ["servers", name, "retire"]:
                drain = fields(body, drain=bool).get("drain", True)
                member = s.fleet.members.get(name)
                if member is None:
                    raise Problem(404, "no_such_server")
                others = [m for m in s.fleet.here(member.model.name, "ready") if m is not member and m.server is not None and m.server.alive]
                if member.state == "ready" and not others:
                    raise Problem(409, "last_one", "order another one first")
                s.fleet.retire(name, drain, s.settings.scaling.drain_most)
                return {"server": name, "drain": drain}
            case ["autoscaler", ("on" | "off") as position]:
                fields(body)
                s.autoscaler.switch(position == "on")
                return {"autoscaler": position}
            case ["limits", customer]:
                return self._set_limits(customer, body)
            case ["lab", what] if self._lab:
                return self._break(what, body)
        raise Problem(404, "no_such_page")

    def _set_limits(self, customer: str, body: bytes) -> Any:
        kinds = (int, type(None))
        wanted = fields(body, tokens=kinds, requests=kinds, running=kinds)
        if not wanted:
            raise Problem(400, "bad_request", "name a limit: tokens, requests or running")
        if any(v is not None and not 1 <= v <= 1_000_000_000 for v in wanted.values()):
            raise Problem(400, "bad_request", "a limit is from 1 to 1000000000, or null for none")
        limiter = self._system.gateway.limiter
        # Only what is named changes. Whoever raises the tokens must not lift another limit by accident.
        limits = replace(limiter.own.get(customer, limiter.limits), **wanted)
        limiter.set(customer, limits, self._system.loop.now)
        return {"customer": customer, **{k: v for k, v in asdict(limits).items() if k in ("tokens", "requests", "running")}}

    def _break(self, what: str, body: bytes) -> Any:
        s = self._system
        match what:
            case "kill" | "slow":
                given = fields(body, server=str, times=_NUMBER)
                member = s.fleet.members.get(given.get("server", ""))
                if member is None or member.server is None or not member.server.alive:
                    raise Problem(404, "no_such_server", "it does not exist, or it is not up")
                if what == "kill":
                    s.fleet.kill(member.name)
                    return {"killed": member.name}
                member.server.slow = self._times(given)
                return {"server": member.name, "times": member.server.slow}
            case "weights":
                # Only what is named changes, as everywhere here.
                given = fields(body, times=_NUMBER, up=bool)
                times = self._times({"times": s.weights.slow, **given})
                s.weights.slow, s.weights.up = times, given.get("up", s.weights.up)
                return {"times": times, "up": s.weights.up}
            case "usage":
                s.usage.store.up = fields(body, up=bool).get("up", True)
                s.usage.flush()
                return {"up": s.usage.store.up, "waiting": len(s.usage.waiting)}
        raise Problem(404, "no_such_page")

    @staticmethod
    def _times(given: dict[str, Any]) -> float:
        times = given.get("times", 1.0)
        # NaN is above and below nothing, so it is refused too.
        if not 0.1 <= times <= 100:
            raise Problem(400, "bad_request", "times is from 0.1 to 100")
        return float(times)
