"""The simulations: do they agree with the formulas, are the crowds what they say, and does every example hang together?

Author: Animesh Kumar Dubey
"""

import gc
import json
import math
import multiprocessing
import random
import signal
import time
from collections import Counter
from statistics import mean, median

import pytest

from serving import demo, formulas
from serving.prompts import Drawn
from serving.scenarios import LOAD_TEST, SCENARIOS
from serving.settings import LARGE, Batching, Limits, Promise, Routing
from serving.sim import batches, choosing, day, growth, lab, limits, paper, traffic, trouble
from serving.tables import TABLES
from serving.work import End, Work

pytestmark = pytest.mark.unit


# -- against the formulas -------------------------------------------------------------------------------------------------
@pytest.mark.parametrize("tail", [0.0, 0.8])
@pytest.mark.parametrize("rate", [0.4, 1.2])
def test_a_server_at_a_steady_rate_is_what_the_formula_says(tail, rate):
    kind = paper._kind(tail)
    mix = formulas.Mix.of(paper.sample(kind, 20_000))
    # Not every crowd has exactly this rate. The formula gets the one that this crowd had.
    at = formulas.at_rate(LARGE, mix, len(list(traffic.steady(kind, rate, 2_000.0, 1))) / 2_000)
    found = paper._measure(tail, rate, 1)
    assert found["step_ms"] == pytest.approx(1_000 * at.step, rel=0.03) and found["held"] == pytest.approx(mix.held, rel=0.07)
    # People come at random. In a busy minute the steps are longer, and more people meet them. So under load a few more are
    # writing than the average says. And the formula knows only those who write: the others in the batch still read.
    assert 0.98 * at.batch < found["writers"] < 1.15 * at.batch and found["writers"] < found["batch"] < 1.2 * at.batch


@pytest.mark.parametrize("piece", [None, 1_000, 100])
def test_a_long_prompt_stops_the_others_for_as_long_as_the_formula_says(piece):
    found = batches._one_long(piece)
    assert found["longest_gap_ms"] == found["gap_formula_ms"]
    # The book comes in the middle of a step, and waits for its end.
    assert 0 <= found["first_word_s"] - found["first_word_formula_s"] <= 0.05


def test_a_full_batch_writes_what_the_formula_says():
    lone = lab.Lone(LARGE, Batching(most=16, step=None))
    asked = [lab.Asked(lone.loop, Work("", "a", Drawn(100, 1_000, n), 2_000)) for n in range(16)]
    for one in asked:
        lone.send(one.work, one)
    lone.loop.run_until(60)
    [last] = {a.last for a in asked}
    # The first word comes with reading, and 999 steps write the rest.
    assert last == pytest.approx(formulas.step(LARGE, 1_600, 16) + 999 * formulas.step(LARGE, 0, 16))
    assert 16 * 999 / (last - asked[0].first) == pytest.approx(formulas.words_per_second(LARGE, 16))


def test_the_formula_for_spare_servers_against_the_simulation():
    """With as many as the formula says few promises are broken, and with none many."""
    none, enough = growth._reserve(0, False, 1), growth._reserve(2, False, 1)
    assert none["broken_pct"] > 5 > 1 > enough["broken_pct"]


# -- the crowds -----------------------------------------------------------------------------------------------------------------
def test_lengths_have_the_mean_that_was_asked_for_and_a_long_tail():
    rng = random.Random(1)
    drawn = [traffic.Length(1_000).draw(rng) for _ in range(50_000)]
    assert mean(drawn) == pytest.approx(1_000, rel=0.02) and median(drawn) == pytest.approx(1_000 * 0.726, rel=0.03) and max(drawn) > 10_000
    assert traffic.Length(1_000, 0).draw(rng) == 1_000 and max(traffic.Length(1_000, 2, most=3_000).draw(rng) for _ in range(500)) == 3_000


def test_a_length_that_is_cut_can_have_the_average_that_was_asked_for():
    """With a long tail the cut takes 7% away. Two mixes with the same average would then not be compared at the same load."""
    rng = random.Random(1)
    assert traffic.Length(250, 1.3, most=2_000).average() == pytest.approx(250 * 0.927, rel=0.005)
    for spread in (0.8, 1.3):
        length = traffic.Length.with_average(250, spread, 2_000)
        assert length.average() == pytest.approx(250, rel=1e-4) and length.mean > 250
        assert mean(length.draw(rng) for _ in range(100_000)) == pytest.approx(250, rel=0.02)
    assert traffic.Length(250, 0, most=100).average() == 100 and traffic.Length.with_average(250, 0.0, 2_000).draw(rng) == 250


def test_the_three_mixes_on_paper_differ_only_in_their_tails():
    for tail in (0.0, 0.8, 1.3):
        kind = paper._kind(tail)
        assert kind.question.average() == pytest.approx(1_000, rel=1e-3) and kind.answer.average() == pytest.approx(250, rel=1e-3)


def test_a_crowd_that_is_settled_asks_as_much_at_the_beginning_as_at_the_end():
    """Conversations grow. A crowd that has just begun asks for less, and whatever is measured then flatters the servers."""
    def ends(crowd):
        asked = [(at, w.asked) for at, w in crowd(choosing.TALK, 4.0, 2_400, 1)]
        return [mean(tokens for at, tokens in asked if begin <= at < begin + 300) for begin in (0, 2_100)]

    first, last = ends(traffic.steady)
    assert first < 0.9 * last
    first, last = ends(traffic.settled)
    assert first == pytest.approx(last, rel=0.04)


def test_the_window_in_which_routers_are_compared_is_steady():
    """Two windows, one after the other, say the same as one."""
    short, long = (choosing._run(choosing.TALK, 4.0, Routing(), 1, window=w) for w in (300.0, 600.0))
    assert short["useful_pct"] == pytest.approx(long["useful_pct"], abs=2) and short["cached_pct"] == pytest.approx(long["cached_pct"], abs=3)
    assert short["prompt"] == pytest.approx(long["prompt"], rel=0.05)


def test_the_same_seed_is_the_same_crowd():
    def rows(seed):
        return [(at, w.customer, w.asked, w.prompt.length()) for at, w in traffic.steady(choosing.TALK, 2.0, 100, seed)]

    assert rows(1) == rows(1) != rows(2)
    assert len(rows(1)) == pytest.approx(200, rel=0.25) and all(0 < at < 100 for at, *_ in rows(1))


def test_a_rate_that_changes():
    times = [at for at, _ in traffic.arrivals(traffic.Source(traffic.CHAT, 1), lambda now: 1.0 if now < 500 else 5.0, 5.0, 1_000, begin=100)]
    assert min(times) >= 100
    assert sum(at < 500 for at in times) == pytest.approx(400, rel=0.2) and sum(at >= 500 for at in times) == pytest.approx(2_500, rel=0.1)


def test_a_conversation_goes_on_with_everything_that_was_said():
    source, last, went_on = traffic.Source(choosing.TALK, 1), {}, 0
    for now in range(0, 40_000, 10):
        work = source.draw(float(now))
        name = work.prompt.name(20)
        assert [work.prompt.name(n) for n in range(20)] == [(work.customer, n) for n in range(20)]  # 2,000 tokens of instructions
        if name in last:
            before, answer, customer = last[name]
            went_on += 1
            assert work.asked > before + answer and work.customer == customer and work.asked + answer <= 14_000
        last[name] = work.asked, min(work.prompt.length(), work.largest), work.customer
    assert went_on / 4_000 == pytest.approx(choosing.TALK.again, abs=0.1)


def test_a_few_customers_send_most():
    source = traffic.Source(choosing.TALK, 1)
    count = Counter(source.draw(0.0).customer for _ in range(10_000))
    assert count["talk-0"] / 10_000 == pytest.approx(0.19, abs=0.02) and len(count) > 90


# -- the laboratory --------------------------------------------------------------------------------------------------------------
def test_percentiles():
    assert [lab.percentile(range(1, 101), s) for s in (0.0, 0.5, 0.95, 0.99, 1.0)] == [1, 50, 95, 99, 100]
    assert lab.percentile([3, 1, 2], 0.5) == 2 and lab.percentile([7], 0.99) == 7
    count = Counter({0.1: 95, 9.0: 5})
    assert lab.of_counter(count, 0.95) == 0.1 and lab.of_counter(count, 0.96) == 9.0 and lab.of_counter(Counter(), 0.5) is None
    assert lab.pct(1, 0) is None and lab.pct(1, 3) == 33.3


def test_what_counts_as_useful():
    def one(first, last, written=11, finish="stop", kind="chat"):
        asked = lab.Asked(type("Clock", (), {"now": 10.0}), Work("", "a", Drawn(1, 1, 1), 1, kind))
        asked.first, asked.last, asked.end = first, last, End(finish, written) if finish else None
        return asked

    assert one(12.0, 13.0).good() and not one(12.1, 13.0).good()  # two seconds for the first word
    assert not one(12.0, 13.1).good()  # a tenth of a second for each of the other ten
    assert not one(12.0, 13.0, finish="interrupted").good() and not one(12.0, None, finish=None).good() and not one(None, 13.0).good()
    assert one(500.0, 3_610.0, kind="job").good() and not one(500.0, 3_611.0, kind="job").good()
    assert one(12.1, 13.0).good(Promise(first=3.0))
    crowd = [one(12.0, 13.0), one(12.5, 13.0), one(None, None, finish=None)]
    assert lab.useful(crowd) == 33.3 and lab.firsts(crowd) == {"first_p50_s": 2.0, "first_p95_s": 2.5, "first_p99_s": 2.5}
    assert lab.useful([]) is None and lab.between(crowd, 0, 10) == [] and len(lab.between(crowd, 10, 11)) == 3


def test_the_middle_of_several_runs_also_if_some_of_them_have_no_number():
    assert lab.middle([3, None, 1.04]) == 2.0 and lab.middle([None]) is None and lab.middle([1.24], 0) == 1
    assert lab.middles([{"a": 1, "b": None}, {"a": 2, "b": None}]) == {"a": 1.5, "b": None}


def test_many_processes_give_the_same_as_one(monkeypatch):
    calls = [(lab.percentile, [3, 1, 2], share) for share in (0.1, 0.5, 0.9)]
    monkeypatch.setattr("os.sched_getaffinity", lambda pid: {0, 1})
    assert lab.spread(calls) == [1, 2, 3]
    monkeypatch.setattr("os.sched_getaffinity", lambda pid: {0})
    assert lab.spread(calls) == [1, 2, 3] == [lab._call(f, tuple(a)) for f, *a in calls]


def test_a_worker_seldom_looks_for_rubbish_and_ends_at_ctrl_c():
    before, handler = gc.get_threshold(), signal.getsignal(signal.SIGINT)
    try:
        lab._worker()
        assert gc.get_threshold()[0] == 200_000 and signal.getsignal(signal.SIGINT) is signal.SIG_DFL
    finally:
        gc.set_threshold(*before)
        signal.signal(signal.SIGINT, handler)


def test_ctrl_c_ends_the_first_process_as_well_while_others_work(monkeypatch):
    """As an exception it stopped the closing of the pool once in sixty times, and nothing ever ended."""
    seen = []

    class Pool(lab.ProcessPoolExecutor):
        def __exit__(self, *problem):
            seen.append(signal.getsignal(signal.SIGINT))
            return super().__exit__(*problem)

    monkeypatch.setattr(lab, "ProcessPoolExecutor", Pool)
    monkeypatch.setattr("os.sched_getaffinity", lambda pid: {0, 1})
    before = signal.getsignal(signal.SIGINT)
    assert lab.spread([(max, 1, 2), (max, 3, 4)]) == [2, 4]
    assert seen == [signal.SIG_DFL] and signal.getsignal(signal.SIGINT) is before


def test_a_simulation_that_fails_ends_all_of_them(monkeypatch):
    monkeypatch.setattr("os.sched_getaffinity", lambda pid: {0, 1})
    before = signal.getsignal(signal.SIGINT)  # a program that was started in the background ignores it
    with pytest.raises(ZeroDivisionError):
        lab.spread([(divmod, 1, 0), *[(time.sleep, 0.2)] * 1_000])
    assert not multiprocessing.active_children() and signal.getsignal(signal.SIGINT) is before


# -- every example, small ---------------------------------------------------------------------------------------------------------
def test_people_without_patience_leave():
    lone = lab.Lone(LARGE, Batching(mode="one"))
    people = batches.impatient(lone, iter([(0.0, Work("", "a", Drawn(100, 200, n), 2_000)) for n in range(2)]))
    lone.loop.run_until(30)
    assert [a.end is not None for a in people.asked] == [True, False]


def test_no_limit_and_one_in_tokens():
    free, tokens = limits._four(limits.NONE, 1, 480.0), limits._four(limits.LIMITS["40,000 tokens a minute, reserved"], 1, 480.0)
    assert free["bot_useful_pct"] < 10 < 80 < tokens["bot_useful_pct"] and tokens["reports_answered_pct"] < 50
    assert limits._one_customer(Limits(tokens=20_000, running=None), 1, 300.0)["overdrawn"] == 0


def test_the_router_and_the_beginnings():
    score, turn = (choosing._run(choosing.TALK, 4.0, Routing(rule=rule), 1, window=200.0) for rule in ("score", "in turn"))
    assert score["cached_pct"] > turn["cached_pct"] + 10 and score["useful_pct"] > turn["useful_pct"]


def test_an_answer_that_moves_is_the_same_answer():
    one = trouble._word_by_word()
    assert one["same_as_undisturbed"] and one["words"] == 60 and one["moves"] == 1
    # The first server read the nine words of the question; the second one read them again, and the 25 of the answer.
    assert (one["read"], one["read_again"]) == (9 + 34, 34)


def test_the_moment_from_which_on_promises_are_broken():
    def minute(n, good):
        return [lab.Asked(type("Clock", (), {"now": 60.0 * n + k}), Work("", "a", Drawn(1, 1, 1), 1)) for k in range(10) if good or k < 5]

    asked = [a for n in range(30) for a in minute(n, True)]
    for a in asked:
        a.first = a.came + (1.0 if a.came < 1_200 else 5.0)
        a.last, a.end = a.first, End("stop", 1)
    assert growth._breaks(asked, 1_800) == 1_200
    asked[23 * 10].first = asked[23 * 10].last = asked[23 * 10].came  # one of ten is not enough for a good minute
    assert growth._breaks(asked, 1_800) == 1_200
    for a in asked[23 * 10 : 24 * 10]:
        a.first = a.last = a.came  # but a good minute in between begins the count again
    assert growth._breaks(asked, 1_800) == 1_440
    assert growth._breaks([a for a in asked if a.came < 1_200], 1_200) is None


def test_the_typical_seed():
    assert growth._typical([None, 3.0, 1.0], math.inf) == 3.0 and growth._typical([None, None, 1.0], math.inf) is None
    assert growth._typical([4.0, 1.0, 2.0, 3.0], math.inf) == 2.0 and growth._typical([], math.inf) is None
    runs = [{"breaks": b, "fires": {"x": f}} for b, f in ((100.0, 40.0), (100.0, 150.0), (200.0, 100.0), (None, 5.0))]
    assert growth._lead(runs, "x") == 60.0  # the seed in which it was never too late has no lead
    assert growth._lead([*runs, {"breaks": 9.0, "fires": {"x": None}}], "x") == -50.0  # never is the worst lead of all
    assert growth._lead([{"breaks": 9.0, "fires": {"x": None}}], "x") is None and growth._lead([], "x") is None


@pytest.mark.parametrize("name", [*day.VERSIONS, *day.STEPS])
def test_a_day_of_24_minutes(name, monkeypatch):
    monkeypatch.setattr(day, "SHORT", 60.0)
    one = day._live(name)
    assert one["chats"] == pytest.approx(60 * sum(day.CURVE), rel=0.1) and len(one["curve"]) == 48
    assert one["dollars"] == pytest.approx(4 * one["server_hours"] + one["small_hours"], abs=0.3)
    assert one["useful_words"] > 0


def shape(value):
    """What a result looks like, without its numbers."""
    if isinstance(value, dict):
        return {key: shape(v) for key, v in value.items()}
    return [shape(v) for v in value] if isinstance(value, list) else ""


@pytest.mark.parametrize("name", list(SCENARIOS))
def test_every_example_hangs_together(name, monkeypatch, golden):
    """Every kind of simulation runs once, in this process, and stands for all others of its kind."""
    known = {}

    def spread(calls):
        results = []
        for function, *arguments in calls:
            kind = function, *[a for a in arguments if isinstance(a, bool)], function is growth._lend and arguments[0] == "no batch jobs"
            kind += (arguments[0],) if function is day._live else ()  # its rows go by name
            if kind not in known:
                known[kind] = function(*arguments)
            results.append(known[kind])
        return results

    monkeypatch.setattr(day, "SHORT", 60.0)
    for module in (batches, choosing, day, growth, limits, paper, trouble):
        monkeypatch.setattr(module, "spread", spread)
    result = json.loads(json.dumps(SCENARIOS[name]()))
    if len(lab.SEEDS) == 4 and name != "day":
        assert shape(result) == shape(golden(name))
    assert [len(t) for t in TABLES[name](result)] == [len(t) for t in TABLES[name](golden(name))]


# -- the demo --------------------------------------------------------------------------------------------------------------------------
def test_the_demo_prints_tables_and_says_what_does_not_hold(golden):
    said = []
    assert demo.show(["one_request"], golden, said.append)
    assert said[0] == "## one_request" and any(line.startswith("| 0") or "| Since Mia asked" in line for line in said)
    assert "[ok] no step takes longer than 100 ms" in said
    broken = golden("one_request")
    broken["steps"][0]["step_ms"] = 101
    said.clear()
    assert not demo.show(["one_request"], lambda name: broken, said.append) and "[FAIL] no step takes longer than 100 ms" in said
    assert said[-1].startswith("The claims are about the numbers that settings.py comes with")
    assert not demo._holds(lambda d: d["x"] < 1, {"x": None})  # nothing was measured, so nothing can be claimed
    assert not demo._holds(lambda d: demo._row(d["rows"], spare=7), {"rows": []})  # the formula wants more than the table has


def test_the_demo_shows_everything_but_the_load_test(golden, monkeypatch, capsys):
    monkeypatch.setattr(demo, "SCENARIOS", {name: lambda name=name: golden(name) for name in SCENARIOS})
    assert demo.main() == 0
    out = capsys.readouterr().out
    assert [line[3:] for line in out.splitlines() if line.startswith("## ")] == [n for n in SCENARIOS if n not in LOAD_TEST]
    assert "FAIL" not in out
    monkeypatch.setitem(demo.CLAIMS, "limits", [("never", lambda d: False)])
    assert demo.main() == 1
