"""Unit: the operators' door and the Prometheus text.

Author: Animesh Kumar Dubey
"""

import json
from dataclasses import replace
from urllib.parse import quote

import pytest

from serving import fleet
from serving.admin import AdminDoor
from serving.doors import Request
from serving.gateway import Gateway
from serving.keys import Keys, make_login
from serving.memory import Memory
from serving.metrics import STATES, Requests, _line, expose, parse
from serving.settings import Limits, Scaling
from tests.helpers import ask, drawn, system, text

pytestmark = pytest.mark.unit

KEYS = Keys(b"L" * 32, b"A" * 32, b"H" * 32)


class Office:
    def __init__(self, lab=True, **changes):
        self.system = system(**{"small_servers": 1, "limits": Limits(tokens=10_000, running=5), **changes})
        self.system.keys = KEYS
        self.door = AdminDoor(self.system, lab)

    def __call__(self, method, path, body=None, role="operator", key=KEYS.admin):
        answers = []
        login = make_login(key, "oscar", self.system.loop.now, role=role)
        self.door.handle(
            Request(method, f"/admin/{path}", {"authorization": f"Bearer {login}"}, b"" if body is None else json.dumps(body).encode()),
            answers.append,
        )
        [answer] = answers
        return answer.status, answer.body


def test_a_viewer_looks_and_an_operator_changes():
    office = Office()
    assert office("GET", "status", role="viewer")[0] == 200
    assert office("POST", "servers", {}, role="viewer") == (403, {"error": "role", "message": "this needs the role operator"})
    assert office("GET", "status", role="boss")[0] == 403
    assert office("GET", "status", key=KEYS.login) == (401, {"error": "login"})
    assert office("POST", "servers", {})[0] == 200
    log = office("GET", "audit", role="viewer")[1]
    assert [(line["who"], line["what"], line["outcome"]) for line in log["audit"]] == [("oscar", "POST /admin/servers", "done")]
    assert [line["outcome"] for line in log["turned_away"]] == ["role", "role", "login"] and log["turned_away"][-1]["who"] == "nobody we know"


def test_the_status_of_everything():
    office = Office()
    ask(office.system, text("hello write 100 words"))
    office("POST", "servers")
    office.system.loop.run_until(2.0)
    status = office("GET", "status")[1]
    assert [s["name"] for s in status["servers"]] == ["large-1-1", "large-1-2", "small-1-1", "large-1-3"]
    assert status["servers"][0] == {
        "name": "large-1-1",
        "model": "large-1",
        "state": "ready",
        "since": 0.0,
        "inside": 1,
        "unread": 0,
        "breaker": "closed",
        "memory_free_pct": 99.8,
        "pace": 1.0,
    }
    assert "inside" not in status["servers"][3] and status["servers"][3]["state"] == "machine"
    assert (status["line"], status["inside"], status["usage_waiting"], status["weights"]) == (0, 1, 0, {"up": True, "slow": 1.0})
    assert status["autoscaler"] == {"on": True, "signal": None, "want": 0, "looked": 0.0}


def test_servers_come_and_go():
    office = Office(scaling=Scaling(signal=None, most=3))
    assert office("POST", "servers", {"model": "small-1"}) == (200, {"server": "small-1-2", "ready_in_s": 60.0})
    assert office("POST", "servers", {"model": "huge"})[0] == 404
    assert office("POST", "servers/large-1-2/retire") == (200, {"server": "large-1-2", "drain": True})
    assert "large-1-2" not in office.system.fleet.members
    assert office("POST", "servers/large-1-2/retire")[1] == {"error": "no_such_server"}
    assert office("POST", "servers/large-1-1/retire")[1]["error"] == "last_one"
    dead = office("POST", "servers")[1]["server"]
    office.system.loop.run_until(240.0)
    office.system.fleet.kill(dead)  # nobody has noticed yet, and it is no reason to send the other one home
    assert office("POST", "servers/large-1-1/retire")[1]["error"] == "last_one"
    assert office("POST", f"servers/{dead}/retire")[0] == 200
    assert office("POST", "servers/small-1-2/retire", {"drain": False})[1] == {"server": "small-1-2", "drain": False}  # it was not up yet
    for _ in range(4):
        assert office("POST", "servers")[0] == 200
    assert office("POST", "servers")[1]["error"] == "too_many"


def test_only_the_limit_that_is_named_changes():
    office = Office()
    assert office("POST", "limits/mia", {"tokens": 500}) == (200, {"customer": "mia", "requests": None, "tokens": 500, "running": 5})
    assert office("POST", "limits/mia", {"running": None})[1] == {"customer": "mia", "requests": None, "tokens": 500, "running": None}
    assert office.system.gateway.limiter.look("noor", 0.0)["tokens_a_minute"] == 10_000
    for body in ({}, {"tokens": 0}, {"tokens": -1}, {"tokens": 1e3}, {"tokens": 10**10}, {"speed": 1}, {"running": "5"}):
        assert office("POST", "limits/mia", body)[0] == 400
    assert office.system.gateway.limiter.look("mia", 0.0)["tokens_a_minute"] == 500


def test_the_door_gives_a_server_as_long_as_the_settings_say():
    office = Office(servers=2, scaling=Scaling(signal=None, drain_most=5.0))
    heard = [ask(office.system, drawn(100, 1_900, n, largest=2_000)) for n in range(2)]
    office.system.loop.run_until(1.0)
    office("POST", "servers/large-1-1/retire")
    office.system.loop.run_until(4.0)
    assert "large-1-1" in office.system.fleet.members
    office.system.loop.run_until(200.0)
    assert sorted(h.end.moves for h in heard) == [0, 1]


def test_the_audit_says_what_was_asked_and_how_it_ended(monkeypatch):
    office = Office()
    office("POST", "servers/nobody/retire", {"drain": False})
    office("POST", "limits/mia", {"tokens": 0})
    office("POST", "limits/mia", {"tokens": 5})
    office("POST", "limits/mia", {"tokens": 6}, role="viewer")
    monkeypatch.setattr(office.system.fleet, "order", lambda model: 1 / 0)
    with pytest.raises(ZeroDivisionError):
        office("POST", "servers")
    log = office("GET", "audit")[1]
    assert [(line["body"], line["outcome"]) for line in log["audit"]] == [
        ('{"drain": false}', "no_such_server"),
        ('{"tokens": 0}', "bad_request"),
        ('{"tokens": 5}', "done"),
        ("", "failed"),
    ]
    assert [(line["body"], line["outcome"]) for line in log["turned_away"]] == [('{"tokens": 6}', "role")]


def test_the_name_of_a_customer_may_be_anything():
    office = Office()
    name = "s\u00f8ren & s\u00f8n / k\u00f8benhavn"
    assert office("POST", f"limits/{quote(name, safe='')}", {"tokens": 1_000})[1]["customer"] == name
    assert office.system.gateway.limiter.look(name, 0.0)["tokens_a_minute"] == 1_000


def test_the_autoscaler_has_a_switch():
    office = Office()
    assert office("POST", "autoscaler/off") == (200, {"autoscaler": "off"}) and not office.system.autoscaler.on
    assert office("POST", "autoscaler/on")[1] == {"autoscaler": "on"} and office.system.autoscaler.on
    office.system.autoscaler.look()
    assert office("GET", "orders")[1] == {"orders": []}


def test_the_laboratory_is_closed_unless_it_is_opened():
    assert Office(lab=False)("POST", "lab/kill", {"server": "large-1-1"})[0] == 404


def test_the_laboratory_checks_everything_before_it_breaks_anything():
    office = Office()
    office("POST", "servers")
    for path, body, status in (
        ("kill", {}, 404),
        ("kill", {"server": "x"}, 404),
        ("kill", {"server": "large-1-3"}, 404),
        ("slow", {"server": "large-1-1", "times": 0}, 400),
        ("slow", {"server": "large-1-1", "times": float("nan")}, 400),
        ("slow", {"server": "large-1-1", "times": float("inf")}, 400),
        ("slow", {"server": "large-1-1", "times": 10**400}, 400),
        ("weights", {"times": -1, "up": False}, 400),
        ("weights", {"up": "no"}, 400),
        ("fire", {}, 404),
    ):
        assert office("POST", f"lab/{path}", body)[0] == status, body
    assert office.system.weights.up and office.system.weights.slow == 1.0 and all(s.alive and s.slow == 1.0 for s in office.system.fleet.servers())


def test_the_laboratory_breaks_things():
    office = Office()
    assert office("POST", "lab/slow", {"server": "large-1-1", "times": 5}) == (200, {"server": "large-1-1", "times": 5.0})
    assert office("POST", "lab/weights", {"times": 3, "up": False})[1] == {"times": 3.0, "up": False}
    assert office("POST", "lab/weights", {"up": True})[1] == {"times": 3.0, "up": True}  # what is not named stays
    assert office("POST", "lab/weights", {"times": 1})[1] == {"times": 1.0, "up": True} == office("POST", "lab/weights", {})[1]
    assert office("POST", "lab/kill", {"server": "large-1-1"})[1] == {"killed": "large-1-1"}
    assert office("POST", "lab/kill", {"server": "large-1-1"})[0] == 404  # it is dead already
    assert office("POST", "lab/usage", {"up": False})[1] == {"up": False, "waiting": 0}
    ask(office.system, text("hello write 3 words"))
    office.system.loop.run_until(1.0)
    assert office("GET", "status")[1]["usage_waiting"] == 1 and office("GET", "usage")[0] == 503
    assert office("POST", "lab/usage")[1] == {"up": True, "waiting": 0}
    assert office("GET", "usage")[1]["last"][0]["written"] == 3


@pytest.mark.parametrize(
    "method, path", [("GET", "nothing"), ("POST", "nothing"), ("POST", "autoscaler/maybe"), ("GET", "servers/x/retire"), ("GET", "")]
)
def test_pages_that_do_not_exist(method, path):
    assert Office()(method, path)[0] == 404


def test_other_paths_are_not_the_operators():
    office, answers = Office(), []
    login = make_login(KEYS.admin, "oscar", 0.0, role="operator")
    office.door.handle(Request("GET", "/other/status", {"authorization": f"Bearer {login}"}), answers.append)
    assert answers[0].status == 404


# -- metrics -------------------------------------------------------------------------------------------------------------
def test_every_series_shows_its_own_number():
    s, requests = system(small_servers=1, servers=2), Requests()
    requests.count("gateway", 200)
    requests.count("gateway", 200)
    requests.count("router", 503)
    g, r = s.gateway, s.router
    for n, finish in enumerate(Gateway.STATUS, 100):
        g.count[finish] = n
    g.count["asked"], g.inside, g.kept, g.missed, g.first_sum = 200, 201, 202, 203, 204.5
    g.first = [1, 2, 3, 4, 5, 6, 7, 8, 9]
    g.tokens.update(prompt=205, cached=206, written=207)
    r.count.update(moved=208, smaller=209, gone=210)
    s.autoscaler.want, s.autoscaler.looked, s.usage.lost = 211, -212.0, 213
    s.usage.waiting.extend([None] * 214)
    first, second, small = s.fleet.servers()
    for name, n in (("steps", 300), ("busy", 301.5), ("read", 302), ("again", 303), ("cached", 304), ("written", 305), ("put_back", 306)):
        setattr(first.count, name, n)
    for n in range(3):
        ask(s, drawn(200, 50, n))
    ask(s, drawn(200, 50, "j", kind="job"))
    s.loop.run_until(0.0)
    for _ in range(3):
        r.entries[second.name].breaker.result(0, False, 0.0)
    s.fleet.order(small.model)
    first.memory.grow(1_000)
    seen = parse(expose(s, requests))
    assert seen['http_requests_total{service="gateway",status="200"}'] == 2 and seen['http_requests_total{service="router",status="503"}'] == 1
    assert [seen[f'answers_total{{finish="{f}"}}'] for f in Gateway.STATUS] == list(range(100, 100 + len(Gateway.STATUS)))
    assert [seen[name] for name in ("answers_asked_total", "answers_inside", "chats_kept_total", "chats_missed_total", "first_word_seconds_sum")] == [
        204,
        205,
        202,
        203,
        204.5,
    ]
    edges = ("0.1", "0.25", "0.5", "1.0", "2.0", "5.0", "10.0", "30.0", "+Inf")
    assert [seen[f'first_word_seconds_bucket{{le="{e}"}}'] for e in edges] == [1, 3, 6, 10, 15, 21, 28, 36, 45] and seen[
        "first_word_seconds_count"
    ] == 45
    assert [seen[f'customer_tokens_total{{kind="{k}"}}'] for k in ("prompt", "cached", "written")] == [205, 206, 207]
    assert [
        seen[name]
        for name in (
            "moved_total",
            "smaller_total",
            "servers_gone_total",
            "autoscaler_want",
            "autoscaler_seconds_since_look",
            "usage_lost_total",
            "usage_waiting",
        )
    ] == [208, 209, 210, 211, 212, 213, 214]
    assert seen['requests_inside{kind="chat"}'] == 3 and seen['requests_inside{kind="job"}'] == 1 and seen["line"] == 0 and seen["autoscaler_on"] == 1
    assert (
        seen['servers{model="large-1",state="ready"}'] == 2
        and seen['servers{model="small-1",state="machine"}'] == 1
        and seen['servers{model="small-1",state="ready"}'] == 1
    )
    assert seen['breaker_open{server="large-1-2"}'] == 1 and seen['breaker_open{server="large-1-1"}'] == 0
    assert seen['batch{server="large-1-1"}'] + seen['batch{server="large-1-2"}'] == 4
    assert (
        seen['memory_held_tokens{server="large-1-1"}'] - seen['memory_held_tokens{server="large-1-2"}'] >= 1_000
        and seen['memory_limit_tokens{server="small-1-1"}'] == 120_000
    )
    assert [
        seen[name]
        for name in (
            "steps_total",
            "busy_seconds_total",
            "read_tokens_total",
            "read_again_tokens_total",
            "cached_tokens_total",
            "written_words_total",
            "put_back_total",
        )
    ] == [300, 301.5, 302, 303, 304, 305, 306]


def test_the_gauges_of_servers_and_states_do_not_mix_them_up():
    s = system(servers=3, small_servers=1)
    for n, member in enumerate(list(s.fleet.members.values())):
        member.server.memory = Memory(1_000 + n)
        member.server.memory.grow(100 + n)
        member.server.writing = [None] * (10 + n)
    for model, first in ((s.settings.model, 20), (s.settings.small, 30)):
        for n, state in enumerate(STATES):
            for _ in range(first + n - (3 if first == 20 else 1) * (state == "ready")):
                s.fleet.members[s.fleet.order(model)].state = state
    s.autoscaler.on = False
    seen = parse(expose(s, Requests()))
    names = ("large-1-1", "large-1-2", "large-1-3", "small-1-1")
    for series, first in (("batch", 10), ("memory_held_tokens", 100), ("memory_limit_tokens", 1_000)):
        assert [seen[f'{series}{{server="{name}"}}'] for name in names] == [first, first + 1, first + 2, first + 3]
    for model, first in (("large-1", 20), ("small-1", 30)):
        assert [seen[f'servers{{model="{model}",state="{state}"}}'] for state in STATES] == [first + n for n in range(5)]
    assert seen["autoscaler_on"] == 0


def test_every_family_says_what_it_is():
    """A counter that calls itself a gauge is drawn wrong, and an alarm on its rate never comes."""
    text = expose(system(small_servers=1), Requests())
    kinds = dict(line.split()[2:4] for line in text.splitlines() if line.startswith("# TYPE"))
    helped = [line.split()[2] for line in text.splitlines() if line.startswith("# HELP")]
    assert helped == list(kinds) and len(set(helped)) == len(helped)
    assert kinds.pop("first_word_seconds") == "histogram"
    for name, kind in kinds.items():
        assert kind == ("counter" if name.endswith("_total") else "gauge"), name


def test_a_breaker_has_three_states():
    s = system()
    breaker = s.router.entries["large-1-1"].breaker
    for _ in range(3):
        breaker.result(0, False, 0.0)
    seen = []
    for at in (0.0, 9.9, 10.0):
        s.loop.run_until(at)
        seen.append(parse(expose(s, Requests()))['breaker_open{server="large-1-1"}'])
    breaker.heard(breaker.enter(), 10.0)
    assert seen == [1, 1, 2] and parse(expose(s, Requests()))['breaker_open{server="large-1-1"}'] == 0


def test_what_servers_have_done_that_nobody_remembers_is_still_counted(monkeypatch):
    monkeypatch.setattr(fleet, "GONE", 2)
    s = system(servers=6)
    for n, server in enumerate(s.fleet.servers()):
        server.count.steps, server.count.gaps[0.1] = 10**n, 1
    for n in range(5):
        s.fleet.retire(f"large-1-{n + 1}", drain=False)
    assert len(s.fleet.done) == 2 and s.fleet.before.steps == 111 and s.fleet.before.gaps == {0.1: 3}
    assert parse(expose(s, Requests()))["steps_total"] == 111_111


def test_the_line_is_not_empty_when_nobody_has_a_place():
    s = system(servers=1, routing=replace(system().settings.routing, unread=1))
    for n in range(4):
        ask(s, drawn(own=n))
    assert parse(expose(s, Requests()))["line"] == 3


def test_a_dead_server_has_no_memory_to_show():
    s = system()
    s.fleet.kill("large-1-1")
    assert 'batch{server="large-1-1"}' not in parse(expose(s, Requests()))


def test_a_large_counter_is_not_rounded():
    assert _line("x_total", {}, 123_456_789_012) == "x_total 123456789012" and _line("x", {"a": "b"}, True) == 'x{a="b"} 1'


def test_no_customer_is_named():
    s = system()
    ask(s, text("secret write 3 words", customer="mia-corp"))
    s.loop.run_until(1.0)
    written = expose(s, Requests())
    assert "mia-corp" not in written and "secret" not in written
    assert all(line.startswith("#") or len(line.rsplit(" ", 1)) == 2 for line in written.splitlines())
