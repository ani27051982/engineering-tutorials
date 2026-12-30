"""Unit: which server, and what if it dies. The servers here answer when the test says so.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from serving.engine import Report
from serving.settings import LARGE
from tests.helpers import Heard, Scripted, drawn, scripted_router, text, undisturbed

pytestmark = pytest.mark.unit


def go(router, work):
    heard = Heard(router.loop)
    heard.hang_up = router.send(work, heard)
    return heard


def got(ways):
    return {name: [work.id for work, _ in way.sent] for name, way in ways.items()}


def test_in_turn():
    _, router, ways = scripted_router(3, rule="in turn")
    for n in range(5):
        go(router, drawn(own=n))
    assert got(ways) == {"s1": ["0", "3"], "s2": ["1", "4"], "s3": ["2"]}
    router.drain("s3")
    go(router, drawn(own=5))
    assert ways["s1"].sent[-1][0].id == "5"  # it was the turn of the third one, which takes nothing more


def test_the_shortest_queue():
    _, router, ways = scripted_router(3, rule="shortest")
    ways["s1"].report = Report(0.0, waiting=2, running=3, free=1, limit=2)
    ways["s2"].report = Report(0.0, waiting=0, running=4, free=1, limit=2)
    ways["s3"].report = Report(0.0, waiting=4, running=1, free=1, limit=2)
    go(router, drawn())
    assert got(ways)["s2"] == ["x"]


def test_the_score_adds_three_marks():
    _, router, ways = scripted_router(1)
    entry = router.entries["s1"]
    work = drawn(1_000, own="talk")
    names = frozenset(work.prompt.name(n) for n in range(6))
    marks = router.score(work, entry, Report(0.0, waiting=1, unread=10_000, free=30_400, limit=60_000, pace=1.5, blocks=names))
    assert marks == {
        "queue": pytest.approx(1 / (1 + 1 + 3.0)),
        "memory": pytest.approx(0.5),
        "beginning": 0.6,
        "score": pytest.approx(0.2 + 0.5 + 1.2),
    }
    full = router.score(work, entry, Report(0.0, free=10, limit=60_000))
    assert full["memory"] == 0 and full["beginning"] == 0 and full["queue"] == 1


def test_a_long_beginning_is_worth_a_short_line_and_not_a_long_one():
    _, router, ways = scripted_router(2)
    work = drawn(1_000, own="talk")
    names = frozenset(work.prompt.name(n) for n in range(9))
    ways["s2"].report = Report(0.0, waiting=1, unread=500, free=40_000, limit=60_000, blocks=names)
    go(router, work)
    ways["s2"].report = Report(0.0, waiting=9, unread=30_000, free=0, limit=60_000, blocks=names)
    router.routing = replace(router.routing, beginning_weight=1.0)
    go(router, drawn(1_000, own="talk"))
    assert len(ways["s2"].sent) == 1 and len(ways["s1"].sent) == 1


def test_only_full_blocks_before_the_last_token_are_known():
    _, router, _ = scripted_router(1)
    work = drawn(200, own="talk")
    names = frozenset(work.prompt.name(n) for n in range(2))
    assert router.score(work, router.entries["s1"], Report(0.0, free=1_000, limit=60_000, blocks=names))["beginning"] == 0.5


def test_of_servers_that_are_equally_good_the_one_with_the_shorter_line_is_taken():
    _, router, ways = scripted_router(3, queue_weight=0.0, memory_weight=0.0)
    ways["s1"].report = Report(0.0, waiting=2, running=1, free=1, limit=2)
    ways["s2"].report = Report(0.0, waiting=0, running=1, free=1, limit=2)
    ways["s3"].report = Report(0.0, waiting=0, running=2, free=1, limit=2)
    go(router, drawn())
    assert got(ways)["s2"] == ["x"]


def test_a_prompt_counts_for_the_next_place():
    _, router, ways = scripted_router(0, unread=2)
    go(router, drawn(3_000, own="book", customer="mia"))
    go(router, drawn(100, own="note", customer="noor"))
    go(router, drawn(100, own="more of mia", customer="mia"))
    go(router, drawn(100, own="more of noor", customer="noor"))
    ways["s1"] = Scripted()
    router.add("s1", ways["s1"], LARGE)
    ways["s1"].word()
    assert got(ways)["s1"] == ["book", "note", "more of noor"]


def test_a_server_gets_no_more_than_a_few_requests_that_wait_for_their_first_word():
    _, router, ways = scripted_router(2, unread=2)
    heard = [go(router, drawn(own=n)) for n in range(6)]
    assert [len(way.sent) for way in ways.values()] == [2, 2] and router.load() == {"chat": 6, "job": 0, "waiting": 2}
    ways["s2"].word()
    assert ways["s2"].sent[-1][0].id == "4" and [h.numbers for h in heard].count([1]) == 1
    ways["s1"].end()
    assert ways["s1"].sent[-1][0].id == "5" and router.load()["waiting"] == 0


def test_one_long_prompt_at_a_time_for_each_server_and_the_others_pass_it():
    _, router, ways = scripted_router(1)
    for own, tokens in (("book", 9_000), ("second book", 9_000), ("note", 100)):
        go(router, drawn(tokens, own=own, customer=own))
    assert got(ways)["s1"] == ["book", "note"]
    ways["s1"].word()
    assert got(ways)["s1"] == ["book", "note", "second book"]


def test_a_long_prompt_that_is_known_already_is_not_long():
    _, router, ways = scripted_router(1)
    known = drawn(9_000, own="talk")
    ways["s1"].report = Report(0.0, free=60_000, limit=60_000, blocks=frozenset(known.prompt.name(n) for n in range(80)))
    go(router, drawn(9_000, own="book"))
    go(router, known)
    assert got(ways)["s1"] == ["book", "talk"]


def test_a_talk_that_is_known_leaves_the_place_for_a_long_prompt_free():
    _, router, ways = scripted_router(1)
    known = drawn(9_000, own="talk")
    ways["s1"].report = Report(0.0, free=60_000, limit=60_000, blocks=frozenset(known.prompt.name(n) for n in range(80)))
    go(router, known)
    go(router, drawn(9_000, own="book"))
    assert got(ways)["s1"] == ["talk", "book"]


def test_jobs_have_a_place_of_their_own_and_do_not_sit_on_those_of_the_chats():
    _, router, ways = scripted_router(1, unread=2)
    for n in range(3):
        go(router, drawn(own=f"j{n}", kind="job"))
    for n in range(3):
        go(router, drawn(own=f"c{n}"))
    assert got(ways)["s1"] == ["j0", "c0", "c1"]
    ways["s1"].word(0)
    assert got(ways)["s1"][-1] == "j1"


def test_somebody_who_waits_too_long_is_told_that_everybody_is_busy():
    loop, router, ways = scripted_router(1, unread=1, patience=5.0, job_patience=60.0)
    first, second, job, other = (
        go(router, drawn(own=1)),
        go(router, drawn(own=2)),
        go(router, drawn(own=3, kind="job")),
        go(router, drawn(own=4, kind="job")),
    )
    loop.run_until(5.0)
    # The first one is being read. That may take longer than the patience, and then it is worth waiting for.
    assert second.end.finish == "busy" and not first.ends and not job.ends
    loop.run_until(60.0)
    assert other.end.finish == "busy" and not job.ends and router.count["busy"] == 2


def test_a_customer_who_hangs_up_leaves_wherever_the_request_is():
    loop, router, ways = scripted_router(1, unread=1)
    first, second = go(router, drawn(own=1)), go(router, drawn(own=2))
    second.hang_up()
    first.hang_up()
    first.hang_up()  # twice is once
    assert ways["s1"].hung_up == ["1"] and first.ends == second.ends == []
    assert router.load() == {"chat": 0, "job": 0, "waiting": 0} and not router.line._accounts
    ways["s1"].end()  # its end arrives all the same, and nobody listens
    ways["s1"].word()
    assert first.ends == [] and router.count["closed"] == 2


# -- a server dies ---------------------------------------------------------------------------------------------------
QUESTION = "what is this write 9 words"


def half_told(router, ways, server="s1", words=4):
    """A question whose first words are out."""
    heard, said = go(router, text(QUESTION)), undisturbed(QUESTION, 9)
    for n in range(words):
        ways[server].word(-1, n + 1, (said[n],))
    return heard, said


def test_another_server_goes_on_with_the_prompt_and_every_word_so_far():
    loop, router, ways = scripted_router(2)
    heard, said = half_told(router, ways)
    loop.run_until(0.5)
    ways["s1"].end(finish="lost")
    work, listener = ways["s2"].sent[0]
    assert work.written == 4 and work.prompt.words == [*QUESTION.split(), *said[:4]] and work.asked == 6
    for n in range(4, 9):
        listener.words(n + 1, (work.prompt.write(),))
    ways["s2"].end(finish="stop", written=9, read=10, again=10, server="s2", model="large-1", put_back=1, pause=0.2)
    assert heard.said == said and heard.numbers == list(range(1, 10))
    end = heard.end
    assert (end.moves, end.read, end.again, end.put_back, end.server) == (1, 10, 10, 1, "s2") and end.pause == 0.5 == router.pauses[0]


def test_a_pause_that_only_the_server_has_seen_counts_too():
    """A drawn answer says one word, and its server knows how it went on."""
    _, router, ways = scripted_router(1)
    heard = go(router, drawn())
    ways["s1"].word()
    ways["s1"].end(written=9, pause=0.7)
    assert heard.end.pause == 0.7


def test_what_the_router_knows_about_an_answer_that_nobody_waits_for():
    _, router, ways = scripted_router(1)
    work = drawn(1_050, own="talk")
    ways["s1"].report = Report(0.0, free=60_000, limit=60_000, blocks=frozenset(work.prompt.name(n) for n in range(4)))
    call = router.send(work, Heard())
    assert (call.about().model, call.about().read, call.about().cached) == ("large-1", 0, 0)  # how far it is, nobody knows
    ways["s1"].word(0, 3)
    known = call()
    assert (known.model, known.server, known.read, known.cached, known.written, known.moves) == ("large-1", "s1", 650, 400, 3, 0)
    assert ways["s1"].hung_up == ["talk"]


def test_a_server_that_cannot_even_be_called_has_lost_the_request(caplog):
    loop, router, ways = scripted_router(2)

    def broken(work, listener):
        raise RuntimeError("no more threads")

    ways["s1"].send = broken
    heard = go(router, drawn())
    loop.run_until(0.1)
    assert got(ways) == {"s1": [], "s2": ["x"]} and "no more threads" in caplog.text
    ways["s2"].end(written=1)
    assert heard.end.moves == 1 and not router._trips


def test_nobody_listens_to_a_server_that_was_given_up():
    _, router, ways = scripted_router(2)
    heard, said = half_told(router, ways)
    ways["s1"].end(finish="lost")
    ways["s1"].word(0, 5, ("ghost",))
    ways["s1"].end(finish="stop", written=5)
    assert heard.said == said[:4] and heard.ends == []


@pytest.mark.parametrize("number", [4, 6])
def test_a_word_that_is_missing_or_comes_twice_ends_the_work_of_that_server(number):
    _, router, ways = scripted_router(2)
    heard, said = half_told(router, ways)
    ways["s1"].word(0, number, ("wrong",))
    assert heard.said == said[:4] and ways["s1"].hung_up == [""] and len(ways["s2"].sent) == 1


def test_a_request_that_kills_servers_gets_no_third_one_to_kill():
    loop, router, ways = scripted_router(5, moves=2)
    heard = go(router, drawn())
    for _ in range(3):
        [way] = [way for way in ways.values() if way.sent and not getattr(way, "dead", False)]
        way.dead = True
        way.end(finish="lost")
    assert heard.end.finish == "interrupted" and sum(len(way.sent) for way in ways.values()) == 3


def test_what_was_lost_is_not_sent_back_to_the_same_server():
    _, router, ways = scripted_router(1)
    heard = go(router, drawn())
    ways["s1"].end(finish="lost")
    assert len(ways["s1"].sent) == 1 and heard.ends == []
    other = go(router, drawn(own="other"))  # and it does not block those behind it
    assert ways["s1"].sent[-1][0].id == "other" and not other.ends
    ways["new"] = Scripted()
    router.add("new", ways["new"], LARGE)
    assert ways["new"].sent[0][0].id == "x"


def test_an_answer_that_finds_no_other_server_is_interrupted():
    loop, router, ways = scripted_router(1, move_patience=30.0)
    heard, _ = half_told(router, ways)
    ways["s1"].end(finish="lost")
    loop.run_until(29.0)
    assert router.load()["waiting"] == 1 and not heard.ends
    loop.run_until(30.0)
    assert (heard.end.finish, heard.end.written, heard.end.moves) == ("interrupted", 4, 0)


def test_a_customer_can_leave_while_the_answer_waits_for_another_server():
    loop, router, ways = scripted_router(1)
    heard, _ = half_told(router, ways)
    ways["s1"].end(finish="lost")
    heard.hang_up()
    loop.run_until(60.0)
    assert heard.ends == [] and router.load()["waiting"] == 0


def test_moved_answers_go_before_everybody_who_waits():
    _, router, ways = scripted_router(1, unread=2)
    half_told(router, ways)
    for n in range(4):
        go(router, drawn(own=n))
    assert got(ways)["s1"] == ["", "0", "1"]
    ways["s1"].end(0, "lost")
    ways["s2"] = Scripted()
    router.add("s2", ways["s2"], LARGE)
    assert got(ways)["s2"] == ["", "2"] and ways["s2"].sent[0][0].written == 4


def test_moved_answers_can_be_read_one_at_a_time():
    for rereads, sent in ((None, 3), (1, 1)):
        _, router, ways = scripted_router(1, rereads=rereads, failures=99)
        for n in range(3):
            half_told(router, ways)
        ways["s2"] = Scripted()
        router.add("s2", ways["s2"], LARGE)
        for n in range(3):
            ways["s1"].end(n, "lost")
        assert len(ways["s2"].sent) == sent
        ways["s2"].word(0, 5, ("next",))
        assert len(ways["s2"].sent) == min(3, sent + 1)


def test_the_breaker_keeps_requests_away_and_somebody_looks_after_the_pause():
    loop, router, ways = scripted_router(1, failures=1, pause=10.0, moves=0, patience=60.0)
    go(router, drawn())
    ways["s1"].end(finish="lost")
    waits = go(router, drawn(own="waits"))
    assert len(ways["s1"].sent) == 1 and router.entries["s1"].breaker.state(loop.now) == "open"
    loop.run_until(10.0)
    assert ways["s1"].sent[-1][0].id == "waits" and not waits.ends


def test_a_refusal_says_nothing_about_the_health_of_a_server():
    _, router, ways = scripted_router(1, failures=1)
    heard = go(router, drawn())
    ways["s1"].end(finish="full")
    assert heard.end.finish == "full" and router.entries["s1"].breaker.state(0.0) == "closed"


# -- the smaller model -------------------------------------------------------------------------------------------------
def test_a_chat_without_a_word_goes_to_the_smaller_model():
    loop, router, ways = scripted_router(1, small=1, unread=1, smaller_after=1.0)
    first, second, third = go(router, drawn(own=1)), go(router, drawn(own=2)), go(router, drawn(own=3, kind="job"))
    never = go(router, replace(drawn(own=4), smaller=False))
    loop.run_until(1.0)
    assert got(ways)["t1"] == ["2"] and router.count["smaller"] == 1
    ways["t1"].end(written=5, model="small-1")
    assert second.end.model == "small-1" and not first.ends and not third.ends and not never.ends
    assert router.load()["chat"] == 2


def test_it_asks_the_smaller_model_again_if_that_has_no_place_either():
    loop, router, ways = scripted_router(1, small=1, unread=1, smaller_after=1.0)
    for n in range(3):
        go(router, drawn(own=n))
    loop.run_until(1.4)
    assert got(ways)["t1"] == ["1"]
    ways["t1"].word()
    loop.run_until(1.5)
    assert got(ways)["t1"] == ["1", "2"]


def test_the_words_of_an_answer_count_for_the_next_place():
    loop, router, ways = scripted_router(1, unread=1)
    router.send(drawn(100, own="a", customer="mia"), Heard())
    ways["s1"].word(0, 1)
    router.send(drawn(100, own="b", customer="noor"), Heard())
    # Both have been given one prompt. The next two wait, and mia was first; but she has also got 500 words.
    router.send(drawn(100, own="c", customer="mia"), Heard())
    router.send(drawn(100, own="d", customer="noor"), Heard())
    ways["s1"].end(0, written=500)
    ways["s1"].word(1, 1)
    assert [work.prompt.own for work, _ in ways["s1"].sent] == ["a", "b", "d"]


def test_an_answer_of_the_smaller_model_that_nobody_can_go_on_with_is_interrupted():
    loop, router, ways = scripted_router(1, small=1, unread=1, smaller_after=1.0, move_patience=5.0)
    go(router, drawn(own=1))
    heard = go(router, text(QUESTION))
    loop.run_until(1.0)
    ways["t1"].word(0, 1, (undisturbed(QUESTION, 1)[0],))
    ways["t1"].end(0, "lost")
    ways["s1"].word()  # the large model has a place now, and it is not for this answer
    assert got(ways)["s1"] == ["1"] and router.load() == {"chat": 1, "job": 0, "waiting": 1}
    loop.run_until(10.0)
    assert (heard.end.finish, heard.end.written, heard.end.model) == ("interrupted", 1, "small-1")


def test_an_answer_that_has_begun_never_changes_the_model():
    loop, router, ways = scripted_router(1, small=1, smaller_after=1.0)
    heard, _ = half_told(router, ways)
    ways["s1"].end(finish="lost")
    loop.run_until(5.0)
    assert not ways["t1"].sent and not heard.ends


# -- reports -----------------------------------------------------------------------------------------------------------
def test_an_old_report_is_corrected_by_what_was_sent_since():
    loop, router, ways = scripted_router(1, age=5.0)
    loop.run_until(5.0)
    entry = router.entries["s1"]
    go(router, drawn(1_050, own="talk"))
    assert (entry.report.waiting, entry.report.unread, entry.report.free, len(entry.report.blocks)) == (1, 1_050, 58_950, 10)
    go(router, drawn(1_050, own="talk"))
    assert entry.report.unread == 1_100  # the second one will find most of it
    _, router, _ = scripted_router(1, age=5.0, count_own=False)
    go(router, drawn(1_050))
    assert router.entries["s1"].report.waiting == 0


def test_what_a_server_was_told_in_the_moment_of_the_question_is_not_in_its_report():
    loop, router, ways = scripted_router(1, age=1.0)
    asked = []
    ways["s1"].ask = asked.append
    go(router, drawn(1_000, own="talk"))
    loop.run_until(1.0)
    ways["s1"].word()  # at the same moment as the question
    asked[0](Report(1.0, free=60_000, limit=60_000))
    assert len(router.entries["s1"].report.blocks) == 10


def test_a_report_never_says_less_than_no_memory():
    loop, router, ways = scripted_router(1, age=5.0)
    loop.run_until(5.0)
    go(router, drawn(57_000, own="book"))
    for n in range(3):
        go(router, drawn(3_900, own=n, customer=str(n)))
    assert router.entries["s1"].report.free == 0


def test_the_servers_of_the_smaller_model_are_looked_after_as_well():
    loop, router, ways = scripted_router(1, small=1)
    ways["t1"].report = None
    loop.run_until(2.0)
    assert list(router.entries) == ["s1"]


def test_a_server_gets_the_next_question_only_after_the_answer_to_the_last_one():
    loop, router, ways = scripted_router(1)
    asked = []
    ways["s1"].ask = asked.append
    loop.run_until(5.0)
    assert len(asked) == 1
    asked[0](None)
    loop.run_until(6.0)
    assert len(asked) == 2 and list(router.entries) == ["s1"]
    asked[1](None)
    assert not router.entries


def test_a_server_that_does_not_answer_twice_is_taken_out_and_its_work_goes_on_elsewhere():
    loop, router, ways = scripted_router(2)
    gone = []
    router.on_gone = gone.append
    heard = go(router, drawn())
    ways["s1"].report = None
    loop.run_until(1.0)
    assert not gone and ways["s2"].sent == []
    loop.run_until(2.0)
    assert gone == ["s1"] and ways["s1"].hung_up == ["x"] and len(ways["s2"].sent) == 1 and heard.ends == []
    assert router.count["gone"] == 1 and list(router.entries) == ["s2"]


def test_one_answer_makes_up_for_one_silence():
    loop, router, ways = scripted_router(1)
    for second, report in enumerate((None, Report(0.0), None, Report(0.0), None), 1):
        ways["s1"].report = report
        loop.run_until(second)
    assert list(router.entries) == ["s1"]


def test_a_report_of_a_server_that_was_replaced_does_not_count():
    loop, router, ways = scripted_router(1)
    old = router.entries["s1"]
    router.remove("s1")
    router.add("s1", ways["s1"], LARGE)
    router._reported(old, None, 0.0)
    router._reported(old, None, 0.0)
    assert list(router.entries) == ["s1"]


def test_somebody_who_answers_at_once_does_not_confuse_the_router():
    """A client that calls back while the router is still giving places away."""

    class Prompt(Scripted):
        def send(self, work, listener):
            hang_up = super().send(work, listener)
            listener.words(1, ())
            self.end(-1, written=1)
            return hang_up

    loop, router, _ = scripted_router(0)
    waiting = [go(router, drawn(own=n)) for n in range(5)]
    router.add("quick", Prompt(), LARGE)
    assert [h.end.finish for h in waiting] == ["stop"] * 5 and not router.entries["quick"].trips and router.entries["quick"].unread == 0
