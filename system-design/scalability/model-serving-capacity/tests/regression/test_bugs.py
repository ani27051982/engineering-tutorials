"""Bugs that were in this lesson while it was written, each with the test that would have found it.

Author: Animesh Kumar Dubey
"""

import contextlib
import fcntl
import gc
import itertools
import json
import os
import random
import select
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import weakref
from collections import Counter
from dataclasses import replace
from pathlib import Path

import pytest

from serving import doors, live, server
from serving.client import call, listen
from serving.doors import work_to_json
from serving.engine import Report
from serving.formulas import percentile
from serving.keys import make_login, sign_call
from serving.limits import Limiter
from serving.live import _Threads
from serving.settings import LARGE, Batching, Limits, Routing, Scaling
from serving.work import End
from tests.helpers import WHOLE, Heard, ask, drawn, lone, scripted_router, send, system, text, undisturbed
from tests.integration.conftest import CALM, stage, wait_for  # noqa: F401 - stage is a fixture

pytestmark = pytest.mark.regression
#: As they are in the service. The fixture ``stage`` puts other numbers in their place.
HEARTBEAT, READING = live.HEARTBEAT, live.READING


def test_bug_a_lost_answer_was_sent_back_to_the_dead_server():
    """The router did not know yet that the server was dead. It was the emptiest one now, so it got the request again,
    and again, until all tries were used up."""
    loop, router, ways = scripted_router(2, moves=2)
    heard = Heard(loop)
    router.send(text("hello write 5 words"), heard)
    ways["s1"].end(finish="lost")
    assert len(ways["s1"].sent) == 1 and len(ways["s2"].sent) == 1 and heard.ends == []


def test_bug_a_lost_answer_stood_in_the_line_of_its_customer():
    """It was put in front of that line. If it was too long for every server just then, the customer's other questions,
    which would have fitted, waited behind it."""
    loop, router, ways = scripted_router(2, long=50, longs=1, unread=4)
    book = drawn(prompt=100, own="book")
    router.send(book, Heard())
    [first] = [w for w in ways.values() if w.sent]
    [other] = [w for w in ways.values() if not w.sent]
    router.send(drawn(prompt=100, own="another", customer="noor"), Heard())  # now both servers have a long one to read
    assert len(other.sent) == 1
    first.end(finish="lost")
    before = len(first.sent) + len(other.sent)
    router.send(drawn(prompt=20, own="short"), Heard())
    assert len(first.sent) + len(other.sent) == before + 1


def test_bug_four_books_took_all_places_in_front_of_a_server():
    """Places were counted in requests. Four prompts of 15,000 tokens filled them, and short chats waited 12 seconds."""
    loop, router, ways = scripted_router(1, unread=4, long=4_000, longs=1)
    for n in range(4):
        router.send(drawn(prompt=15_000, own=n), Heard())
    router.send(drawn(prompt=100, own="chat", customer="noor"), Heard())
    assert [work.asked for work, _ in ways["s1"].sent] == [15_000, 100]


def test_bug_jobs_sat_on_the_places_of_the_chats():
    """Chats were first in line, but the jobs that had come before were in front of the server already."""
    loop, router, ways = scripted_router(1, unread=4, unread_jobs=1)
    for n in range(8):
        router.send(drawn(own=f"job-{n}", kind="job"), Heard())
    for n in range(4):
        router.send(drawn(own=f"chat-{n}"), Heard())
    assert [work.kind for work, _ in ways["s1"].sent] == ["job"] + ["chat"] * 4


def test_bug_patience_ended_a_request_that_a_server_was_reading():
    """The clock of the line went on after the request had left it. Long prompts were read and thrown away."""
    loop, router, ways = scripted_router(1, patience=5.0)
    heard = Heard(loop)
    router.send(drawn(prompt=40_000), heard)
    loop.run_until(8.0)
    assert heard.ends == []
    ways["s1"].word()
    ways["s1"].end(written=1)
    assert heard.end.finish == "stop"


def test_bug_whom_nobody_had_time_for_paid_for_the_prompt():
    """A refusal cost as many tokens as an answer. In a rush customers used up their limit without a word."""
    s = system(servers=0, limits=Limits(tokens=10_000), routing=Routing(patience=5.0))
    heard = ask(s, drawn(prompt=4_000))
    s.loop.run_until(5.0)
    assert heard.end.finish == "busy"
    assert s.gateway.limiter.look("mia", s.loop.now)["tokens_left"] == 10_000 and s.usage.store.sums("mia")["used"] == 0


def test_bug_a_server_that_was_taken_out_did_not_say_how_far_it_was():
    """Its answers went on elsewhere with their second word: words were written, and paid for, twice."""
    s = system(servers=2)
    heard = ask(s, drawn(prompt=100, words=1_000, largest=1_000))
    s.loop.run_until(5.0)
    [busy] = [server for server in s.fleet.servers() if server.batch]
    busy.report()  # brings the numbers of a leap up to now
    written = busy.batch[0].written
    s.fleet.retire(busy.name, drain=False)
    s.loop.run_until(100.0)
    assert written > 100 and heard.end.written == 1_000
    assert sum(server.count.written for server in s.fleet.servers()) == 1_000


def test_bug_all_words_were_out_and_the_answer_was_cut():
    """The server died between the last word and the end. The next one wrote a word too many."""
    loop, server = lone()
    work = text("hello write 5 words")
    for word in undisturbed("hello write 5 words", 5):
        work.prompt.add(word)
    work.written = 5
    heard = send(loop, server, work)
    loop.run_until(5.0)
    assert heard.said == [] and heard.end == End("stop", 5, model="plain", server="alone", seen=9) and server.count.steps == 0


def test_bug_a_dead_router_took_the_number_of_words_with_it():
    """The gateway believed its last message, which said 0 words. Nobody paid for what was written."""
    s = system(servers=1)
    heard = ask(s, text("hello write 50 words"))
    s.loop.run_until(0.5)
    said = len(heard.said)
    [visit] = {trip.listener for trip in s.router._trips}
    visit.ended(End("lost"))
    assert said > 5 and heard.end.written == said and s.usage.store.last(1)[0]["used"] == 4 + said


def test_bug_reading_in_pieces_broke_the_promise_all_the_same():
    """500 tokens in every step are 100 ms on top of the words. With somebody always reading, no answer kept its pace."""
    loop, server = lone(Batching(keep_free=0.0), LARGE)
    lines = []
    server.watch = lines.append
    for n in range(40):
        send(loop, server, drawn(prompt=1_000, words=200, own=n, largest=200))
    loop.run_until(20.0)
    assert max(line["step"] for line in lines) <= 0.1 + 1e-9 and sum(sum(line["read"].values()) for line in lines) == 40_000


def test_bug_a_job_was_put_back_although_that_did_not_help():
    """All jobs together did not make enough room. They left one after the other, and the chat waited all the same."""
    loop, server = lone(replace(WHOLE, share=False))
    for n in range(2):
        send(loop, server, drawn(prompt=100, words=50, own=n, kind="job"))
    send(loop, server, drawn(prompt=600, words=50, own="chat", largest=60))
    loop.run_until(0.3)
    send(loop, server, drawn(prompt=700, words=5, own="large", largest=60))
    loop.run_until(1.5)
    assert server.count.put_back == 0


def test_bug_a_mistake_in_one_look_was_the_last_look(monkeypatch):
    """The router asked for the next look at the end of this one. After an exception no dead server was ever noticed."""
    loop, router, ways = scripted_router(1, age=1.0)
    monkeypatch.setattr(ways["s1"], "ask", lambda done: 1 / 0)
    with pytest.raises(ZeroDivisionError):
        loop.run_until(1.0)
    monkeypatch.undo()
    loop.run_until(3.0)
    assert ways["s1"].asked == 2


def test_bug_a_new_report_made_the_router_forget_what_a_server_was_reading():
    """The report came while the prompt was still being read, so its blocks were not in it. The next question of the same
    conversation went to another server and was read from the beginning. ``make run-all`` failed now and then."""
    loop, router, ways = scripted_router(2, age=1.0)
    router.send(drawn(prompt=1_000, own="talk"), Heard())
    # The other server looks better to whoever does not know what this one has read.
    ways["s1"].report = Report(0.0, waiting=1, free=60_000, limit=60_000)
    loop.run_until(1.0)  # both servers report; nothing is read yet
    ways["s1"].word(0, 1)
    ways["s1"].end(0, written=1)
    router.send(drawn(prompt=1_000, own="talk"), Heard())
    assert [len(way.sent) for way in ways.values()] == [2, 0]
    # A report that was asked for after the first word knows it all, and is believed: here the server has thrown it away.
    ways["s1"].word(1, 1)
    ways["s1"].end(1, written=1)
    ways["s1"].report = Report(0.0, free=60_000, limit=60_000)
    loop.run_until(2.0)
    assert not router.entries["s1"].report.blocks and not router.entries["s1"].fresh


def test_bug_leaps_left_steps_out_of_the_table():
    """Twenty equal steps were one line in the table of example 1."""
    loop, server = lone()
    lines = []
    server.watch = lines.append
    send(loop, server, drawn(words=20))
    loop.run_until(10.0)
    assert len(lines) == 20


def test_bug_an_answer_in_one_piece_was_taken_for_a_cut_one(stage):  # noqa: F811
    """A line without its end is half a sentence, and is thrown away. The JSON answers had no end of line, so the router
    believed that no server ever answered."""
    s = stage()
    s.go(5)
    entry = s.system.router.entries["large-1-1"]
    assert entry.missed == 0 and isinstance(entry.report, Report) and entry.report.at > 0


def test_bug_the_clock_ran_away_from_a_customer_who_hangs_up(stage):  # noqa: F811
    """Reading the end of a cut connection counted as the end of the call. The clock of the test went on before the
    server had noticed, and it wrote some more words, or not, as the threads liked."""
    s = stage()
    person = s.person("hello write 100 words", leaves_after=10)
    s.go(60)
    person.join(30)
    [line] = s.system.usage.store.lines
    assert line.finish == "closed" and line.written == 10 and s.server("large-1-1").count.written + s.server("large-1-2").count.written == 11


def test_bug_a_crowd_that_came_at_once_got_no_connection():
    """Five connections may wait by default until somebody accepts them. The others of thirty were turned away by the
    operating system, and the gateway never knew. Here nobody accepts, and forty have to get in."""
    server = _Threads(("127.0.0.1", 0), None)  # not serving yet
    crowd = []
    try:
        for _ in range(40):
            crowd.append(socket.create_connection(server.server_address, timeout=5))
    finally:
        for one in crowd:
            one.close()
        server.server_close()
    assert len(crowd) == 40


# -- found by two readers who did not believe the first version ----------------------------------------------------------
def test_bug_whoever_asked_one_after_the_other_lost_every_debt():
    """The account of a customer went with the last request. Who sent one after another came back with the lowest account
    each time, and always went before somebody who kept two questions inside: 400 words against 28,400 in half an hour."""
    s = system(servers=1, batching=Batching(most=4), routing=Routing(unread=1, unread_jobs=1))
    words = Counter()

    class Again(Heard):
        def __init__(self, customer):
            super().__init__(s.loop)
            self.customer = customer

        def ended(self, end):
            words[self.customer] += end.written
            s.loop.after(0.0, come, self.customer)

    def come(customer):
        numbers = next(count)
        s.gateway.open(customer, drawn(500, 100, numbers, largest=2_000, customer=customer, kind="job"), Again(customer))

    count = itertools.count()
    for customer in ("two at once", "two at once", *(f"one by one {n}" for n in range(6))):
        come(customer)
    s.loop.run_until(300.0)
    others = [n for customer, n in words.items() if customer != "two at once"]
    assert words["two at once"] > 0.7 * min(others) > 1_000


def test_bug_servers_that_leave_still_shared_the_load():
    """The autoscaler divided what there was by all servers, also by those that get nothing new and are about to go. So it
    saw half the load of each other one, and ordered none."""
    s = system(servers=4, scaling=Scaling(signal="inside", target=10.0, spare=0, least=1, most=9))
    for n in range(4):
        ask(s, drawn(100, 1_900, ("old", n), largest=2_000))
    s.loop.run_until(1.0)
    for name in ("large-1-1", "large-1-2"):
        s.fleet.retire(name)
    for n in range(38):
        ask(s, drawn(100, 1_900, n, largest=2_000))
    s.loop.run_until(2.0)
    s.autoscaler.look()
    assert s.autoscaler.want == 4  # forty requests at two servers, ten for each


def test_bug_jobs_were_sent_away_for_what_they_might_need_one_day():
    """A chat needed more room than there was. The jobs had 100 tokens and were allowed 800 more. The sum said that it would
    be enough without them. They left, it was not, and they were read again for nothing."""
    loop, server = lone(replace(WHOLE, share=False))
    send(loop, server, drawn(500, 80, "chat", largest=90))
    jobs = [send(loop, server, drawn(50, 80, n, kind="job", largest=400)) for n in range(2)]
    loop.run_until(1.0)
    send(loop, server, drawn(700, 5, "large", largest=90))
    loop.run_until(2.0)
    assert [job.run.put_back for job in jobs] == [0, 0]


def test_bug_one_large_job_held_up_all_chats():
    """Every tenth place is for a job. If that one needed 50,000 tokens, nobody could join until nearly everybody else had
    ended: 28 of 361 chats were turned away, and others waited for more than ten seconds."""
    rng, s, chats = random.Random(1), system(servers=1), []

    def come():
        if s.loop.now < 300:
            s.loop.after(rng.expovariate(1.2), come)
            chats.append(ask(s, drawn(1_000, 250, len(chats), largest=2_000)))
            chats[-1].came = s.loop.now

    come()
    s.loop.run_until(100.0)
    job = ask(s, drawn(50_000, 50, "job", largest=100, kind="job", customer="night"))
    s.loop.run_until(900.0)
    assert max(chat.at[0] - chat.came for chat in chats) < 2.0 and job.end.finish == "stop"


def test_bug_a_large_job_was_passed_for_ever():
    """The other side of it. After ten minutes nobody passes it any more, however many chats there are."""
    rng, s = random.Random(1), system(servers=1)

    def come(n):
        s.loop.after(rng.expovariate(1.4), come, n + 1)
        ask(s, drawn(1_000, 250, n, largest=2_000))

    come(0)
    s.loop.run_until(100.0)
    job = ask(s, drawn(57_000, 50, "job", largest=100, kind="job", customer="night"))
    s.loop.run_until(100.0 + Batching().job_waits + 120.0)
    assert job.end.finish == "stop" and job.ended_at > 700.0


def test_bug_read_again_counted_what_nobody_had_read():
    """A job was put back after 300 of its 900 tokens. All 900 were counted as read again."""
    loop, server = lone(Batching(step=None, piece=100, order="first", keep_free=0.0))
    job = send(loop, server, drawn(900, 5, "job", kind="job", largest=50))
    loop.run_until(0.55)  # two steps are over, and the third one is running
    send(loop, server, drawn(500, 5, "chat"))
    loop.run_until(100.0)
    assert (job.end.put_back, job.end.read, job.end.again) == (1, 1_200, 300) and server.count.again == 300


def test_bug_what_a_dead_server_had_read_was_not_read_again():
    """And if a request changed the server before its first word, nothing was counted, however much had been read."""
    s = system(servers=2)
    heard = ask(s, drawn(15_000, 5))
    s.loop.run_until(2.0)
    [first] = [server for server in s.fleet.servers() if server.batch]
    s.fleet.kill(first.name)
    s.loop.run_until(60.0)
    assert 1_000 < first.count.read < 15_000 and heard.end.again == first.count.read and heard.end.read == 15_000 + first.count.read


def test_bug_a_customer_was_told_that_more_was_cached_than_was_asked():
    """Whoever was put back finds the own prompt in the memory. That was counted each time, as if it were a gift."""
    s = system(servers=1, model=replace(LARGE, memory=3_000))
    heard = [ask(s, text(f"q{n} " + "w " * 400 + "write 800 words", largest=900)) for n in range(6)]
    s.loop.run_until(300.0)
    assert sum(h.end.put_back for h in heard) > 2 and s.fleet.servers()[0].count.cached > 0
    assert all(h.end.cached == 0 for h in heard)


def test_bug_an_answer_went_on_at_another_model():
    """The smaller model had begun the answer, and its server died. The rest came from the large one, which does not know
    what the other one was about to say, and ``model`` named only the last of them."""
    loop, router, ways = scripted_router(1, small=2, unread=1, smaller_after=1.0)
    router.send(drawn(own="in front"), Heard())
    heard = Heard(loop)
    router.send(text("hello write 9 words"), heard)
    loop.run_until(1.0)
    [name] = [name for name in ("t1", "t2") if ways[name].sent]
    ways[name].word(0, 1, (undisturbed("hello write 9 words", 1)[0],))
    ways["s1"].word()  # now the large model has a place
    ways[name].end(0, "lost")
    assert len(ways["s1"].sent) == 1 and len(ways["t1"].sent) == len(ways["t2"].sent) == 1


def test_bug_a_chat_that_was_lost_without_a_word_was_not_offered_to_the_smaller_model():
    """The clock for that had rung while a server was working on it, and nobody set it again."""
    loop, router, ways = scripted_router(1, small=1, smaller_after=1.0)
    router.send(drawn(20_000), Heard())
    loop.run_until(2.0)
    ways["s1"].end(finish="lost")
    loop.run_until(2.0)
    assert [work.id for work, _ in ways["t1"].sent] == ["x"]


def test_bug_a_server_that_was_well_again_got_one_request_a_minute():
    """After the pause of the breaker one request may look. It counted as a success at its end, and an answer takes a
    minute. The first word proves as much."""
    loop, router, ways = scripted_router(1, failures=1, pause=10.0, moves=0, patience=300.0)
    router.send(drawn(), Heard())
    ways["s1"].end(finish="lost")
    for n in range(3):
        router.send(drawn(own=n), Heard())
    loop.run_until(10.0)
    assert len(ways["s1"].sent) == 2
    ways["s1"].word(-1)
    assert len(ways["s1"].sent) == 4


def test_bug_the_autoscaler_came_back_with_the_news_of_yesterday():
    """Switched on again, it knew that no server had been needed since it was switched off, and sent one home at once."""
    s = system(servers=4, scaling=Scaling(signal="inside", target=2.0, spare=0, least=1, most=5, every=10.0, calm=300.0))
    s.autoscaler.switch(False)
    s.loop.run_until(620.0)
    s.autoscaler.switch(True)
    s.loop.run_until(900.0)
    assert len(s.fleet.members) == 4
    s.loop.run_until(940.0)
    assert len(s.fleet.members) == 3  # now it has seen it for itself


def test_bug_whoever_got_nothing_paid_for_the_prompt():
    """Every server died that had the question. The customer got no word, and lost 20,000 tokens of the limit."""
    s = system(servers=3, limits=Limits(tokens=30_000))
    heard = ask(s, drawn(20_000, 50))
    for _ in range(3):
        s.loop.run_until(s.loop.now + 1.0)
        for entry in list(s.router.entries.values()):
            if entry.trips:
                s.fleet.kill(entry.name)
    s.loop.run_until(60.0)
    assert (heard.end.finish, heard.end.written) == ("interrupted", 0)
    assert s.usage.store.last(1)[0]["used"] == 0 and s.gateway.limiter.look("mia", s.loop.now)["tokens_left"] == 30_000


def test_bug_a_new_limit_in_tokens_filled_the_bucket_of_requests():
    """An operator raised one limit, and the customer could send all requests of a minute once more."""
    limiter = Limiter(Limits(requests=2, tokens=None, running=5))
    for _ in range(2):
        limiter.admit("mia", 1, 1, 0.0)
    limiter.set("mia", Limits(requests=2, tokens=None, running=6), 0.0)
    assert limiter.admit("mia", 1, 1, 0.0).reason == "request_limit"


def test_bug_the_patience_with_a_job_kept_its_prompt_for_hours():
    """The job had ended. The event that would have ended its patience after four hours still held it, and its 5,000 words."""
    loop, router, ways = scripted_router(1)
    work = drawn(kind="job")
    router.send(work, Heard())
    gone = weakref.ref(next(iter(router._trips)))
    ways["s1"].end(written=1)
    ways["s1"].sent.clear()
    gc.collect()
    assert gone() is None and loop.next_time() is not None


# -- the same, over real HTTP ----------------------------------------------------------------------------------------------
def question(login, body, more=b""):
    data = json.dumps(body).encode()
    return b"POST /v1/answers HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n%b%b" % (
        login.encode(), len(data), data, more)


def test_bug_a_job_that_waited_for_three_minutes_died_of_silence(stage, monkeypatch):  # noqa: F811
    """Between the services nothing was said while a job stood in line, and after 180 s the gateway took the router for dead.
    A job may wait for four hours. Now every hop says that it is still there, and the customer sees it as well."""
    assert 0 < 3 * HEARTBEAT <= live.PATIENCE
    s = stage(replace(CALM, servers=0))
    monkeypatch.setattr(live, "HEARTBEAT", 0.01)
    # At the router's own door: a signed call, and a job that no server can take.
    work = work_to_json(text("hello write 3 words", kind="job"))
    body = json.dumps({**work, "id": "r-0"}).encode()
    head = b"POST /ask HTTP/1.1\r\nX-Signature: %b\r\nContent-Length: %d\r\n\r\n" % (
        sign_call(s.keys.hop, "router", "/ask", body, s.now).encode(), len(body))
    for port, data, sign in (
        (s.system.ports["router"].port, head + body, b"1\r\n\n\r\n"),
        (s.system.front.port, question(s.login(kind="job"), {"prompt": "hello write 3 words"}), b"3\r\n:\n\n\r\n"),
    ):
        with socket.create_connection(("127.0.0.1", port), timeout=30) as connection:
            connection.sendall(data)
            got = b""
            while got.count(sign) < 3:
                part = connection.recv(65_536)
                assert part, "it was cut off"
                got += part
    # And whoever waits like that gets the whole answer in the end.
    wait_for(lambda: s.system.gateway.inside == 0 and not s.system.router._trips)
    person = s.person("hello write 3 words", "night", "job")
    wait_for(lambda: s.system.gateway.inside == 1)
    s.admin("POST", "servers", {})
    s.go(20)
    assert person.check().end["finish"] == "stop" and person.result().end["words"] == 3


def test_bug_a_login_that_had_ended_was_good_again_after_a_restart(tmp_path):
    """The clock of each process began at 0. With a key from the environment an old login was young again."""
    env = {"PORT": "0", "LOGIN_KEY": "l" * 32}
    first = server.start(env, tmp_path)
    short = make_login(b"l" * 32, "mia", first.system.now(), 0.2, kind="chat")
    wait_for(lambda: call(first.system.front.port, "GET", "/v1/usage", short)[2] == {"error": "login_expired"})
    first.close()
    second = server.start(env, tmp_path)
    try:
        assert call(second.system.front.port, "GET", "/v1/usage", short)[2] == {"error": "login_expired"}
    finally:
        second.close()


def test_bug_a_server_that_hung_stayed_for_minutes(tmp_path):
    """A question for a report had the patience of an answer, 60 s, and every half second there was one more, each with a
    thread of its own. This is about the numbers that ``make run`` has, so it runs with them, in real time."""
    service = server.start({"PORT": "0"}, tmp_path)
    router, most = service.system.router, 0
    try:
        with socket.create_server(("127.0.0.1", 0), backlog=512) as dumb:
            router.entries["large-1-1"].client.port = dumb.getsockname()[1]  # it accepts, and never says a word

            def gone():
                nonlocal most
                most = max(most, sum(t.name.startswith("call large-1-1-") for t in threading.enumerate()))
                return "large-1-1" not in router.entries

            wait_for(gone)
    finally:
        service.close()
    assert most <= 2  # the one that waits, and one from before


def test_bug_a_field_that_nobody_knew_kept_a_request_inside_for_ever(stage, monkeypatch, caplog):  # noqa: F811
    """The thread that read the answer ended with an exception. Nobody told the gateway, and its tokens stayed taken."""
    s = stage(replace(CALM, limits=Limits(tokens=10_000)))
    monkeypatch.setattr(live, "end_from_json", lambda data: End(**data, colour="green"))
    person = s.person("hello write 3 words")
    s.go(60)
    assert person.result().status == 503 and person.result().error["error"] == "lost"
    assert "colour" in caplog.text
    s.at_rest()


def test_bug_one_byte_too_many_hid_that_the_customer_had_left(stage):  # noqa: F811
    """The server looked at the first byte that had come. An end of line after the request was there for ever, and behind it
    the news that nobody listens any more."""
    s = stage(replace(CALM, servers=0))
    with socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30) as connection:
        connection.sendall(question(s.login(kind="job"), {"prompt": "a"}))
        wait_for(lambda: s.system.gateway.inside == 1)
        connection.sendall(b"\r\n")
    wait_for(lambda: s.system.gateway.inside == 0)


def test_bug_a_client_that_sent_one_byte_a_second_kept_its_thread(stage, monkeypatch):  # noqa: F811
    """Each byte began the ten seconds of silence again. A thousand such clients, and nobody else gets in."""
    here, there = socket.socketpair()
    with here, there, pytest.raises(TimeoutError):  # the time is over, however much there is to read
        there.sendall(b"more")
        live._Patient(here, 0.0).readinto(bytearray(9))
    assert READING <= 60
    monkeypatch.setattr(live, "READING", 0.3)
    s = stage()
    with socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30) as connection:
        connection.sendall(b"POST /v1/answers HTTP/1.1\r\nContent-Length: 600000\r\n\r\n")
        connection.settimeout(0.01)
        end = time.monotonic() + 30
        while time.monotonic() < end:
            try:
                connection.sendall(b"x")
                if connection.recv(1) == b"":
                    break
            except TimeoutError:
                continue
            except OSError:
                break
        else:
            pytest.fail("it is still reading")


def test_bug_a_long_prompt_was_split_while_everybody_waited(stage, monkeypatch):  # noqa: F811
    """There is one lock for the clock and all services. Half a megabyte of JSON was parsed, split and hashed under it on
    each of the three ways, and for that time no server took a step."""
    s, held = stage(), []

    def watched(name, module):
        real = getattr(module, name)

        def function(*args):
            held.append((name, s.loop.lock._is_owned()))
            return real(*args)

        monkeypatch.setattr(module, name, function)

    watched("split", doors)
    watched("work_from_json", doors)
    watched("work_to_json", live)
    person = s.person("hello write 3 words")
    s.go(5)
    person.check()
    # The customer's words at the door, and then the work once out and once in on each of the two ways inside.
    assert Counter(name for name, _ in held) == {"split": 3, "work_to_json": 2, "work_from_json": 2}
    assert not any(owned for _, owned in held)


def test_bug_half_a_character_was_a_mistake_of_the_server(stage):  # noqa: F811
    """JSON can spell one half of a pair of code units. No text can be made of it, and the answer was 500."""
    s = stage()
    status, _, body = call(s.system.front.port, "POST", "/v1/answers", s.login(), {"prompt": "a \ud800 b"})
    assert (status, body["error"], body["message"]) == (400, "bad_request", "prompt is not text")


# -- found by a third reader ------------------------------------------------------------------------------------------------
def test_bug_from_the_1024th_open_file_on_everybody_had_left():
    """``select`` cannot look at file numbers of 1,024 and above. That was taken for a caller who has gone: with three hundred
    customers at once, every second one got no answer."""
    resource = pytest.importorskip("resource")
    soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    if hard != resource.RLIM_INFINITY and hard < 2_000:
        pytest.skip("this machine does not allow so many open files")
    ours, theirs = socket.socketpair()
    with ours, theirs:
        try:
            resource.setrlimit(resource.RLIMIT_NOFILE, (2_000 if soft < 2_000 else soft, hard))
            high = fcntl.fcntl(ours, fcntl.F_DUPFD, 1_024)  # the same connection under a high number
        finally:
            resource.setrlimit(resource.RLIMIT_NOFILE, (soft, hard))
        with socket.socket(fileno=high) as one:
            assert one.fileno() >= 1_024 and not live._has_left(one)
            theirs.close()
            assert live._has_left(one)


def test_bug_a_crowd_had_healthy_servers_thrown_out():
    """Two hundred answers kept the process so busy that reports came too late. Servers that were writing were taken out, what
    they had went to the others, and those were later still. Now whoever writes is alive."""
    loop, router, ways = scripted_router(1, age=1.0)
    for n in range(2):
        router.send(drawn(own=n), Heard())
    ways["s1"].report = None
    loop.run_until(1.0)
    ways["s1"].word()
    loop.run_until(2.0)
    assert "s1" in router.entries and router.entries["s1"].missed == 1
    loop.run_until(3.0)  # two in a row, and no word between them
    assert "s1" not in router.entries


def test_bug_whoever_waited_looked_fifty_times_a_second(stage, monkeypatch):  # noqa: F811
    """That is what kept the process busy. A word wakes a thread at once, so it need not look so often for one who leaves."""
    looks, real = [], live._has_left
    monkeypatch.setattr(live, "_has_left", lambda connection: looks.append(1) or real(connection))
    s = stage(replace(CALM, servers=0))
    s.person("hello write 3 words", "night", "job")
    wait_for(lambda: s.system.gateway.inside == 1 and len(looks) > 2)
    before, begin = len(looks), time.monotonic()
    time.sleep(1.0)
    new = len(looks) - before
    assert new <= 2 * (2 + 5 * (time.monotonic() - begin))  # the gateway and the router, each at most five times a second
    s.admin("POST", "servers", {})
    s.go(20)


@pytest.mark.parametrize("letters", ["\u0928" * 99, "\u00e9" * 149, "w" * 300], ids=["hindi", "french", "english"])
def test_bug_a_long_prompt_that_was_let_in_got_lost_inside(stage, letters):  # noqa: F811
    """Between the services each letter that is not English took six bytes, and the published beginning came on top. The doors
    inside had the limit of the front door and refused. The customer was told to ask again, and could do so for ever."""
    s = stage()
    prompt = " ".join([letters] * 1_990) + " write 3 words"
    size = len(json.dumps({"prompt": prompt}, ensure_ascii=False).encode())
    assert size < doors.MAX_BODY < len(json.dumps({"prompt": f"{live.BEGINNINGS['assistant']} {prompt}"}).encode())
    answers = []
    body = json.dumps({"prompt": prompt, "beginning": "assistant", "stream": False}, ensure_ascii=False).encode()
    head = b"POST /v1/answers HTTP/1.1\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n" % (s.login().encode(), len(body))

    def ask_for_it():
        with socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30) as connection:
            connection.sendall(head + body)
            answers.append(connection.makefile("rb").read())

    thread = threading.Thread(target=ask_for_it)
    thread.start()
    wait_for(lambda: s.system.gateway.inside == 1)
    s.until(lambda: s.system.gateway.inside == 0)
    thread.join(30)
    assert answers[0].startswith(b"HTTP/1.1 200") and b'"words": 3' in answers[0]


def test_bug_a_server_without_a_port_took_the_place_of_a_good_one():
    """It counted as ready before its door was open. The router never heard of it, and the autoscaler sent servers home that
    worked."""
    s = system(servers=2, scaling=Scaling(signal="inside", target=18.0, spare=0, least=2, most=4, every=15.0, calm=600.0))

    def no_port(server):
        raise OSError(24, "Too many open files")

    real, s.fleet._opens = s.fleet._opens, no_port
    for _ in range(2):
        s.fleet.order(s.settings.model)
        with pytest.raises(OSError, match="Too many"):
            s.loop.run_until(s.loop.now + 300.0)
        s.loop.run_until(s.loop.now + 200.0)
    s.fleet._opens = real
    s.loop.run_until(5_000.0)
    assert {m.name for m in s.fleet.here("large-1", "ready")} == {"large-1-1", "large-1-2"} == set(s.router.entries)
    # The number of the small ones is not decided by the load, so somebody has to remember that one is missing.
    s.fleet._opens = no_port
    s.fleet.order(s.settings.small)
    with pytest.raises(OSError, match="Too many"):
        s.loop.run_until(s.loop.now + 200.0)
    s.fleet._opens = real
    s.loop.run_until(s.loop.now + 200.0)
    assert len(s.fleet.here("small-1", "ready")) == 1


def test_bug_what_an_operator_had_replaced_was_replaced_once_more():
    """A small server died while the autoscaler was off. The operator ordered another one, and later the autoscaler did too.
    Nobody ever sends a small one home."""
    s = system(servers=2, small_servers=1, scaling=Scaling(signal="inside", target=18.0, spare=0, least=2, most=4, every=15.0))
    s.autoscaler.switch(False)
    s.fleet.kill("small-1-1")
    s.loop.run_until(10.0)
    s.fleet.order(s.settings.small)
    s.loop.run_until(300.0)
    s.autoscaler.switch(True)
    s.loop.run_until(600.0)
    assert len(s.fleet.here("small-1", "ready")) == 1


def test_bug_somebody_who_had_words_paid_nothing_for_the_prompt():
    """With ``full="refuse"`` a server may break off in the middle. 1,500 tokens had been read and one word was out, and the
    limit counted one token."""
    s = system(servers=0, limits=Limits(tokens=10_000))
    heard = ask(s, drawn(prompt=1_500))
    [visit] = {trip.listener for trip in s.router._trips}
    visit.words(1, ())
    visit.ended(End("full", 1))
    assert heard.end.finish == "full" and s.usage.store.last(1)[0]["used"] == 1_501


@pytest.mark.parametrize("streams", [True, False])
def test_bug_an_end_with_a_new_name_left_the_customer_without_an_answer(stage, monkeypatch, streams):  # noqa: F811
    """While a new version is rolled out, the router may be a step ahead of the gateway. A new field was borne, a new way to
    end was not."""
    real = live.end_from_json
    monkeypatch.setattr(live, "end_from_json", lambda data: replace(real(data), finish="moved_away") if data["finish"] == "busy" else real(data))
    s = stage(replace(CALM, servers=0, limits=Limits(tokens=10_000)))
    person = s.person({"prompt": "hello write 3 words", "stream": streams})
    s.go(60)
    answer = person.result()
    assert (answer.status, answer.error["error"]) == (503, "moved_away") and s.system.usage.store.last(1)[0]["used"] == 0
    assert 'answers_total{finish="moved_away"} 1' in s.system.metrics()
    s.at_rest()


def test_bug_a_report_with_a_new_field_took_every_server_out(stage, monkeypatch):  # noqa: F811
    """The same the other way round: the model servers are a version ahead. The router could not read their reports and took
    them out one after the other, and what the autoscaler ordered had the same version."""
    real = doors.asdict
    monkeypatch.setattr(doors, "asdict", lambda one: {**real(one), "heat": 61.0} if isinstance(one, Report) else real(one))
    s = stage()
    person = s.person("hello write 3 words")
    s.go(30)
    assert person.result().end["finish"] == "stop"
    assert s.system.router.count["gone"] == 0 and s.system.router.entries


def test_bug_a_server_that_writes_and_does_not_report_filled_the_memory_of_the_router():
    """A word shows that a server is alive, so it stays in. But what had ended there was kept until the next report, which
    never came."""
    loop, router, ways = scripted_router(1, age=1.0)
    ways["s1"].report = None
    for n in range(40):
        router.send(drawn(own=n), Heard())
        loop.run_until(loop.now + 0.5)
        ways["s1"].word(-1)
        ways["s1"].end(-1)
    assert len(ways["s1"].sent) == 40 and "s1" in router.entries and len(router.entries["s1"].fresh) <= 4


def test_bug_a_log_that_nobody_read_stopped_everything(tmp_path):
    """The line was written under the one lock. When the pipe of ``make run | less`` was full, no customer got a word any
    more, and the process did not even end when it was told to."""
    code = f"from serving import server; server.__file__ = {str(tmp_path / 'serving' / 'server.py')!r}; raise SystemExit(server.main())"
    out, into = os.pipe()
    program = subprocess.Popen([sys.executable, "-c", code], cwd=Path(__file__).parents[2], env={**os.environ, "PORT": "0"},
                               stdout=into, stderr=subprocess.DEVNULL)
    try:
        assert select.select([out], [], [], 60)[0], "it did not start"
        assert b"Ctrl-C to stop" in os.read(out, 4_096)
        os.set_blocking(into, False)  # fill it, and give it back as it was
        with contextlib.suppress(BlockingIOError):
            while True:
                os.write(into, b"x" * 512)
        os.set_blocking(into, True)
        env = dict(line.split("=", 1) for line in (tmp_path / ".run" / "env").read_text().splitlines())
        port = int(env["API"].rpartition(":")[2])
        answers = []
        asking = threading.Thread(target=lambda: answers.extend(
            listen(port, env["MIA"], {"prompt": "hello write 2 words"}) for _ in range(3)), daemon=True)
        asking.start()
        asking.join(30)
        assert [answer.end["finish"] for answer in answers] == ["stop"] * 3
        assert call(port, "GET", "/health")[0] == 200
        program.send_signal(signal.SIGTERM)
        assert program.wait(30) == 0
    finally:
        program.kill()
        program.wait()
        os.close(out)
        os.close(into)


def test_bug_the_names_of_all_blocks_were_hashed_while_everybody_waited():
    """The router and the model server made them when they first needed them, which is under the lock."""
    work = doors.work_from_json(json.loads(json.dumps(work_to_json(text("w " * 1_050, "mia")))))
    assert len(work.prompt._names) == 10


def test_bug_a_client_that_broke_off_looked_like_a_mistake(stage, caplog, capfd):  # noqa: F811
    """Twenty lines on the error output for everybody who closed a page while it was still sending."""
    s = stage()
    with socket.create_connection(("127.0.0.1", s.system.front.port), timeout=30) as connection:
        connection.sendall(b"POST /v1/answers HTTP/1.1\r\nContent-Length: 50\r\n\r\n{")
        wait_for(lambda: any("process_request_thread" in t.name for t in threading.enumerate()))
        connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))  # closing says "reset"
    wait_for(lambda: not any("process_request_thread" in t.name for t in threading.enumerate()))
    assert capfd.readouterr().err == "" and not caplog.records
    # What is a mistake still has to be seen.
    try:
        raise ValueError("ours")
    except ValueError:
        _Threads.handle_error(None, None, None)
    assert "ours" in caplog.text


def test_bug_the_95th_percentile_was_the_96th():
    """round(x + 0.5) is not the next whole number if x is one already."""
    assert [percentile(range(1, 101), share) for share in (0.5, 0.95, 0.99, 1.0)] == [50, 95, 99, 100]
    assert percentile(range(1, 21), 0.95) == 19 and percentile([5.0], 0.95) == 5.0


def test_bug_ctrl_c_twice_in_a_simulation_hung_for_ever():
    """The first one began to close the pool, and the second one ended that in the middle. The workers waited for work,
    and the program for the workers. Now each process ends on the spot. (Found by a test run that was timed out.)"""
    code = "import time; from serving.sim.lab import spread; spread([(print, 'go'), *[(time.sleep, 0.05)] * 100_000])"
    for _ in range(3):
        # PYTHONUNBUFFERED and not -u: it reaches the workers too, and one of them says "go".
        program = subprocess.Popen([sys.executable, "-c", code], cwd=Path(__file__).parents[2], stdout=subprocess.PIPE, text=True,
                                   stderr=subprocess.DEVNULL, start_new_session=True, env={**os.environ, "PYTHONUNBUFFERED": "1"})
        try:
            assert select.select([program.stdout], [], [], 60)[0], "it did not start"
            assert program.stdout.readline() == "go\n"
            os.killpg(program.pid, signal.SIGINT)
            os.killpg(program.pid, signal.SIGINT)
            assert program.wait(60) == -signal.SIGINT
        finally:
            with contextlib.suppress(ProcessLookupError):  # a worker that was still starting may be left over
                os.killpg(program.pid, signal.SIGKILL)
            program.communicate()
