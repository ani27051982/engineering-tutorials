"""Unit: one model server. Times are checked against the formulas.

Author: Animesh Kumar Dubey
"""

import random
from dataclasses import replace

import pytest

from serving import formulas
from serving.settings import LARGE, Batching
from serving.work import Work
from tests.helpers import PLAIN, WHOLE, Heard, drawn, lone, send, text, undisturbed

pytestmark = pytest.mark.unit


# -- the model of a server ---------------------------------------------------------------------------------------
@pytest.mark.parametrize("prompt, words, piece", [(1, 1, None), (100, 10, None), (950, 7, None), (100, 3, 50), (330, 40, 100), (331, 2, 110)])
def test_one_request_alone_takes_what_the_formula_says(prompt, words, piece):
    loop, server = lone(replace(WHOLE, piece=piece))
    heard = send(loop, server, drawn(prompt, words, largest=50))
    loop.run_until(100)
    first, last = formulas.alone(PLAIN, prompt, words, piece)
    assert heard.at == [pytest.approx(first)] and heard.ended_at == pytest.approx(last)
    assert (heard.end.finish, heard.end.written, heard.end.read, heard.end.cached) == ("stop", words, prompt, 0)
    assert server.count.busy == pytest.approx(last) and server.memory.held == 0


def test_a_step_takes_its_fixed_part_and_something_for_each_token_and_each_word():
    loop, server = lone()
    steps = []
    server.watch = steps.append
    send(loop, server, drawn(100, 5, "a"))
    loop.run_until(0.05)
    send(loop, server, drawn(200, 5, "b"))
    loop.run_until(10)
    assert [round(s["step"], 3) for s in steps[:3]] == [0.21, 0.32, 0.12]  # 100 + 100 + 10, then 100 + 200 + 20 ms
    assert steps[1]["read"] == {"b": 200} and steps[1]["written"] == ["a", "b"]
    assert [s["held"] for s in steps[:3]] == [101, 303, 305]


def test_an_answer_is_cut_at_the_largest_length_that_was_allowed():
    loop, server = lone()
    heard = send(loop, server, drawn(10, 50, largest=20))
    loop.run_until(100)
    assert (heard.end.finish, heard.end.written) == ("length", 20)


def test_a_prompt_that_can_never_fit_is_refused_at_once():
    loop, server = lone()
    heard = send(loop, server, drawn(901, 5, largest=100))
    loop.run_until(0)
    assert heard.end.finish == "too_long"
    assert send(loop, server, drawn(900, 5, largest=100)).ends == []


def test_words_of_a_text_come_one_by_one_and_are_the_right_ones():
    loop, server = lone()
    question = "what is this write 12 words"
    heard = send(loop, server, text(question))
    loop.run_until(100)
    assert heard.said == undisturbed(question, 12) and heard.numbers == list(range(1, 13))
    assert heard.at == sorted(set(heard.at))


def test_a_server_that_is_slow_takes_longer_and_says_so():
    loop, server = lone()
    server.slow = 3.0
    heard = send(loop, server, drawn(100, 1))
    loop.run_until(10)
    assert heard.at == [pytest.approx(3 * 0.21)] and server.report().pace == 3.0


# -- the batch ---------------------------------------------------------------------------------------------------
def three(batching):
    """Three requests at once: 2, 6 and 6 words. A fourth one comes a little later."""
    loop, server = lone(batching)
    heard = [send(loop, server, drawn(10, words, own)) for own, words in (("a", 2), ("b", 6), ("c", 6))]
    loop.run_until(0.01)
    heard.append(send(loop, server, drawn(10, 2, "d")))
    loop.run_until(100)
    return [round(h.at[0], 2) for h in heard]


def test_one_at_a_time_makes_everybody_wait_for_all_before():
    assert three(replace(WHOLE, mode="one")) == [0.12, 0.35, 1.02, 1.69]


def test_a_fixed_batch_lets_nobody_in_before_its_slowest_has_ended():
    first, _, third, fourth = three(replace(WHOLE, mode="fixed", most=3))
    assert first == third == 0.16 and fourth > 0.16 + 4 * 0.12  # c needs five steps more


def test_a_running_batch_lets_the_next_one_in_as_soon_as_a_place_is_free():
    first, _, third, fourth = three(replace(WHOLE, most=3))
    assert first == third == 0.16 and fourth == pytest.approx(0.16 + 0.13 + 0.14)  # a has ended after two steps


def test_nobody_joins_in_the_middle_of_a_step():
    loop, server = lone()
    send(loop, server, drawn(500, 5, "a"))
    loop.run_until(0.3)
    second = send(loop, server, drawn(10, 5, "b"))
    loop.run_until(0.6)
    assert [r.work.id for r in server.batch] == ["a"]
    loop.run_until(5)
    assert second.at == [pytest.approx(0.61 + 0.13)]


def reads(batching, *prompts, writers=0, model=replace(PLAIN, memory=20_000)):
    """Which step reads how much for whom."""
    loop, server = lone(batching, model)
    for n in range(writers):
        send(loop, server, drawn(1, 90, f"w{n}"))
    loop.run_until(0.0)
    if writers:
        loop.run_until(1.0)
    steps = []
    server.watch = lambda line: steps.append(line["read"]) if line["read"] else None
    for own, tokens in prompts:
        send(loop, server, drawn(tokens, 2, own))
    loop.run_until(100)
    return steps


def test_the_piece_is_shared_between_those_who_read():
    long_and_short = (("book", 1_000), ("note", 150), ("card", 60))
    first = reads(Batching(piece=200, step=None, order="first"), *long_and_short)
    assert first[:5] == [{"book": 200}] * 5 and first[5] == {"note": 150, "card": 50}
    shortest = reads(Batching(piece=200, step=None, order="shortest"), *long_and_short)
    assert shortest[0] == {"card": 60, "note": 140} and shortest[1] == {"note": 10, "book": 190}
    shared = reads(Batching(piece=200, step=None), *long_and_short)
    assert shared[0] == {"book": 100, "card": 60, "note": 40} and shared[1] == {"book": 100, "note": 100}
    assert shared[2] == {"book": 190, "note": 10}  # nothing of a step is lost
    for steps in (first, shortest, shared):
        assert sum(sum(s.values()) for s in steps) == 1_210


def test_a_step_reads_what_fits_into_its_time_beside_the_words():
    rules = Batching(step=0.5)
    assert reads(rules, ("book", 1_000))[0] == {"book": 390}  # 500 - 100 - 10 ms
    assert reads(rules, ("book", 1_000), writers=20)[0] == {"book": 190}
    assert reads(replace(rules, most=60), ("book", 1_000), writers=50)[0] == {"book": 100}  # there is no time left, and still one block


# -- the memory is full --------------------------------------------------------------------------------------------
def test_refuse_and_wait_keep_room_for_the_largest_answer():
    for full, finish in (("refuse", "full"), ("wait", "stop")):
        loop, server = lone(replace(WHOLE, full=full))
        first = send(loop, server, drawn(400, 5, "a", largest=200))
        second = send(loop, server, drawn(400, 5, "b", largest=200))
        loop.run_until(100)
        assert first.end.finish == "stop" and second.end.finish == finish
        assert server.count.refused == (full == "refuse") and server.count.put_back == 0
        if full == "wait":
            assert second.at[0] > first.ended_at


def test_the_last_one_who_came_is_put_back_and_loses_no_word():
    loop, server = lone(Batching(step=None, keep_free=0.0, share=False))
    first = send(loop, server, drawn(470, 60, "a", largest=90))
    second = send(loop, server, drawn(470, 60, "b", largest=90))
    loop.run_until(100)
    assert (first.end.written, first.end.put_back, first.end.again) == (60, 0, 0)
    end = second.end
    assert (end.written, end.put_back) == (60, 1) and end.read == 470 + end.again and end.again == 470 + 30
    assert end.pause > 30 * 0.11 and first.end.pause < 1.5  # it stood still until the first one had ended
    assert server.memory.peak <= 1_000 and server.memory.held == 0


def test_a_text_that_was_put_back_goes_on_with_the_right_word():
    loop, server = lone(Batching(step=None, keep_free=0.0))
    question = " ".join(f"q{n}" for n in range(467)) + " write 60 words"
    send(loop, server, drawn(470, 60, "a", largest=90))
    heard = send(loop, server, text(question))
    loop.run_until(100)
    assert heard.end.put_back == 1 and heard.said == undisturbed(question, 60)


def test_what_was_put_back_is_read_again_only_as_far_as_it_was_thrown_away():
    loop, server = lone(Batching(step=None, keep_free=0.0))
    send(loop, server, drawn(470, 60, "a", largest=90))
    second = send(loop, server, drawn(470, 60, "b", largest=90))
    loop.run_until(100)
    # Its five full blocks were kept, and those that the first one did not need are still there. That is no cached prompt:
    # it has read all of these tokens itself.
    assert (second.end.put_back, second.end.cached, server.count.cached, second.end.again) == (1, 0, 400, 100)


def test_who_was_put_back_goes_in_front_of_those_who_wait():
    loop, server = lone(Batching(step=None, keep_free=0.0, share=False))
    send(loop, server, drawn(470, 60, "a", largest=90))
    second = send(loop, server, drawn(470, 60, "b", largest=90))
    loop.run_until(1.0)
    third = send(loop, server, drawn(470, 5, "c", largest=90))
    loop.run_until(100)
    assert second.end.put_back == 1 and second.run.order < third.run.order


def test_in_a_full_memory_a_job_leaves_before_a_chat_that_came_later():
    loop, server = lone(Batching(step=None, keep_free=0.0, share=False, give_way=False))
    job = send(loop, server, drawn(470, 60, "job", largest=90, kind="job"))
    loop.run_until(0.1)  # in the same moment the chat would join first
    chat = send(loop, server, drawn(470, 60, "chat", largest=90))
    loop.run_until(100)
    assert (job.end.put_back, chat.end.put_back) == (1, 0)


def test_who_joins_leaves_a_part_of_the_memory_free():
    loop, server = lone(Batching(step=None, keep_free=0.3))
    send(loop, server, drawn(300, 40, "a"))
    send(loop, server, drawn(390, 5, "b"))
    third = send(loop, server, drawn(20, 5, "c"))
    loop.run_until(1.0)
    assert [r.work.id for r in server.batch] == ["a", "b"] and server.report().waiting == 1
    loop.run_until(100)
    assert third.end.finish == "stop"
    alone = send(loop, server, drawn(890, 5, "d"))  # above 70%, but nobody else is there
    loop.run_until(200)
    assert alone.end.finish == "stop"


def test_a_job_makes_room_for_a_chat():
    loop, server = lone(replace(WHOLE, most=2))
    chat, job = send(loop, server, drawn(100, 60, "a")), send(loop, server, drawn(100, 60, "job", kind="job"))
    loop.run_until(1.0)
    late = send(loop, server, drawn(100, 5, "late"))
    loop.run_until(100)
    assert late.at[0] < 2.0 and job.end.put_back == 1 and job.end.written == 60 and chat.end.put_back == 0


def test_jobs_are_not_sent_away_for_nothing():
    """Even without them there would be no room: then they stay."""
    for rules in (WHOLE, replace(WHOLE, full="wait")):
        loop, server = lone(rules)
        send(loop, server, drawn(500, 80, "a", largest=90))
        job = send(loop, server, drawn(100, 80, "job", kind="job", largest=90))
        loop.run_until(1.0)
        send(loop, server, drawn(700, 5, "too much"))
        loop.run_until(5.0)
        assert job.run.put_back == 0 and server.count.put_back == 0


def test_what_only_jobs_use_counts_as_room_and_what_the_chat_would_use_does_not():
    """Two jobs share three blocks. Without both of them these are free as well, except for a chat that begins the same."""
    for chat, goes in ((drawn(850, 5, "other", largest=60), True), (drawn(950, 5, "chat", largest=40, beginning="same", shared=3), False)):
        loop, server = lone(replace(WHOLE, most=8))
        send(loop, server, drawn(60, 90, "stays"))
        for n in range(2):
            send(loop, server, drawn(330, 80, n, kind="job", largest=90, beginning="same", shared=3))
            loop.run_until(loop.now + 1.0)  # the second one finds the blocks of the first one
        assert [run.shared for run in server.batch] == [0, 3, 3]
        rest = 1_000 - server.batch[0].tokens  # what is free without the jobs
        assert 850 < rest < 950
        found = server._job_that_gives_way(server.submit(chat, Heard(loop)))
        assert (found is not None) == goes


def test_chats_pass_a_large_job_for_a_while_and_then_nobody_does():
    loop, server = lone(replace(WHOLE, job_turn=2, job_waits=10.0))
    heard = []

    def come(n):
        heard.append(send(loop, server, drawn(100, 20, f"c{n}")))
        heard[-1].came = loop.now
        if loop.now < 60:
            loop.after(1.0, come, n + 1)

    come(0)
    loop.run_until(5.5)
    job = send(loop, server, drawn(850, 3, "large", kind="job"))
    loop.run_until(200)
    waited = [h.at[0] - h.came for h in heard]
    begun = job.at[0]
    before = [w for w, h in zip(waited, heard) if h.came < 15]
    assert max(before) < 1.0  # they pass it
    # Its turn was at the first place after it had come. Ten seconds later nobody joins any more until the others are done.
    assert 15.5 < begun < 21.0 and max(waited) > 1.0 and job.end.put_back == 0 and job.run.waited_enough
    assert all(h.end.finish == "stop" for h in heard)


def test_a_job_that_could_have_a_place_is_not_passed():
    loop, server = lone(replace(WHOLE, most=2, job_turn=2))
    for n in range(4):
        send(loop, server, drawn(100, 10, f"c{n}"))
    job = send(loop, server, drawn(100, 5, "job", kind="job"))
    late = [send(loop, server, drawn(100, 5, f"late {n}")) for n in range(3)]
    loop.run_until(50)
    assert job.run.order < min(h.run.order for h in late) and job.run.turn is None


def test_a_job_gives_way_also_where_room_is_promised_beforehand():
    loop, server = lone(replace(WHOLE, full="wait"))
    job = send(loop, server, drawn(500, 60, "job", kind="job", largest=100))
    loop.run_until(1.0)
    late = send(loop, server, drawn(500, 5, "late", largest=100))
    loop.run_until(100)
    assert late.at[0] < 2.0 and job.end.put_back == 1 and job.end.written == 60


def test_a_job_that_was_put_back_three_times_stays():
    loop, server = lone(replace(WHOLE, most=1))
    job = send(loop, server, drawn(100, 30, "job", kind="job"))
    for n in range(6):
        loop.run_until(loop.now + 1.0)
        send(loop, server, drawn(10, 3, f"chat {n}"))
    loop.run_until(100)
    assert job.end.put_back == 3 and job.end.finish == "stop"


def test_every_tenth_place_goes_to_a_job():
    loop, server = lone(Batching(step=None, most=1, give_way=False))
    chats = [send(loop, server, drawn(10, 1, f"c{n}")) for n in range(30)]
    jobs = [send(loop, server, drawn(10, 1, f"j{n}", kind="job")) for n in range(2)]
    loop.run_until(100)
    order = sorted([*chats, *jobs], key=lambda h: h.at[0])
    assert [order.index(j) for j in jobs] == [9, 19]


# -- leaving -------------------------------------------------------------------------------------------------------
def test_a_customer_who_leaves_frees_the_memory_after_the_step():
    loop, server = lone()
    heard = send(loop, server, drawn(100, 50))
    loop.run_until(1.0)
    said = server.report().running
    server.cancel(heard.run)
    loop.run_until(1.2)
    assert said == 1 and not server.batch and server.memory.held == 0 and heard.ends == []


def test_a_customer_can_leave_while_reading_and_while_waiting():
    loop, server = lone(Batching(piece=50, step=None, keep_free=0.0))
    first, second = send(loop, server, drawn(800, 5, "a")), send(loop, server, drawn(800, 5, "b"))
    loop.run_until(0.2)
    server.cancel(first.run)
    server.cancel(second.run)
    loop.run_until(100)
    assert first.ends == second.ends == [] and server.memory.held == 0 and server.report().waiting == server.report().unread == 0


def test_a_crash_ends_everything_and_says_how_far_it_was():
    loop, server = lone(replace(WHOLE, most=1))
    first, second = send(loop, server, drawn(100, 50, "a")), send(loop, server, drawn(100, 50, "b"))
    loop.run_until(1.05)  # 210 ms, then steps of 110 ms
    server.crash()
    assert (first.end.finish, first.end.written, second.end.written) == ("lost", 8, 0)
    late = send(loop, server, drawn())
    loop.run_until(5)
    assert late.end.finish == "lost" and server.memory.used == 0 and server.report().unread == 0
    server.crash()  # a dead server cannot die


def test_all_words_were_out_and_only_the_end_was_missing():
    loop, server = lone()
    work = text("write 5 words")
    for _ in range(5):
        work.prompt.write()
    heard = send(loop, server, Work("", "mia", work.prompt, 100, written=5))
    loop.run_until(1)
    assert heard.said == [] and (heard.end.finish, heard.end.written) == ("stop", 5)


def test_a_report_counts_what_was_taken_and_not_read():
    loop, server = lone(Batching(piece=100, step=None, keep_free=0.0))
    for own, tokens in (("a", 300), ("b", 500), ("c", 400)):
        send(loop, server, drawn(tokens, 5, own))
    loop.run_until(0.25)  # one step of 200 ms is over
    report = server.report(copy=True)
    assert (report.running, report.waiting, report.unread) == (2, 1, 300 + 500 + 400 - 100)
    assert (report.at, report.free, report.limit) == (0.25, 200, 1_000) and report.blocks == frozenset()
    loop.run_until(5.0)
    assert report.blocks == frozenset() != server.report().blocks


def test_who_has_left_the_line_is_not_in_the_report():
    loop, server = lone(replace(WHOLE, most=1))
    heard = [send(loop, server, drawn(300, 50, n)) for n in range(5)]
    loop.run_until(1.0)
    for one in heard[2:]:
        server.cancel(one.run)
    report = server.report()
    assert (report.waiting, report.unread) == (1, 300)


def test_a_server_that_has_not_taken_a_step_is_not_slow_yet():
    loop, server = lone()
    server.slow = 7.0
    assert server.report().pace == 1.0
    send(loop, server, drawn(100, 5))
    loop.run_until(1.0)
    assert server.report().pace == 1.0  # its first slow step is still running: 7 * 210 ms
    loop.run_until(1.5)
    assert server.report().pace == 7.0


def test_a_dead_server_keeps_no_prompt():
    loop, server = lone()
    send(loop, server, text("secret " * 50))
    loop.run_until(0.05)
    server.crash()
    assert not server._reads and not server.batch and not server.memory.blocks


def test_a_server_that_keeps_nothing_reads_everything_again():
    for share, cached in ((True, 200), (False, 0)):
        loop, server = lone(replace(WHOLE, share=share))
        send(loop, server, drawn(250, 5, "same"))
        loop.run_until(10)
        again = send(loop, server, drawn(250, 5, "same"))
        loop.run_until(20)
        assert again.end.cached == cached == server.count.cached and again.end.read == 250 - cached


def test_the_next_question_finds_the_answer_in_the_memory_as_well():
    loop, server = lone()
    send(loop, server, drawn(150, 80, "talk"))
    loop.run_until(20)
    later = send(loop, server, drawn(290, 5, "talk"))
    loop.run_until(40)
    assert later.end.cached == 200  # 150 of the question, 50 of the answer; the block after that is not full


def test_the_last_token_is_always_read():
    loop, server = lone()
    send(loop, server, drawn(200, 5, "same"))
    loop.run_until(10)
    again = send(loop, server, drawn(200, 5, "same"))
    loop.run_until(20)
    assert (again.end.cached, again.end.read) == (100, 100)


# -- leaping over steps that are all alike ---------------------------------------------------------------------------
def crowded(leap, seed, **rules):
    """Ten minutes of everything at once. Returns what everybody got."""
    rng = random.Random(seed)
    loop, server = lone(Batching(**rules), LARGE, leap=leap)
    heard = []

    def come(n):
        if loop.now > 600:
            return
        loop.after(rng.expovariate(1.7), come, n + 1)
        kind = "job" if rng.random() < 0.2 else "chat"
        work = drawn(
            min(20_000, int(rng.lognormvariate(6.5, 0.9))) + 500, int(rng.lognormvariate(5.2, 0.8)) + 1, n, 2_000, kind, beginning=n % 5, shared=5
        )
        heard.append(send(loop, server, work))
        if rng.random() < 0.1:
            loop.after(20 * rng.random(), server.cancel, heard[-1].run)
        if rng.random() < 0.1:
            loop.after(5 * rng.random(), server.report)

    come(0)
    loop.run_until(570 + 20 * rng.random())
    if seed % 2:
        server.crash()
    loop.run_until(3_000)
    return server, heard


@pytest.mark.parametrize(
    "seed, rules",
    list(
        enumerate(
            [
                {},
                {"full": "wait"},
                {"keep_free": 0.0, "most": 200},
                {"step": None, "piece": 700},
                {"mode": "fixed"},
                {"give_way": False, "share": False},
            ]
        )
    ),
)
def test_a_leap_gives_the_same_as_every_step_alone(seed, rules):
    (quick, a), (slow, b) = crowded(True, seed, **rules), crowded(False, seed, **rules)
    assert len(a) == len(b) > 800
    for x, y in zip(a, b):
        assert x.at == pytest.approx(y.at, abs=1e-6) and len(x.ends) == len(y.ends)
        for one, other in zip(x.ends, y.ends):
            assert one.pause == pytest.approx(other.pause, abs=1e-6)
            assert replace(one, pause=0) == replace(other, pause=0)
    assert quick.count.gaps == slow.count.gaps and quick.count.busy == pytest.approx(slow.count.busy)
    for name in ("steps", "read", "again", "cached", "written", "put_back"):
        assert getattr(quick.count, name) == getattr(slow.count, name)
    assert quick.memory.held == slow.memory.held == 0 and quick.memory.peak <= LARGE.memory


def test_somebody_who_comes_in_the_middle_of_a_leap_waits_only_for_one_step():
    loop, server = lone()
    send(loop, server, drawn(100, 90, "a"))
    loop.run_until(3.0)
    second = send(loop, server, drawn(10, 5, "b"))
    loop.run_until(20)
    assert second.at[0] - 3.0 < 0.11 + 0.13 + 1e-9


def test_listeners_may_send_the_next_request_at_once():
    loop, server = lone(replace(WHOLE, most=1))

    class Eager(Heard):
        def ended(self, end):
            super().ended(end)
            if len(chain) < 5:
                chain.append(Eager(loop))
                server.submit(drawn(10, 3, len(chain)), chain[-1])

    chain = [Eager(loop)]
    server.submit(drawn(10, 3), chain[0])
    loop.run_until(100)
    assert [h.end.finish for h in chain] == ["stop"] * 5
    assert all(later.at[0] - earlier.ended_at == pytest.approx(0.12) for earlier, later in zip(chain, chain[1:]))  # no step is wasted
