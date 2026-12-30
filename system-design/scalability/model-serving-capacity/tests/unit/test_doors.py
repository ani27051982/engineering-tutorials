"""Unit: keys, and what each door answers. No network, only requests and responses.

Author: Animesh Kumar Dubey
"""

import json
from dataclasses import replace

import pytest

from serving.doors import CustomerDoor, ModelDoor, Request, RouterDoor, Stream, end_from_json, work_from_json, work_to_json
from serving.keys import Keys, Once, Refused, check_call, make_login, read_login, sign_call
from serving.prompts import Text
from serving.settings import Limits, Routing
from serving.work import End, Work
from tests.helpers import system, undisturbed

pytestmark = pytest.mark.unit

KEYS = Keys(b"L" * 32, b"A" * 32, b"H" * 32)


# -- keys --------------------------------------------------------------------------------------------------------------
def test_keys_come_from_the_environment_or_are_random():
    keys = Keys.from_env({"LOGIN_KEY": "x" * 32})
    assert keys.login == b"x" * 32 and len(keys.admin) == 32 and keys.admin != keys.hop != Keys.from_env({}).hop
    with pytest.raises(ValueError, match="HOP_KEY"):
        Keys.from_env({"HOP_KEY": "short"})


def test_a_login_says_who_and_until_when():
    login = make_login(KEYS.login, "mia", 100.0, 60, kind="chat")
    assert read_login(KEYS.login, f"Bearer {login}", 159.9) == {"name": "mia", "until": 160.0, "kind": "chat"}
    with pytest.raises(Refused, match="login_expired"):
        read_login(KEYS.login, f"Bearer {login}", 160.0)


@pytest.mark.parametrize(
    "header",
    [
        None,
        "",
        "Bearer",
        "Bearer x",
        "Bearer x.y",
        "Bearer é.é",
        "Basic {login}",
        "Bearer: {login}",
        "Bearer x{login}",
        "Bearer {payload}.",
        "Bearer {payload}.{payload}",
    ],
)
def test_whatever_is_not_a_login_is_refused(header):
    login = make_login(KEYS.login, "mia", 0.0)
    header = header and header.format(login=login, payload=login.split(".")[0])
    with pytest.raises(Refused, match="^login$"):
        read_login(KEYS.login, header, 0.0)
    with pytest.raises(Refused):
        read_login(KEYS.admin, f"Bearer {login}", 0.0)


@pytest.mark.parametrize("scheme", ["Bearer", "bearer", "BEARER"])
def test_the_word_before_a_login_is_written_as_anybody_likes(scheme):
    assert read_login(KEYS.login, f"{scheme} {make_login(KEYS.login, 'mia', 0.0)}", 0.0)["name"] == "mia"


def test_a_signed_call_is_good_once():
    once, stamps = Once(), []
    for _ in range(3):
        call = sign_call(KEYS.hop, "router", "/ask", b"x", 100.0)
        stamps.append(check_call(KEYS.hop, "router", "/ask", b"x", call, 100.0))
        once.check(stamps[-1], 100.0)
    assert len(set(stamps)) == 3  # the same call at the same moment, three times, and nobody is mistaken for a copy
    once = Once()
    once.check(stamps[0], 100.0)
    for now in (100.0, 119.0):
        with pytest.raises(Refused, match="repeated"):
            once.check(stamps[0], now)
    once.check("later", 121.0)
    assert list(once._had) == ["later"]  # an old signature is refused as such, so it need not be remembered


def test_a_receiver_remembers_a_bounded_number_of_calls():
    once = Once(most=3)
    for n in range(10):
        once.check(str(n), 0.0)
        assert len(once._had) <= 3


def test_a_signed_call_is_good_for_one_receiver_one_path_one_body_and_ten_seconds():
    good = sign_call(KEYS.hop, "router", "/ask", b"x", 100.0)
    check_call(KEYS.hop, "router", "/ask", b"x", good, 110.0)
    for to, path, body, header, now in (
        ("other", "/ask", b"x", good, 100),
        ("router", "/other", b"x", good, 100),
        ("router", "/ask", b"y", good, 100),
        ("router", "/ask", b"x", good.replace("100.000", "105.000"), 100),
        ("router", "/ask", b"x", good.replace("-", "-0"), 100),
        ("router", "/ask", b"x", None, 100),
        ("router", "/ask", b"x", "é:é", 100),
    ):
        with pytest.raises(Refused, match="unsigned"):
            check_call(KEYS.hop, to, path, body, header, now)
    for now in (110.1, 89.9):
        with pytest.raises(Refused, match="old_signature"):
            check_call(KEYS.hop, "router", "/ask", b"x", good, now)
    with pytest.raises(Refused, match="unsigned"):
        check_call(KEYS.hop, "router", "/ask", b"x", good, 100.0, "GET")


# -- the door for customers ----------------------------------------------------------------------------------------------
class Reception:
    """The customers' door of a whole system."""

    def __init__(self, **changes):
        self.system = system(**changes)
        self.door = CustomerDoor(self.system.gateway, KEYS, lambda: "metrics 1\n", {"house": " ".join(f"rule{n}" for n in range(250))})

    def knock(self, method, path, body=None, login="mia", kind="chat", raw=None, wait=60.0):
        answers = []
        headers = {"authorization": "Bearer " + make_login(KEYS.login, login, self.system.loop.now, kind=kind)} if login else {}
        data = raw if raw is not None else b"" if body is None else json.dumps(body).encode()
        self.hang_up = self.door.handle(Request(method, path, headers, data), answers.append)
        self.system.loop.run_until(self.system.loop.now + wait)
        return answers

    def ask(self, body, **more):
        [answer] = self.knock("POST", "/v1/answers", body, **more)
        return answer


def heard(answer):
    """The events of a stream."""
    parts, state = answer.body.take(0)
    events = [event.split("\n") for event in parts.decode().strip().split("\n\n")]
    return [(name.removeprefix("event: "), json.loads(data.removeprefix("data: "))) for name, data in events], state


def test_an_answer_comes_word_by_word():
    answer = Reception().ask({"prompt": "hello write 3 words"})
    events, state = heard(answer)
    assert (
        answer.status == 200
        and answer.body.kind == "text/event-stream"
        and answer.headers == {"X-Request-Id": "r-000001", "Cache-Control": "no-store"}
    )
    assert [e[1] for e in events[:3]] == [{"n": n + 1, "word": w} for n, w in enumerate(undisturbed("hello write 3 words", 3))]
    assert events[3] == (
        "end",
        {"id": "r-000001", "finish": "stop", "model": "large-1", "prompt_tokens": 4, "cached_tokens": 0, "words": 3, "moves": 0},
    )
    assert state == "done" and len(events) == 4


def test_or_all_at_once():
    answer = Reception().ask({"prompt": "hello write 3 words", "stream": False, "largest": 2})
    assert answer.status == 200 and answer.body["answer"].split() == undisturbed("hello write 3 words", 2) and answer.body["finish"] == "length"


def test_pages_that_need_no_question():
    r = Reception()
    assert r.knock("GET", "/health", login=None)[0].body == {"status": "ok"}
    assert r.knock("GET", "/metrics", login=None)[0].body == "metrics 1\n"
    assert r.knock("GET", "/v1/usage", login=None)[0].status == 401
    r.ask({"prompt": "hello write 3 words"})
    usage = r.knock("GET", "/v1/usage?x=1")[0].body
    assert usage == {
        "customer": "mia",
        "requests": 1,
        "used": 7,
        "cached": 0,
        "written": 3,
        "tokens_a_minute": None,
        "tokens_left": None,
        "running": 0,
    }
    assert r.knock("GET", "/v1/usage", login="noor")[0].body["requests"] == 0
    for method, path in (("GET", "/"), ("GET", "/v1/answers"), ("POST", "/health"), ("GET", "/v1/usage/mia")):
        assert r.knock(method, path)[0].status == 404


@pytest.mark.parametrize(
    "body, message",
    [
        ({}, "prompt is missing"),
        ({"prompt": " \n "}, "prompt is missing"),
        ({"prompt": 5}, "wrong type"),
        ({"prompt": "x", "priority": "chat"}, "unknown field"),
        ({"prompt": "x", "largest": 0}, "from 1 to"),
        ({"prompt": "x", "largest": 2_001}, "from 1 to"),
        ({"prompt": "x", "largest": 10**400}, "from 1 to"),
        ({"prompt": "x", "largest": True}, "wrong type"),
        ({"prompt": "x", "largest": 5.0}, "wrong type"),
        ({"prompt": "x", "largest": float("nan")}, "wrong type"),
        ({"prompt": "x", "stream": 1}, "wrong type"),
        ({"prompt": "x", "beginning": "nobody"}, "no published beginning"),
        ({"prompt": "a \ud800 b"}, "prompt is not text"),
        ({"prompt": "x", "beginning": "\udfff"}, "beginning is not text"),
        ({"prompt": "x", "\ud800": 1}, "unknown field"),
        ([], "JSON object"),
    ],
)
def test_what_makes_no_sense_is_refused_before_it_costs_anything(body, message):
    r = Reception()
    answer = r.ask(body)
    assert answer.status == 400 and message in answer.body["message"] and r.system.gateway.count["asked"] == 0


@pytest.mark.parametrize("raw", [b"{", b"\xff\xfe", b"[" * 100_000, b'{"prompt": "x", "largest": ' + b"9" * 5_000 + b"}"])
def test_what_is_not_json_is_refused(raw):
    assert Reception().ask(None, raw=raw).body["message"] == "the body is not JSON"


def test_only_the_published_part_of_a_prompt_is_shared():
    """The words after a published beginning are the customer's own, also if somebody else sends the very same."""
    r = Reception(servers=1)
    private = " ".join(f"private{n}" for n in range(200))
    cached = []
    for who in ("mia", "noor", "mia"):
        answer = r.ask({"beginning": "house", "prompt": f"{private} write 5 words", "stream": False}, login=who)
        cached.append(answer.body["cached_tokens"])
    # Of 250 words of the house two blocks are full and public. The third block holds words of the customer already.
    assert cached == [0, 200, 400]


def test_a_customer_can_refuse_the_smaller_model():
    for asked, model in (({}, "small-1"), ({"or_smaller": True}, "small-1"), ({"or_smaller": False}, "")):
        r = Reception(servers=0, small_servers=1, routing=Routing(smaller_after=1.0, patience=5.0))
        answer = r.ask({"prompt": "hello write 5 words", "stream": False, **asked})
        assert (answer.status, answer.body.get("model", "")) == ((200, model) if model else (503, "")), asked


def test_what_was_used_is_not_known_without_the_store():
    r = Reception()
    r.system.usage.store.up = False
    [answer] = r.knock("GET", "/v1/usage")
    assert answer.status == 503 and answer.body["error"] == "usage_away"


def test_a_stream_can_begin_without_a_word_and_then_tells_an_error_at_its_end():
    r = Reception(servers=0, routing=Routing(patience=5.0))
    for stream in (True, False):
        answers = r.knock("POST", "/v1/answers", {"prompt": "hello write 5 words", "stream": stream}, wait=1.0)
        r.hang_up.begin()
        r.hang_up.begin()  # twice is once
        assert len(answers) == stream
        r.system.loop.run_until(r.system.loop.now + 10)
        [answer] = answers
        if stream:
            [(name, data)], state = heard(answer)
            assert (answer.status, name, data["finish"], data["retry_after"], state) == (200, "end", "busy", 2, "done")
        else:  # an answer in one piece has nothing to begin with
            assert answer.status == 503 and answer.headers["Retry-After"] == "2"


def test_nobody_can_make_themselves_more_important_but_less():
    r = Reception()
    for kind, given, logged in (("chat", {}, "chat"), ("job", {}, "job"), ("job", {"job": False}, "job"), ("chat", {"job": True}, "job")):
        r.ask({"prompt": "hello write 3 words", **given}, kind=kind)
        assert r.system.usage.store.last(1)[0]["kind"] == logged
    assert r.knock("POST", "/v1/answers", {"prompt": "x"}, kind="admin")[0].body == {"error": "login"}


def test_the_status_of_an_answer_that_never_began():
    r = Reception(limits=Limits(tokens=500, running=None))
    first, _ = first_answer(r, {"prompt": "hello write 50 words", "largest": 480})
    second = r.ask({"prompt": "hello write 50 words", "largest": 480}, wait=0.0)
    assert first == [] and second.status == 429 and second.body == {"error": "token_limit"}
    assert second.headers == {"X-Request-Id": "r-000002", "Retry-After": "57"}
    assert r.ask({"prompt": "hello", "largest": 700}).status == 413


def first_answer(r, body):
    answers = []
    headers = {"authorization": "Bearer " + make_login(KEYS.login, "mia", 0.0, kind="chat")}
    hang_up = r.door.handle(Request("POST", "/v1/answers", headers, json.dumps(body).encode()), answers.append)
    return answers, hang_up


def test_an_answer_that_breaks_off_says_so_at_its_end():
    for stream in (True, False):
        r = Reception(servers=1)
        answers, _ = first_answer(r, {"prompt": "hello write 200 words", "stream": stream})
        r.system.loop.run_until(1.0)
        r.system.fleet.kill("large-1-1")
        r.system.loop.run_until(60.0)
        if stream:
            events, state = heard(answers[0])
            assert (
                events[-1][0] == "end"
                and events[-1][1]["finish"] == "interrupted"
                and len(events) - 1 == events[-1][1]["words"] > 10
                and state == "done"
            )
        else:
            assert answers[0].status == 503 and answers[0].body["error"] == "interrupted"
            assert answers[0].body["answer"].split() == undisturbed("hello write 200 words", 200)[: answers[0].body["words"]]


def test_a_customer_who_hangs_up_stops_the_server():
    r = Reception(servers=1)
    answers, hang_up = first_answer(r, {"prompt": "hello write 200 words"})
    r.system.loop.run_until(1.0)
    hang_up()
    r.system.loop.run_until(1.1)
    [server] = r.system.fleet.servers()
    written = server.count.written
    r.system.loop.run_until(5.0)
    assert server.count.written == written < 60 and server.memory.held == 0 and heard(answers[0])[1] == "open"
    assert r.system.usage.store.last(1)[0]["finish"] == "closed"


def test_the_log_line_of_the_gateway_has_numbers_and_no_words(caplog):
    caplog.set_level("INFO", logger="serving")
    Reception().ask({"prompt": "secret write 3 words"})
    [line] = [json.loads(record.message) for record in caplog.records]
    assert (line["customer"], line["words"], line["finish"]) == ("mia", 3, "stop") and "secret" not in caplog.text


# -- the doors between the services --------------------------------------------------------------------------------------
def signed(to, path, body, now=0.0):
    data = json.dumps(body).encode()
    return Request("POST", path, {"x-signature": sign_call(KEYS.hop, to, path, data, now)}, data)


def work(question="hello write 5 words", said=(), public=0):
    prompt = Text("mia", question.split(), public)
    for word in said:
        prompt.add(word)
    return Work("r-1", "mia", prompt, 50, "chat", len(said))


def test_work_travels_with_the_words_that_are_said_already():
    before = replace(work("hello there write 5 words", ("one", "two"), public=1), smaller=False, seen=6)
    after = work_from_json(json.loads(json.dumps(work_to_json(before))))
    assert (after.id, after.customer, after.kind, after.largest, after.written, after.smaller, after.seen) == ("r-1", "mia", "chat", 50, 2, False, 6)
    assert (after.prompt.words, after.prompt.asked, after.prompt.public) == (
        before.prompt.words,
        5,
        1,
    ) and after.prompt.write() == before.prompt.write()


def lines(answers):
    parts, state = answers[0].body.take(0)
    return [json.loads(line) for line in parts.splitlines()], state


def test_the_router_and_a_model_server_answer_in_lines():
    s = system(servers=1)
    for door, to, path in ((RouterDoor(s.router, KEYS), "router", "/ask"), (ModelDoor(s.fleet.servers()[0], KEYS), "large-1-1", "/write")):
        answers = []
        door.handle(signed(to, path, work_to_json(work()), s.loop.now), answers.append)
        s.loop.run_until(s.loop.now + 5)
        told, state = lines(answers)
        assert [line["words"] for line in told[:-1]] == [[w] for w in undisturbed("hello write 5 words", 5)] and [
            line["n"] for line in told[:-1]
        ] == [1, 2, 3, 4, 5]
        assert told[-1]["end"]["finish"] == "stop" and told[-1]["end"]["written"] == 5 and state == "done"


def test_the_router_says_with_the_first_word_who_writes_it():
    """Whoever hangs up hears nothing more. So the gateway has to know before that, or its log would have a hole."""
    s = system(servers=2)
    answers = []
    RouterDoor(s.router, KEYS).handle(signed("router", "/ask", work_to_json(work("hello write 60 words"))), answers.append)
    s.loop.run_until(0.5)
    [first] = [e.name for e in s.router.entries.values() if e.trips]
    s.fleet.kill(first)
    s.loop.run_until(5.0)
    told, _ = lines(answers)
    about = [line["about"] for line in told if "about" in line]
    assert "about" in told[0] and [a["server"] for a in about] == [first, "large-1-2" if first == "large-1-1" else "large-1-1"]
    assert (about[0]["model"], about[0]["read"], about[1]["moves"]) == ("large-1", 4, 1)


def test_an_end_with_a_field_of_the_next_version_is_an_end():
    assert end_from_json({"finish": "stop", "written": 3, "colour": "green"}) == End("stop", 3)


def test_a_dead_model_server_says_no_goodbye():
    s = system(servers=1)
    server, answers = s.fleet.servers()[0], []
    ModelDoor(server, KEYS).handle(signed(server.name, "/write", work_to_json(work())), answers.append)
    s.loop.run_until(0.05)
    server.crash()
    told, state = lines(answers)
    assert state == "cut" and all("end" not in line for line in told)


def test_a_report_travels_as_json():
    s = system(servers=1)
    server, answers = s.fleet.servers()[0], []
    s.router.send(work(" ".join(["a"] * 250)), type("Deaf", (), {"words": lambda *a: None, "ended": lambda *a: None})())
    s.loop.run_until(60)
    ModelDoor(server, KEYS).handle(signed(server.name, "/report", {}, 60.0), answers.append)
    report = json.loads(json.dumps(answers[0].body))
    assert (
        report["free"] == report["limit"] == 60_000
        and report["busy"] > 0
        and len(report["blocks"]) >= 2
        and all(isinstance(b, str) for b in report["blocks"])
    )


def test_the_doors_inside_want_a_signature_and_know_their_paths():
    s = system(servers=1)
    server = s.fleet.servers()[0]
    for door, to in ((RouterDoor(s.router, KEYS), "router"), (ModelDoor(server, KEYS), server.name)):
        answers = []
        door.handle(Request("POST", "/ask", {}, b"{}"), answers.append)
        door.handle(signed(to, "/nothing", {}), answers.append)
        door.handle(signed("somebody else", "/ask", {}), answers.append)
        again = signed(to, "/nothing", {})
        door.handle(again, answers.append)
        door.handle(replace(again, ready=None), answers.append)
        door.handle(replace(signed(to, "/nothing", {}), method="GET"), answers.append)
        assert [(a.status, a.body["error"]) for a in answers] == [
            (401, "unsigned"),
            (404, "no_such_page"),
            (401, "unsigned"),
            (404, "no_such_page"),
            (401, "repeated"),
            (401, "unsigned"),
        ]


# -- a stream ------------------------------------------------------------------------------------------------------------
def test_a_stream_gives_what_has_come_and_its_state():
    stream = Stream("text/plain")
    assert stream.take(0.0) == (b"", "open")
    stream.push(b"a")
    stream.push(b"b")
    assert stream.take(5.0) == (b"ab", "open")
    stream.close()
    stream.close("cut")  # what is over is over
    assert stream.take(5.0) == (b"", "done")


def test_a_prompt_that_fills_the_memory_passes_the_door():
    r = Reception(servers=1)
    answer = r.ask({"prompt": "w " * 57_996 + "write 3 words", "largest": 2_000}, wait=60.0)
    assert heard(answer)[0][-1][1]["words"] == 3 and replace(r.system.settings).model.memory == 60_000
