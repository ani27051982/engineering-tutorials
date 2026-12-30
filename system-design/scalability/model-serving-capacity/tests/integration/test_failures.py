"""The failure tests over real HTTP: a server dies in the middle of its answers, and a flood of long prompts.

And the smaller troubles: the autoscaler is down, the weights come slowly, a customer hangs up, a server only pretends
to work.

Author: Animesh Kumar Dubey
"""

import socket
from collections import Counter
from dataclasses import replace

import pytest

from serving.metrics import parse
from serving.settings import Limits, Routing, Scaling
from tests.integration.conftest import CALM, SLOW, wait_for

pytestmark = pytest.mark.integration


def test_a_server_dies_in_the_middle_of_its_answers(stage):
    s = stage()
    people = [s.person(f"question number {n} write {40 + n} words", f"c-{n % 4}") for n in range(12)]
    s.until(lambda: all(len(p.at) >= 5 for p in people))
    victim = s.busy()
    held = len(s.system.router.entries[victim].trips)
    assert s.admin("POST", "lab/kill", {"server": victim}) == (200, {"killed": victim})
    died = s.now
    s.go(40)
    moves = Counter()
    for n, person in enumerate(people):
        answer = person.check()  # nothing twice, nothing missing, and the words that nobody disturbed would have been
        assert answer.end["finish"] == "stop" and answer.end["words"] == 40 + n == len(answer.words)
        moves[answer.end["moves"]] += 1
        gap = max(b - a for a, b in zip(person.at, person.at[1:]))
        assert gap < 3.0, "nobody waits for a server that is dead"
    assert moves == {0: 12 - held, 1: held} and held >= 4
    # Reading again cost tokens: the prompts and every word that was out already.
    metrics = parse(s.ask("GET", "/metrics")[2])
    assert metrics["moved_total"] == held and metrics["read_again_tokens_total"] >= held * (6 + 5)
    # And nobody goes there any more, though nobody has told the router.
    assert victim not in s.system.router.entries and died < s.now
    s.at_rest()


def test_an_answer_that_nobody_can_finish_ends_with_a_word_about_it(stage):
    s = stage(replace(CALM, servers=1, routing=Routing(age=1.0, move_patience=5.0)))
    streamed, whole = s.person("one write 80 words"), s.person({"prompt": "two write 80 words", "stream": False})
    s.until(lambda: len(streamed.at) >= 10)
    s.admin("POST", "lab/kill", {"server": "large-1-1"})
    s.go(10)
    answer = streamed.check()
    assert answer.status == 200 and answer.end["finish"] == "interrupted" and answer.end["words"] == len(answer.words) >= 10
    assert whole.result().status == 503 and whole.result().error["error"] == "interrupted" and whole.result().error["words"] >= 9
    s.at_rest()


FLOOD = " ".join(f"line-{n}" for n in range(2_400))


def flooded(stage, limits, routing):
    """Eight people ask something short every few seconds, while one customer sends long prompts all the time."""
    s = stage(replace(CALM, limits=limits, routing=routing))
    others, flood = [], []
    for second in range(24):
        if second % 2 == 0:
            others.append(s.person(f"question {second} write 6 words", f"c-{second % 8}"))
        if second >= 4:
            flood += [s.person(f"{second} {n} {FLOOD} write 6 words", "flood") for n in range(2)]
        s.go(1.0)
    s.go(60)
    waited = [p.at[0] - p.came for p in others if p.result().status == 200]
    return s, others, flood, waited


def test_a_flood_of_long_prompts_drowns_everybody_if_nobody_stops_it(stage):
    plain = Routing(age=1.0, fair=False, longs=None, unread=None, patience=1e6)
    s, others, flood, waited = flooded(stage, Limits(tokens=None, running=None), plain)
    assert len(waited) == 12 and max(waited) > 20
    s.at_rest()


def test_a_flood_of_long_prompts_with_limits_and_a_fair_line(stage):
    s, others, flood, waited = flooded(stage, Limits(tokens=12_000, running=10), Routing(age=1.0))
    assert len(waited) == 12 and max(waited) < 4
    for person in others:
        assert person.check().end["finish"] == "stop"
    results = Counter("answered" if p.result().status == 200 else p.result().error["error"] for p in flood)
    assert set(results) == {"answered", "token_limit"} and results["token_limit"] > 20 and results["answered"] >= 4
    for person in flood:
        if person.result().status == 429:
            assert int(person.result().headers["retry-after"]) >= 1
        else:
            person.check()
    # The limit holds: a full bucket at the beginning, and what the time since has brought.
    assert s.system.usage.store.sums("flood")["used"] <= 12_000 * (1 + s.now / 60)
    s.at_rest()


def test_the_autoscaler_is_down_that_day(stage):
    s = stage(replace(CALM, scaling=replace(CALM.scaling, signal="inside", target=1.0)))
    assert s.admin("POST", "autoscaler/off")[0] == 200
    people = [s.person(f"question {n} write 20 words", f"c-{n}") for n in range(8)]
    s.go(30)
    assert all(p.check().end["finish"] == "stop" for p in people)
    assert len(s.system.fleet.members) == 2 and s.admin("GET", "orders")[1] == {"orders": []}
    assert parse(s.ask("GET", "/metrics")[2])["autoscaler_seconds_since_look"] == 30.0
    s.admin("POST", "autoscaler/on")
    more = [s.person(f"question {n} write 60 words", f"c-{n}") for n in range(8)]
    s.go(2)
    assert len(s.system.fleet.members) == 5
    s.go(60)
    assert all(p.check().end["finish"] == "stop" for p in more)
    s.at_rest()


def test_the_weights_come_slowly_while_a_server_starts(stage):
    s = stage(replace(CALM, servers=1))
    s.admin("POST", "lab/weights", {"times": 5})
    name = s.admin("POST", "servers", {})[1]["server"]
    people = [s.person(f"question {n} write 30 words", f"c-{n}") for n in range(4)]

    def state():
        return next(row for row in s.admin("GET", "status", role="viewer")[1]["servers"] if row["name"] == name)["state"]

    s.go(SLOW.start + 1)
    assert state() == "weights"  # it should be ready by now, and everybody is served all the same
    s.admin("POST", "lab/weights", {"up": False})
    s.go(20)
    assert state() == "weights" and all(p.check().end["finish"] == "stop" for p in people)
    s.admin("POST", "lab/weights", {"up": True, "times": 1})
    s.until(lambda: state() == "ready", 10)
    late = [s.person(f"late {n} write 5 words", f"c-{n}") for n in range(4)]
    s.go(5)
    assert {line["customer"] for line in s.admin("GET", "usage")[1]["last"]} == {f"c-{n}" for n in range(4)}
    assert all(p.check().end["finish"] == "stop" for p in late) and s.system.router.entries[name].sent > 0
    s.at_rest()


def test_a_customer_hangs_up_in_the_middle_and_the_server_stops_at_the_next_step(stage):
    s = stage(replace(CALM, servers=1))
    stays, leaves = s.person("a write 30 words"), s.person("b write 400 words", "noor", leaves_after=7)
    s.until(lambda: len(leaves.at) == 7)
    s.loop.settle()
    left = s.now
    server = s.server()
    s.go(0.25)  # one step is running; after it the place is free
    assert [run.work.customer for run in server.batch] == ["mia"] and server.memory.held < 40
    s.go(10)
    [line] = [line for line in s.system.usage.store.last(10) if line["customer"] == "noor"]
    assert line["finish"] == "closed" and line["written"] == 7 and line["seconds"] <= left + 0.25
    assert stays.check().end["finish"] == "stop" and leaves.check().end is None
    s.at_rest()


def test_customers_who_leave_while_they_wait_leave_no_trace(stage):
    s = stage(replace(CALM, servers=1, routing=Routing(age=1.0, unread=1, patience=100.0)))
    s.admin("POST", "lab/slow", {"server": "large-1-1", "times": 100})
    sockets = []
    for n in range(3):
        waiting = socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30)
        body = b'{"prompt": "hello there write 5 words"}'
        waiting.sendall(
            b"POST /v1/answers HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n%b"
            % (s.login(f"c-{n}").encode(), len(body), body)
        )
        sockets.append(waiting)
    wait_for(lambda: s.system.gateway.inside == 3)
    for one in sockets:
        one.close()
    wait_for(lambda: s.system.gateway.inside == 0 and not s.system.router._trips)
    s.go(50)
    metrics = parse(s.ask("GET", "/metrics")[2])
    assert metrics['answers_total{finish="closed"}'] == 3 == metrics['http_requests_total{service="gateway",status="499"}']
    s.at_rest()


def test_a_server_that_accepts_and_never_says_a_word_is_a_dead_one(stage):
    s = stage()
    with socket.create_server(("127.0.0.1", 0)) as dumb:
        for name in ("large-1-1", "large-1-2"):
            way = s.system.router.entries[name].client
            way.port, way.patience, way.report_patience = dumb.getsockname()[1], 0.3, 0.3
        s.admin("POST", "servers", {})
        person = s.person("hello write 5 words")
        s.go(3)
        assert set(s.system.router.entries) == set() and s.system.router.count["gone"] == 2
        s.go(10)
    assert person.check().end["finish"] == "stop" and person.result().end["moves"] == 2
    assert {row["name"] for row in s.admin("GET", "status")[1]["servers"]} == {"large-1-3"}
    s.at_rest()


def test_a_dead_router_is_an_answer_too(stage):
    s = stage()
    s.system.ports["router"].close()
    person = s.person("hello write 5 words")
    s.go(1)
    assert person.result().status == 503 and person.result().error == {"error": "lost"}


def test_a_router_that_dies_in_the_middle_ends_the_answers(stage):
    s = stage()
    person = s.person("hello write 50 words")
    s.until(lambda: len(person.at) >= 5)
    s.system.ports["router"].close()
    s.go(1)
    answer = person.check()
    assert answer.status == 200 and answer.end["finish"] == "lost" and answer.end["words"] == len(answer.words)


def test_the_scaler_replaces_a_dead_server_and_retires_one_without_cutting_an_answer(stage):
    s = stage(replace(CALM, scaling=Scaling(signal="inside", target=2.0, spare=0, least=1, most=4, every=1.0, calm=5.0)))
    people = [s.person(f"question {n} write 100 words", f"c-{n}") for n in range(6)]
    s.go(2)
    s.admin("POST", "lab/kill", {"server": s.busy()})
    s.go(60)
    for person in people:
        assert person.check().end["finish"] == "stop"
    s.go(300)
    assert len(s.system.fleet.here("large-1", "ready")) == 1 and len(s.system.fleet.members) == 1
    what = Counter(line["what"] for line in s.admin("GET", "orders")[1]["orders"])
    assert what["order"] >= 2 and what["retire"] >= 2
    assert sum(p.result().end["moves"] for p in people) <= 6
    s.at_rest()
