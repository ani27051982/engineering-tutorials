"""Integration: the services over real HTTP on localhost, and what happens to requests that are not what they seem.

Author: Animesh Kumar Dubey
"""

import http.client
import json
import re
import socket
import socketserver
import threading
from dataclasses import replace

import pytest

from serving import doors, live
from serving.client import call, listen
from serving.keys import sign_call
from serving.live import LiveSystem
from serving.metrics import parse
from serving.settings import USUAL, Limits, Routing
from serving.work import End
from tests.helpers import Heard, text
from tests.integration.conftest import CALM, Person, wait_for, words_of

pytestmark = pytest.mark.integration


def raw(port, data):
    """What comes back for these bytes until the other side closes."""
    with socket.create_connection(("127.0.0.1", port), timeout=30) as connection:
        connection.sendall(data)
        answer = b""
        while part := connection.recv(65_536):
            answer += part
    return answer


def status_and_body(answer):
    head, _, body = answer.partition(b"\r\n\r\n")
    return (int(head.split()[1]) if head else None), body


# -- answers -------------------------------------------------------------------------------------------------------------
def test_an_answer_passes_three_services_word_by_word(stage):
    s = stage()
    person = s.person("hello there write 5 words")
    s.go(5)
    answer = person.check()
    assert answer.status == 200 and answer.headers["content-type"] == "text/event-stream" and answer.headers["x-request-id"] == "r-000001"
    assert answer.end == {"id": "r-000001", "finish": "stop", "model": "large-1", "prompt_tokens": 5, "cached_tokens": 0, "words": 5, "moves": 0}
    # Each word is read before the next one is written: 100 + 5 + 10 ms, and then steps of 110 ms.
    assert person.at == [pytest.approx(0.115 + 0.11 * n) for n in range(5)]
    metrics = parse(s.ask("GET", "/metrics")[2])
    assert metrics['answers_total{finish="stop"}'] == 1 and metrics["written_words_total"] == 5 and metrics["read_tokens_total"] == 5
    assert metrics['http_requests_total{service="gateway",status="200"}'] == 1 == metrics['http_requests_total{service="router",status="200"}']
    s.at_rest()


def test_many_customers_at_the_same_time_get_their_own_answers(stage):
    s = stage()
    people = [s.person(f"question {n} for the sea write {5 + n % 7} words", f"c-{n % 5}") for n in range(30)]
    s.go(60)
    for n, person in enumerate(people):
        assert person.check().status == 200, person.result()
        assert person.result().end["words"] == 5 + n % 7
    assert len({p.answer.end["id"] for p in people}) == 30
    s.at_rest()


def test_the_prompt_of_somebody_else_cannot_be_seen_and_not_be_measured(stage):
    s = stage(CALM, beginnings={"house": " ".join(f"rule-{n}" for n in range(200))})
    secret = " ".join(f"secret-{n}" for n in range(500)) + " write 3 words"

    def first_word(name, body):
        person = s.person(body, name)
        s.go(10)
        return round(person.at[0] - person.came, 6), person.result().end["cached_tokens"]

    new = first_word("mia", secret)
    assert first_word("noor", secret) == new == first_word("zoe", secret) and new[1] == 0
    again = first_word("mia", secret)
    assert again[0] < new[0] / 4 and again[1] == 500
    assert first_word("mia", {"beginning": "house", "prompt": "a write 3 words"})[1] == 0
    s.server("large-1-1").memory.blocks.update(s.server("large-1-2").memory.blocks)  # whichever server it was
    assert first_word("noor", {"beginning": "house", "prompt": "b write 3 words"})[1] in (0, 200)
    s.server("large-1-1").memory.blocks.clear()
    s.server("large-1-1").memory._kept.clear()


def test_the_words_after_a_published_beginning_belong_to_the_customer(stage):
    """Two customers, the same beginning, the same two hundred words of their own. Only the beginning is shared."""
    s = stage(CALM, beginnings={"house": " ".join(f"rule-{n}" for n in range(200))})
    s.admin("POST", "servers/large-1-2/retire")
    body = {"beginning": "house", "prompt": " ".join(f"private-{n}" for n in range(200)) + " write 3 words"}
    cached = []
    for name in ("mia", "noor", "mia"):
        person = s.person(body, name)
        s.go(10)
        cached.append(person.result().end["cached_tokens"])
    assert cached == [0, 200, 400]
    lines = [line for line in s.system.usage.store.lines if line.customer == "noor"]
    assert [(line.cached, line.read) for line in lines] == [(200, 203)]


def test_a_customer_who_refuses_the_smaller_model_does_not_get_it(stage):
    settings = replace(CALM, servers=0, small_servers=1, routing=Routing(age=1.0, smaller_after=1.0, patience=5.0))
    s = stage(settings)
    any_model, large_only = s.person("a write 3 words"), s.person({"prompt": "b write 3 words", "or_smaller": False})
    s.go(10)
    assert any_model.check().end["model"] == "small-1" and large_only.result().error == {"error": "busy"}


def test_a_published_beginning_is_read_once_for_all(stage):
    s = stage(CALM, beginnings={"house": " ".join(f"rule-{n}" for n in range(200))})
    s.admin("POST", "servers/large-1-2/retire")
    cached = []
    for name in ("mia", "noor", "zoe"):
        person = s.person({"beginning": "house", "prompt": f"{name} write 3 words"}, name)
        s.go(5)
        cached.append(person.result().end["cached_tokens"])
    assert cached == [0, 200, 200]


def test_headers_change_nothing(stage):
    s = stage()
    person = s.person("hello write 3 words", "night", "job", **{"X-Priority": "chat", "X-Customer": "mia", "X-Kind": "chat", "X-Request-Id": "r-999"})
    s.go(3)
    assert person.check().end["id"] == "r-000001"
    [line] = s.system.usage.store.last(5)
    assert (line["customer"], line["kind"], line["id"]) == ("night", "job", "r-000001")


def test_a_customer_cannot_use_the_numbers_of_the_calls_inside(stage):
    s = stage()
    s.loop.sent("router-1")
    s.ask("GET", "/health", **{"X-Call": "router-1"})
    with pytest.raises(TimeoutError):
        s.loop.settle(limit=0.01)
    s.loop.finished("router-1")


def test_the_doors_inside_want_a_signature(stage):
    s = stage()
    for name in ("router", "large-1-1"):
        for path in ("/ask", "/write", "/report"):
            assert call(s.system.ports[name].port, "POST", path, body={"id": "x"})[0] == 401
    assert s.system.gateway.count["asked"] == 0 and not s.server().batch


def test_operators_and_customers_have_different_logins(stage):
    s = stage()
    status, _, body = call(s.system.back.port, "GET", "/admin/status", s.login())
    assert (status, body) == (401, {"error": "login"})
    assert s.admin("POST", "servers", {}, role="viewer")[0] == 403 and s.admin("GET", "status", role="viewer")[0] == 200


def test_limits_over_http(stage):
    s = stage(CALM)
    assert s.admin("POST", "limits/mia", {"tokens": 1_000, "running": 1})[0] == 200
    login = s.login()
    first = s.person({"prompt": "a write 50 words", "largest": 100})
    s.go(0.5)
    second = listen(s.system.front.port, login, {"prompt": "b", "largest": 10})
    assert second.status == 429 and second.error == {"error": "running_limit"} and second.headers["retry-after"] == "1"
    assert s.ask("GET", "/v1/usage", login)[2]["running"] == 1
    s.go(20)
    assert first.check().end["words"] == 50
    assert listen(s.system.front.port, login, {"prompt": "c", "largest": 1_001}).status == 400  # more than anybody may ask for
    s.at_rest()


def test_the_log_knows_what_a_customer_who_has_left_had_got(stage):
    s = stage(replace(CALM, servers=1))
    s.person("hello there write 100 words", leaves_after=4)
    s.go(10)
    [line] = s.system.usage.store.lines
    assert (line.finish, line.written, line.model, line.read, line.used) == ("closed", 4, "large-1", 5, 9)


def test_lines_that_wait_go_out_when_the_store_is_back(stage):
    s = stage()
    s.system.usage.store.up = False
    s.person("hello write 3 words")
    s.go(3)
    status, _, body = s.ask("GET", "/v1/usage", s.login())
    assert (status, body["error"], len(s.system.usage.waiting)) == (503, "usage_away", 1)
    s.system.usage.store.up = True  # nobody tells the gateway, and nobody asks anything
    s.go(1)
    assert not s.system.usage.waiting and s.ask("GET", "/v1/usage", s.login())[2]["requests"] == 1


def test_names_of_requests_say_nothing_and_do_not_come_back(stage):
    ids = set()
    for _ in range(2):  # the second one is the same service after a restart
        s = stage(CALM, ids=None)
        people = [s.person(f"hello {n} write 1 words") for n in range(3)]
        s.go(2)
        ids |= {p.result().end["id"] for p in people} | {p.result().headers["x-request-id"] for p in people}
    assert len(ids) == 6 and all(re.fullmatch("r-[0-9a-f]{16}", one) for one in ids)


def test_servers_that_come_and_go_leave_no_series_behind(stage):
    s = stage()
    for _ in range(3):
        name = s.admin("POST", "servers", {})[1]["server"]
        s.go(10)
        s.admin("POST", f"servers/{name}/retire")
    series = [line for line in s.ask("GET", "/metrics")[2].splitlines() if line.startswith("http_requests_total")]
    assert {line.split('"')[1] for line in series} == {"admin", "large-1"} and not any("large-1-3" in line for line in series)


def test_the_port_of_a_server_that_was_sent_home_is_closed(stage):
    s = stage()
    port = s.system.ports["large-1-2"].port
    s.admin("POST", "servers/large-1-2/retire")
    assert "large-1-2" not in s.system.ports
    with pytest.raises(OSError):
        call(port, "GET", "/")


def test_a_call_that_was_heard_on_the_network_is_worth_nothing(stage):
    s = stage()
    port, name = s.system.ports["large-1-1"].port, "large-1-1"
    signature = sign_call(s.keys.hop, name, "/report", b"", s.now)
    answers = [call(port, "POST", "/report", **{"X-Signature": signature}) for _ in range(3)]
    assert [(status, body.get("error")) for status, _, body in answers] == [(200, None), (401, "repeated"), (401, "repeated")]
    assert call(port, "GET", "/report", **{"X-Signature": sign_call(s.keys.hop, name, "/report", b"", s.now)})[0] == 401


def test_every_answer_is_one_line_in_the_log_without_the_prompt(stage, caplog):
    caplog.set_level("INFO", logger="serving")
    s = stage()
    s.person("very secret write 3 words")
    s.go(3)
    [line] = words_of("\n".join(r.message for r in caplog.records))
    assert (line["service"], line["customer"], line["finish"], line["words"]) == ("gateway", "mia", "stop", 3)
    assert "secret" not in caplog.text and "Bearer" not in caplog.text


def test_a_mistake_in_the_code_is_an_answer(stage, monkeypatch, caplog):
    s = stage()

    def broken(*args):
        raise RuntimeError("a mistake")

    monkeypatch.setattr(s.system.gateway, "open", broken)
    assert listen(s.system.front.port, s.login(), {"prompt": "x"}).error == {"error": "internal"}
    assert "a mistake" in caplog.text


# -- a stream that breaks off ----------------------------------------------------------------------------------------------
def test_a_stream_that_is_cut_in_the_middle_of_a_chunk_has_no_end(stage):
    """A dead process does not finish its sentence. Whoever reads must not take the piece for a word."""
    s = stage()
    person = s.person("hello write 50 words")
    s.until(lambda: len(person.at) >= 3)
    s.system.front.close()
    answer = person.result()
    assert answer.end is None and answer.words == person.expected() and answer.status == 200


def test_a_door_that_closes_before_the_answer_begins_breaks_the_connection(stage):
    s = stage()
    s.admin("POST", "lab/slow", {"server": "large-1-1", "times": 50})
    s.admin("POST", "lab/slow", {"server": "large-1-2", "times": 50})
    person = s.person("hello write 5 words")
    s.go(0.5)
    s.system.front.close()
    assert person.result().status == 0 and person.result().end is None


def test_a_program_that_reads_the_bytes_can_see_that_the_answer_was_cut(stage):
    """The last chunk says 64 bytes, and 4 come. An empty chunk would mean that all is well: curl would exit with 0."""
    s = stage()
    body = b'{"prompt": "hello write 50 words"}'
    found = []
    head = b"POST /v1/answers HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n" % (s.login().encode(), len(body))
    thread = threading.Thread(target=lambda: found.append(raw(s.system.front.port, head + body)))
    thread.start()
    wait_for(lambda: s.system.gateway.inside == 1)
    s.go(1)
    s.system.front.close()
    thread.join(30)
    assert found[0].startswith(b"HTTP/1.1 200") and found[0].endswith(b'40\r\n{"n"') and b"event: end" not in found[0]


def test_the_last_chunk_of_a_whole_answer_is_an_empty_one(stage):
    """Without it a careful client could not tell a whole answer from one whose end was cut off."""
    s = stage()
    body = b'{"prompt": "hello write 3 words"}'
    found = []
    head = b"POST /v1/answers HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n" % (s.login().encode(), len(body))
    thread = threading.Thread(target=lambda: found.append(raw(s.system.front.port, head + body)))
    thread.start()
    wait_for(lambda: s.system.gateway.inside == 1)
    s.go(3)
    thread.join(30)
    assert found[0].endswith(b"}\n\n\r\n0\r\n\r\n") and found[0].count(b"event: end") == 1


def test_an_old_client_gets_the_stream_without_chunks(stage):
    s = stage()
    body = b'{"prompt": "hello write 3 words"}'
    found = []
    head = b"POST /v1/answers HTTP/1.0\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n" % (s.login().encode(), len(body))
    thread = threading.Thread(target=lambda: found.append(raw(s.system.front.port, head + body)))
    thread.start()
    wait_for(lambda: s.system.gateway.inside == 1)
    s.go(3)
    thread.join(30)
    status, answer = status_and_body(found[0])
    assert status == 200 and b"chunked" not in found[0] and answer.startswith(b"event: word\ndata: ") and answer.endswith(b"}\n\n")


def test_a_client_that_does_not_read_is_let_go(monkeypatch):
    """Its connection fills up. The thread gives up after a while, and the model server stops as if the client had left."""
    monkeypatch.setattr(live, "SILENCE", 0.2)
    stream, left = live.Stream("text/event-stream"), []
    for _ in range(200):
        stream.push(b"x" * 100_000)

    class Door(live.Door):
        def handle(self, request, respond):
            respond(live.Response(200, stream))
            return lambda: left.append(1)

    server = live.Server("gateway", Door(), live.Loop(), live.Requests())
    try:
        with socket.create_connection(("127.0.0.1", server.port), timeout=30) as connection:
            connection.sendall(b"GET / HTTP/1.1\r\nHost: x\r\n\r\n")
            wait_for(lambda: left)
    finally:
        server.close()
    assert left == [1]


# -- requests that are not what they seem ------------------------------------------------------------------------------------
BEGIN = b"POST /v1/answers HTTP/1.1\r\nHost: x\r\n"


@pytest.mark.parametrize("length", [b"600001", b"9" * 5_000])
def test_a_body_that_is_too_large_is_refused_before_it_has_come(stage, length):
    port = stage().system.front.port
    assert status_and_body(raw(port, BEGIN + b"Content-Length: " + length + b"\r\n\r\n")) == (413, b'{"error": "body_too_large"}\n')


@pytest.mark.parametrize("length", [b"x", b"-1", b"1e3", b"", b"\xb2", b"0x10"])
def test_a_length_that_is_no_number_is_a_bad_request(stage, length):
    port = stage().system.front.port
    assert status_and_body(raw(port, BEGIN + b"Content-Length: " + length + b"\r\n\r\n")) == (400, b'{"error": "bad_request"}\n')


def test_a_body_in_chunks_is_refused(stage):
    chunks = BEGIN + b'Transfer-Encoding: chunked\r\n\r\nf\r\n{"prompt": "a"}\r\n0\r\n\r\n'
    assert status_and_body(raw(stage().system.front.port, chunks)) == (411, b'{"error": "length_required"}\n')


@pytest.mark.parametrize(
    "lines",
    [
        b"no colon\r\nContent-Length: 14",
        b"Content-Length : 14",
        b"X: a\r\rX: b\r\nContent-Length: 14",
        b"Content-Length: 2\r\nContent-Length: 14",
        b"Authorization: Bearer a\r\nAuthorization: Bearer b\r\nContent-Length: 14",
    ],
    ids=["line without a colon", "space before the colon", "bare carriage returns", "two lengths", "two logins"],
)
def test_a_request_whose_length_is_hidden_or_said_twice_is_refused(stage, lines):
    s = stage()
    for begin in (b"GET /health", b"POST /v1/answers"):
        data = begin + b" HTTP/1.1\r\nHost: x\r\n" + lines + b'\r\n\r\n{"prompt":"a"}'
        assert status_and_body(raw(s.system.front.port, data)) == (400, b'{"error": "bad_request"}\n')
    assert parse(s.ask("GET", "/metrics")[2])['http_requests_total{service="gateway",status="400"}'] == 2


@pytest.mark.parametrize(
    "data, status",
    [
        (b"GET /" + b"x" * 70_000 + b" HTTP/1.1\r\n\r\n", 414),
        (b"GET /health HTTP/1.1\r\n" + b"".join(b"X%d: 1\r\n" % n for n in range(200)) + b"\r\n", 431),
        (b"GET /health HTTP/2.0\r\n\r\n", 505),
        (b"POST /v1/answers\r\n\r\n", 400),
    ],
    ids=["a long line", "many headers", "another version", "a POST without a version"],
)
def test_other_things_that_the_server_itself_refuses(stage, data, status):
    assert status_and_body(raw(stage().system.front.port, data)) == (status, b'{"error": "bad_request"}\n')


def test_what_the_server_itself_refuses_is_json_and_counted(stage):
    s = stage()
    port = s.system.front.port
    for method in (b"PUT", b"DELETE"):
        assert status_and_body(raw(port, method + b" /v1/answers HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\n{}")) == (
            501,
            b'{"error": "not_supported"}\n',
        )
    assert status_and_body(raw(port, b"HEAD /health HTTP/1.1\r\nHost: x\r\n\r\n")) == (501, b"")
    assert status_and_body(raw(port, b"what is this, please\r\n\r\n")) == (400, b'{"error": "bad_request"}\n')
    metrics = parse(s.ask("GET", "/metrics")[2])
    assert metrics['http_requests_total{service="gateway",status="501"}'] == 3 and metrics['http_requests_total{service="gateway",status="400"}'] == 1


def test_a_path_without_a_version_gets_the_bare_body(stage):
    """HTTP/0.9: no headers in either direction, so there is also none to look into."""
    assert raw(stage().system.front.port, b"GET /health\r\n\r\n") == b'{"status": "ok"}\n'


def test_a_client_that_says_nothing_does_not_hold_a_thread_for_ever(stage, monkeypatch):
    monkeypatch.setattr(live, "SILENCE", 0.05)
    port = stage().system.front.port
    for beginning in (b"", b"GET /health HT", BEGIN + b"Content-Length: 9\r\n\r\n{"):
        assert raw(port, beginning) == b""


def test_a_program_that_cannot_prepare_a_request_says_so(stage, monkeypatch, caplog):
    s = stage()
    monkeypatch.setattr(doors, "split", lambda text: 1 / 0)
    assert listen(s.system.front.port, s.login(), {"prompt": "x"}).error == {"error": "internal"}
    assert "ZeroDivisionError" in caplog.text and s.system.gateway.inside == 0


def test_a_client_that_leaves_in_the_middle_of_its_question_has_asked_nothing(stage):
    s = stage()
    with socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30) as connection:
        connection.sendall(BEGIN + b"Content-Length: 30\r\n\r\n{")
        connection.shutdown(socket.SHUT_WR)
        assert connection.recv(1_000) == b""
    assert s.system.gateway.count["asked"] == 0


def test_a_client_that_leaves_after_a_question_that_is_refused(stage):
    """The refusal meets a closed connection. That is no error of ours."""
    s = stage()
    for _ in range(20):
        connection = socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30)
        connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, b"\1\0\0\0\0\0\0\0")
        connection.sendall(b"PUT / HTTP/1.1\r\n\r\n")
        connection.close()
    assert s.ask("GET", "/health")[0] == 200


def test_a_refusal_that_cannot_be_sent_closes_quietly(monkeypatch):
    ours, theirs = socket.socketpair()
    theirs.close()
    handler = live._handler("gateway", None, live.Loop(), live.Requests(), set())
    one = handler.__new__(handler)
    one.connection, one.wfile, one.command, one.request_version, one.requestline = (
        ours,
        socketserver._SocketWriter(ours),
        "PUT",
        "HTTP/1.1",
        "PUT / HTTP/1.1",
    )
    one._refuse(501, "not_supported")
    assert one.close_connection
    ours.close()


def test_a_client_that_never_stops_is_read_only_for_a_while(monkeypatch):
    class Endless:
        size, asked = 65_536, 0

        def shutdown(self, how):
            pass

        settimeout = shutdown

        def recv(self, most):
            self.asked += 1
            assert self.asked < 1_000, "it is read for ever"
            return b"x" * min(most, self.size)

    assert live._drain(Endless()) == 2**20
    clock = iter(range(1_000))
    monkeypatch.setattr(live.time, "monotonic", lambda: next(clock))
    slow = Endless()
    slow.size = 1
    assert live._drain(slow) <= 2  # one byte a second
    quiet = Endless()
    monkeypatch.setattr(quiet, "recv", lambda most: socket.socket().recv(most))  # an OSError: it is not even connected
    assert live._drain(quiet) == 0


def test_who_has_left():
    ours, theirs = socket.socketpair()
    assert not live._has_left(ours)
    theirs.sendall(b"more")
    assert not live._has_left(ours)
    theirs.sendall(b"and more")
    theirs.close()
    assert not live._has_left(ours)  # these bytes come first, and are thrown away
    assert live._has_left(ours)
    ours.close()
    assert live._has_left(ours)


# -- the callers inside ----------------------------------------------------------------------------------------------------
def test_hanging_up_before_the_connection_is_there_sends_nothing(stage):
    s = stage()
    link = s.system.router.entries["large-1-1"].client
    real, gate = http.client.HTTPConnection.connect, threading.Event()

    def slowly(connection):
        gate.wait(30)
        real(connection)

    http.client.HTTPConnection.connect = slowly
    try:
        heard = []
        exchange = live._Exchange(link, "/write", lambda: b"{}", 60.0, lambda data: heard.append(data) or True, lambda: heard.append("cut"))
        exchange.hang_up()
    finally:
        gate.set()
        http.client.HTTPConnection.connect = real
    wait_for(lambda: not [t for t in threading.enumerate() if t.name.startswith("call large")])
    s.loop.settle()
    assert heard == [] and not s.server().batch


def test_hanging_up_while_the_end_arrives():
    exchange = live._Exchange.__new__(live._Exchange)
    exchange.link, exchange.number, exchange._socket = live.Link("x", "/", live.Loop(), b"", 0), "x-1", socket.socket()
    exchange.known = None
    assert exchange.hang_up() is None  # the socket is not connected any more
    assert exchange._heard({"end": 1})  # and whatever still arrives is not passed on


def lines_from(*pieces):
    """A service that answers any call with these bytes. Returns its port."""
    server = socket.create_server(("127.0.0.1", 0))

    def serve():
        connection, _ = server.accept()
        with server, connection:
            connection.recv(65_536)
            for piece in (b"HTTP/1.1 200 OK\r\n\r\n", *pieces):
                connection.sendall(piece)
            connection.shutdown(socket.SHUT_WR)
            while connection.recv(65_536):
                pass  # closing with unread bytes would take the answer back

    threading.Thread(target=serve, daemon=True).start()
    return server.getsockname()[1]


def ask_link(*pieces):
    """What a listener hears when the other service sends this."""
    link, heard = live.Link("x", "/ask", live.Loop(), b"k" * 32, lines_from(*pieces)), Heard()
    link.send(text("hello write 3 words"), heard)
    wait_for(lambda: heard.ends)
    link.loop.settle()
    return heard


def test_an_empty_line_says_only_that_the_other_side_is_there():
    heard = ask_link(b"\n\n", b'{"n": 1, "words": ["a"]}\n\n\n', b'{"end": {"finish": "stop", "written": 1}}\n')
    assert heard.said == ["a"] and heard.end == End("stop", 1)


@pytest.mark.parametrize("line", [b'{"n": 1}\n', b'{"end": {}}\n', b"[1]\n", b"no json\n", b'{"n": 1, "words": ["a"]'])
def test_a_line_that_nobody_understands_ends_the_request_once(line, caplog):
    assert ask_link(line).end == End("lost")


def test_a_call_for_which_there_is_no_thread_is_not_on_its_way(monkeypatch):
    def broken(thread):
        raise RuntimeError("can't start new thread")

    monkeypatch.setattr(threading.Thread, "start", broken)
    link = live.Link("x", "/ask", live.Loop(), b"k" * 32, 1)
    with pytest.raises(RuntimeError):
        link.send(text("hello"), Heard())
    link.loop.settle(limit=0.01)


def test_a_live_router_needs_reports():
    with pytest.raises(ValueError, match="routing.age"):
        LiveSystem(USUAL, None)


def test_a_person_of_the_tests_is_no_customer_of_the_clock_for_ever(stage):
    """Every call that began has ended, also those of people who left."""
    s = stage()
    s.person("a write 40 words", leaves_after=2)
    s.person("b write 4 words")
    s.go(10)
    assert Person.count >= 2
    wait_for(lambda: not s.loop._served)
    assert not s.loop._callers and not s.loop._moving


def test_the_whole_usage_page_is_only_about_the_one_who_asks(stage):
    s = stage(CALM.__class__(**{**CALM.__dict__, "limits": Limits(tokens=5_000)}))
    s.person("a write 4 words", "mia")
    s.go(2)
    mine, other = (s.ask("GET", "/v1/usage", s.login(name))[2] for name in ("mia", "noor"))
    assert (mine["requests"], mine["used"], other["requests"]) == (1, 8, 0) and json.dumps(other).count("mia") == 0
