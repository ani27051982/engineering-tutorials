"""Regression: the README must match what is there: every table of the examples, the numbers and sentences that are listed
below, the samples in Python, the tour and the samples of the API, links inside the lesson, and the names of tests,
metrics, paths and statuses. A number in the text that stands in no test here is checked by a reader and not by a machine.

Author: Animesh Kumar Dubey
"""

import json
import re
import subprocess
import sys
from pathlib import Path

import pytest

from serving import doors, formulas, live, sample, server
from serving.gateway import Gateway
from serving.metrics import BREAKER, parse
from serving.scenarios import SCENARIOS
from serving.server import TINY
from serving.settings import LARGE, SMALL, USUAL
from serving.tables import TABLES
from tests.integration.conftest import stage  # noqa: F401  (a fixture)

pytestmark = pytest.mark.regression

LESSON = Path(__file__).parents[2]
README = (LESSON / "README.md").read_text()
FLAT = re.sub(r"\s+", " ", README)  # a sentence may go on in the next line
CODE = "\n".join(path.read_text() for path in sorted((LESSON / "serving").rglob("*.py")))
#: Two tables are shown in part, and the page says so. How many rows of each there have to be.
SHORTENED = {("one_request", 0): 8, ("long_prompts", 1): 12}


def section(begin, end):
    start = README.index(begin)
    return README[start:README.index(end, start)]


@pytest.mark.parametrize("name", SCENARIOS)
def test_every_table_is_in_the_readme(name, golden):
    tables = TABLES[name](golden(name))
    assert tables
    for number, table in enumerate(tables):
        if (name, number) in SHORTENED:
            [shown] = re.findall(re.escape("\n".join(table[:2])) + r"\n((?:\|.*\n)+)", README)
            rows = shown.splitlines()
            assert rows == [line for line in table[2:] if line in rows] and len(rows) == SHORTENED[name, number]
        else:
            assert len(table) > 2 and "\n".join(table) + "\n\n" in README  # and no row that is not there any more


def row(rows, **wanted):
    [found] = [r for r in rows if all(r[k] == v for k, v in wanted.items())]
    return found


def test_numbers_in_the_text(golden):
    """The ones that a change of the simulation would move, each in the sentence that uses it."""
    limits, batch, long, full = (golden(n) for n in ("limits", "running_batch", "long_prompts", "memory_full"))
    choosing, new, spares, dies = (golden(n) for n in ("choosing", "new_server", "spares", "server_dies"))
    paper, day, one = golden("capacity_on_paper"), golden("day"), golden("one_request")
    size = {s["most"]: s for s in batch["sizes"]}
    dead = {r["way"]: r for r in dies["rows"] if r["rate"] == 6.0}
    moved, ended = dead["go on elsewhere, read in steps of 100 ms"], dead["the answers end"]
    small = dead["in steps of 100 ms, and the smaller model after 1 s"]
    ways = [r for r in dead.values() if r is not small]
    first, often, everything = day["versions"]
    steps, plans, fits = day["steps"], paper["plans"], row(full["rows"], rule="wait until the largest answer fits", rate=0.8)
    jobs = {j["way"]: j for j in spares["jobs"]}
    fewer = 100 - 100 * jobs["batch jobs that give way"]["job_tokens_min"] / jobs["batch jobs, first come, first served"]["job_tokens_min"]
    less = 100 - 100 * jobs["batch jobs that give way"]["job_tokens_min"] / jobs["batch jobs, chat first in line"]["job_tokens_min"]
    lone = row(new["rows"], rate=7.0, rule="only the beginning, no bound")
    sentences = [
        f"the largest answer, {one['log']['taken']:,} tokens. Mia has used {one['log']['used']}.",
        f"the first one and its answer, {one['again']['prompt_tokens']} tokens. {one['again']['cached_tokens']} of them are cached",
        f"They peak at {max(size.values(), key=lambda s: s['useful_words_s'])['most']}, and at 80 hardly any",
        f"which makes {size[80]['step_ms']} ms a word",
        f"a second: {size[4]['words_s']} at 4, {size[80]['words_s']} at 80",
        f"from {size[56]['useful_words_s']} at 56 to {size[80]['useful_words_s']} at 80",
        f"{row(full['rows'], rule='put back, keep 0% free', rate=1.2)['put_back']:,.0f} times somebody is put back",
        f"except in one of four crowds without the bound ({row(new['rows'], rate=4.5, rule='only the beginning, no bound')['lowest_pct']}%)",
        f"{lone['share_pct']}% of the requests go there, and the p95 of the first word is {int(lone['first_p95_s'])} s",
        f"One server is counted as {spares['one_server']} chats a second",
        f"The price is {fewer:.0f}% fewer job tokens than first come, first served, and {less:.0f}% fewer than with chats first",
        f"{jobs['batch jobs, first come, first served']['crowd_useful_pct']}% of the chats in the crowd are useful",
        f"between {min(r['until_back_lowest_pct'] for r in ways)} and {max(r['until_back_highest_pct'] for r in ways)}% of the answers are useful until",
        f"It takes {small['smaller_pct']:.0f}% of the answers, and {small['until_back_useful_pct']:.0f}% are useful instead of {moved['until_back_useful_pct']:.0f}%",
        f"{ended['minute_useful_pct']:.0f}% and not {moved['minute_useful_pct']:.0f}% in the first minute",
        f"little of that is left, {ended['until_back_useful_pct']:.0f}% and not {moved['until_back_useful_pct']:.0f}%.",
        f"the pause is {dies['one_answer']['gap_at_the_move_ms']:.0f} ms instead of {dies['one_answer']['usual_gap_ms']:.0f}",
        f"one place holds {paper['averages'][2]['held']:,} tokens",
        f"half of an average answer say {paper['averages'][2]['held_naive']:,}",
        f"one server can take **{paper['paper']} chats a second**",
        f"filled to {paper['enough'][0]['holds_to_pct']}%, and eight of them to {paper['enough'][3]['holds_to_pct']}%",
        f"{plans[0]['servers']} + {plans[0]['spare']} servers for 10 chats a second at the peak, {plans[1]['servers']} + {plans[1]['spare']} for 100, "
        f"and {plans[2]['servers']} + {plans[2]['spare']} for 1,000",
        f"${plans[0]['dollars_month']:,} a month",
        f"${plans[1]['dollars_month']:,}.**",
        f"{plans[1]['zones']} servers in three equal zones",
        "loses one answer in five, and costs more",
        f"keeps {everything['useful_pct']}% of the promises",
        f"because {everything['cached_pct']:.0f}% are cached",
        f"keeps {everything['in_the_flood_useful_pct']}% in the usual crowd, **and {everything['in_the_flood_lowest_pct']}% in the worst of four**",
        f"({everything['tokens_s'] - everything['words_s']:,.0f} a second and not {first['tokens_s'] - first['words_s']:,.0f}, without",
        f"bring the day from {steps[3]['useful_pct']:.0f} to {steps[6]['useful_pct']}%",
        f"at 0.8 a second only {fits['held_pct']:.0f}% of the memory is in use, and two people in five leave",
        f"at 9:00 no chat is useful any more, and that lasts for {['nine', 'ten', 'eleven'][round(sum(p['useful_pct'] < 1 for p in first['curve']) / 2) - 9]} of the day's hours",
        f"({steps[0]['useful_pct']:.0f} to {steps[1]['useful_pct']:.0f}%)",
        f"({steps[2]['useful_pct']:.0f} to {steps[3]['useful_pct']:.0f}%, and a quarter cheaper)",
        f"the worst crowd still has only {steps[6]['in_the_flood_lowest_pct']}% there",
        f"with {round(first['chats'], -3):,.0f} chats",
    ]
    assert [s for s in sentences if s not in FLAT] == []
    assert often["useful_pct"] == pytest.approx(80, abs=2) and often["dollars"] > max(first["dollars"], everything["dollars"])
    assert limits["guesses"][2]["taken"].endswith("16,000 words") and limits["guesses"][2]["used_pct"] == pytest.approx(50, abs=1)
    assert [b["useful_pct"] for b in long["budget"][:3]] == pytest.approx([97.5] * 3, abs=0.5)
    score, turn = (row(choosing["rows"], kind="talk", rate=4.0, rule=r)["useful_pct"] for r in ("score", "in turn"))
    assert f"keeps {score:.0f}% of the promises, and the two simple rules {turn:.0f} and" in FLAT


def test_the_model_of_a_server_is_the_one_of_the_settings():
    text = section("### The model of a server", "### The batch")
    rows = re.findall(r"^\| `([FRW])` \| ([\d.]+) ms \| ([\d.]+) ms", text, re.MULTILINE)
    assert [name for name, _, _ in rows] == ["F", "R", "W"]
    for name, large, small in rows:
        field = {"F": "fixed", "R": "per_read", "W": "per_word"}[name]
        assert (float(large), float(small)) == pytest.approx((1_000 * getattr(LARGE, field), 1_000 * getattr(SMALL, field)))
    assert f"| memory | {LARGE.memory:,} tokens | {SMALL.memory:,} tokens |" in text
    assert f"= {LARGE.start:.0f} s |" in text and f"= {SMALL.start:.0f} s |" in text
    assert f"| price | ${LARGE.price:.0f} an hour | ${SMALL.price:.0f} an hour |" in text
    assert f"32 answers takes {1_000 * formulas.step(LARGE, 0, 32):.0f} ms" in FLAT


def test_what_a_million_tokens_cost(golden):
    """The table about servers of one's own: from the plans, or for one server from what it can be filled to alone."""
    paper = golden("capacity_on_paper")
    tokens = paper["plans"][0]["tokens_s"] / paper["plans"][0]["peak_s"]
    fleets = [(LARGE.price, paper["enough"][0]["holds_to_pct"] / 100 * paper["paper"] * tokens)]
    fleets += [((p["servers"] + p["spare"]) * LARGE.price, p["tokens_s"]) for p in (paper["plans"][0], paper["plans"][2])]
    rows = re.findall(r"^\| [\d]+ servers?.*?\| \$([\d.]+) \| \$([\d.]+) \| \$([\d.]+) \|$", section("### When not to run", "## Failure modes"), re.MULTILINE)
    assert len(rows) == 3
    for shown, (dollars, a_second) in zip(rows, fleets):
        full = dollars / (a_second * 3_600 / 1e6)
        assert [float(x) for x in shown] == pytest.approx([full, 2 * full, 10 * full], abs=0.0051)


def test_the_python_samples_run(capsys):
    samples = re.findall(r"```python\n(.*?)```", README, re.DOTALL)
    assert len(samples) == 2
    for text in samples:
        exec(compile(text, "README.md", "exec"), {})  # their own asserts are the check
    said = capsys.readouterr().out
    assert f"`{said.strip()}`" in README
    sample.main()
    assert capsys.readouterr().out == said


def test_every_test_the_readme_names_exists():
    named = set(re.findall(r"`(test_\w+)`", README))
    code = "\n".join(path.read_text() for path in (LESSON / "tests").rglob("test_*.py"))
    assert len(named) > 70 and [name for name in sorted(named) if f"def {name}(" not in code] == []


def test_every_named_bug_is_in_the_readme():
    bugs = re.findall(r"def (test_bug_\w+)\(", (LESSON / "tests/regression/test_bugs.py").read_text())
    assert len(bugs) == 55 and [name for name in bugs if f"`{name}`" not in section("## Tests", "## Common mistakes")] == []


def test_the_number_of_tests():
    for suite in ("unit", "integration", "regression"):
        run = subprocess.run([sys.executable, "-m", "pytest", "--collect-only", "-m", suite, f"tests/{suite}", "-p", "no:cacheprovider"],
                             cwd=LESSON, capture_output=True, text=True, timeout=300)
        [found] = re.findall(r"^(\d+) tests collected", run.stdout, re.MULTILINE)
        assert f"| `make test-{suite}` | {found} |" in README, f"{suite} has {found} tests"


def test_every_link_inside_the_lesson_works():
    text = re.sub(r"```.*?```", "", README, flags=re.DOTALL)
    links = set(re.findall(r"\]\((?!https?:)([^)\s]+)\)", text))
    # Only what is in this folder: the lesson has to pass its tests without its neighbours.
    paths = {link.partition("#")[0] for link in links if not link.startswith("../")} - {""}
    assert len(paths) > 30 and [path for path in sorted(paths) if not (LESSON / path).exists()] == []
    titles = [re.sub(r"[`*]|\[|\]\([^)]*\)", "", title) for title in re.findall(r"^#+ (.*)$", text, re.MULTILINE)]
    anchors = {re.sub(r"[^\w\- ]", "", title.lower()).replace(" ", "-") for title in titles}
    wanted = {link[1:] for link in links if link.startswith("#")}
    assert wanted and wanted <= anchors


def test_every_picture_is_shown_with_words_for_those_who_cannot_see_it():
    shown = dict((name, words) for words, name in re.findall(r"^!\[(.*?)\]\(docs/(\w+)\.png\)$", README, re.MULTILINE))
    assert set(shown) == {"architecture", "algorithms", "scaling", "deployment", "lld"} and min(map(len, shown.values())) > 150


def test_every_metric_the_readme_names_exists(stage):
    """Each with its labels and the values that they can have, as the running service gives them."""
    one = stage(TINY)
    one.ask("GET", "/health")  # so that there is a request to count
    text = one.ask("GET", "/metrics")[2]
    families = set(re.findall(r"^# TYPE (\w+) ", text, re.MULTILINE))
    labels = {name: {} for name in families}
    for series in parse(text):
        name, _, inside = series.partition("{")
        given = labels.setdefault(name, {})
        for key, value in re.findall(r'(\w+)="([^"]*)"', inside):
            given.setdefault(key, set()).add(value)
    table, alerts = section("### 4. Observability", "### 5. Load test"), section("### Alerts, and who they wake up", "### Runbook")
    assert f"has {len(families)} metrics" in table
    named = [re.fullmatch(r"([a-z_]+)(?:\{(.*)\})?", piece)
             for line in re.findall(r"^\| (`.*?) \|", table, re.MULTILINE) for piece in re.findall(r"`(.*?)`", line)]
    assert None not in named and {m[1] for m in named} == families
    queries = re.findall(r"^\| [^|`]+ \| `(.*?)`(?: for| \|)", alerts, re.MULTILINE)
    assert len(queries) == 8
    asked = [m for query in queries for m in re.finditer(r"\b([a-z]+(?:_[a-z]+)*)(?:\{(.*?)\})?(?=[\[) ])", query)
             if not re.match(r"sum|rate|by|max|increase|le$|histogram_quantile", m[1])]
    assert len(asked) == 12
    for m in named + asked:
        assert m[1] in labels, m[0]
        for key, _, wanted in re.findall(r'(\w+)(=~?"([^"]*)")?', m[2] or ""):
            assert key in labels[m[1]] and set(filter(None, wanted.split("\\|"))) <= labels[m[1]][key], m[0]
    book = section("### Runbook", "### Rolling out") + section("### 6. Capacity", "## Running it in production")
    assert {name for name in re.findall(r"`([a-z_]+_total)(?:\{.*?\})?`", book)} <= families
    assert "1 is open, 2 lets one request look" in table and BREAKER == {"closed": 0, "open": 1, "half_open": 2}


def test_the_table_of_statuses_is_what_the_code_answers():
    rows = {}
    for codes, text in re.findall(r"^\| (\d{3}(?:, \d{3})*) \| (.*) \|$", section("## API", "## How to run"), re.MULTILINE):
        for code in codes.split(", "):
            rows[int(code)] = text
    answers = {(status, finish) for finish, status in Gateway.STATUS.items()}
    answers |= {(int(status), word) for status, word in re.findall(r'(?:Problem|_refuse)\((\d{3}), "(\w+)"', CODE)}
    answers |= {(401, word) for word in re.findall(r'Refused\("(\w+)"\)', CODE)} | {(500, "internal"), (501, "not_supported")}
    assert len(answers) > 25 and [(s, word) for s, word in sorted(answers) if f"`{word}`" not in rows.get(s, "")] == []
    # And nothing in a row that no code says with this status. A stream that has begun can end in other ways: 200 names them.
    known = answers | {(status, "bad_request") for status in (414, 431, 505)} | {(200, finish) for _, finish in answers if finish in Gateway.STATUS}
    shown = {(status, word) for status, text in rows.items() for word in re.findall(r"`([a-z_]+)`", text)}
    assert {(s, word) for s, word in shown if word != "message"} <= known


def test_the_paths_of_the_api_exist(stage):
    """Each path of the table with its method, first with too small a role, then with the right one."""
    one = stage(TINY)
    text = section("## API", "```text")
    seen = 0
    for door, calls in re.findall(r"^\| (admin, \w+|lab) \| (.*?) \|", text, re.MULTILINE):
        role = door.removeprefix("admin, ").replace("lab", "operator")
        [method] = re.findall(r"(GET|POST) /admin/", calls)
        for path in re.findall(r"`(?:GET |POST )?/(?:admin/)?([\w/<>]+)`", calls):
            path = path.replace("<name>", "nobody").replace("<customer>", "mia")
            if role == "operator":
                assert one.admin(method, path, {}, "viewer")[0] == 403, path
            status, answer = one.admin(method, path, None if method == "GET" else {}, role)
            assert status in (200, 400) or answer["error"] == "no_such_server", (path, answer)
            seen += 1
    assert seen == 4 + 1 + 1 + 2 + 1 + 4
    [fields] = re.findall(r"`POST /v1/answers` `\{(.*?)\}`", text)
    [known] = re.findall(r"fields\(request\.body, (.*?)\)", CODE)
    assert sorted(re.findall(r"\w+", fields)) == sorted(re.findall(r"(\w+)=", known))
    assert f"(without it {USUAL.largest:,}, and {TINY.largest:,} in `make run`;" in FLAT


def test_the_waits_and_limits_that_the_text_names():
    s = USUAL
    texts = [
        f"{s.routing.patience:.0f} s in the line for a chat, {s.routing.move_patience:.0f} s for an answer that looks for its next server, "
        f"{s.deadline / 60:.0f} minutes for the whole chat, {s.routing.job_patience / 3_600:.0f} hours for a job in the line, {live.REPORT_PATIENCE:.0f} s for a report",
        f"sends an empty line every {live.HEARTBEAT:.0f} s. So {live.PATIENCE:.0f} s without a byte is a dead peer",
        f"**Sizes have ends**: {doors.MAX_BODY:,} bytes for a request at the two outer doors and twice as much between the services",
        f"{live.SILENCE:.0f} s of silence, {live.READING:.0f} s for the whole request",
        f"`body_too_large` (above {doors.MAX_BODY:,} bytes)",
        f"Customers use port {server.PORT}",
        f"The autoscaler looks every {s.scaling.every:.0f} seconds.",
        f"what one server does well ({s.scaling.target:.0f})",
        f"Who joins must leave {100 * s.batching.keep_free:.0f}% of the memory free",
        f"So it reads **only what fits into {1_000 * s.batching.step:.0f} ms**",
        f"Set it well above what a person needs: {s.limits.running} here",
    ]
    assert [t for t in texts if t not in FLAT] == [] and doors.MAX_WORK == 2 * doors.MAX_BODY
    assert (s.routing.unread, s.routing.longs, s.routing.long, s.routing.unread_jobs) == (4, 1, 4_000, 1)
    assert "at most four chats and one job that still wait for their first word, and of all these at most one with more than 4,000 new tokens" in FLAT


def test_the_numbers_of_the_trade_offs(golden):
    """The table that weighs one choice against the other: its numbers again from the golden files."""
    limits, batch, long, full = (golden(n) for n in ("limits", "running_batch", "long_prompts", "memory_full"))
    choosing, new, spares, dies, flood, one = (golden(n) for n in ("choosing", "new_server", "spares", "server_dies", "flood", "front_door"))
    limit = {r["limit"]: r for r in limits["limits"]}
    size = {s["most"]: s for s in batch["sizes"]}
    steps = {(r["rate"], r["reads"]): r for r in long["budget"]}
    rush = {r["rule"]: r for r in full["rows"] if r["rate"] == 1.2}
    talk = {r["rule"]: r["useful_pct"] for r in choosing["rows"] if (r["kind"], r["rate"]) == ("talk", 4.0)}
    reserve = {(r["spare"], r["death"]): r["broken_pct"] for r in spares["rows"]}
    jobs = {j["way"]: j for j in spares["jobs"]}
    dead = {(r["rate"], r["way"]): r for r in dies["rows"]}
    counted, reserved = limit["40,000 tokens a minute, counted afterwards"], limit["40,000 tokens a minute, reserved"]
    moved = [dead[rate, "go on elsewhere, read in steps of 100 ms"] for rate in (4.0, 6.0)]
    small = dead[6.0, "in steps of 100 ms, and the smaller model after 1 s"]
    fewer = 100 - 100 * jobs["batch jobs that give way"]["job_tokens_min"] / jobs["batch jobs, first come, first served"]["job_tokens_min"]
    everything = "what fits into 100 ms"
    rows = [
        f"0% useful for the others in example 2, {row(flood['rows'], shield='120 requests a minute')['useful_pct']}% in the flood",
        f"| tokens, reserved | {reserved['bot_useful_pct']:.0f}% useful for the others |",
        f"{counted['person_useful_pct']:.0f} to {counted['bot_useful_pct']:.0f}% useful for the others",
        f"more words a second: {size[4]['words_s']} at 4, {size[80]['words_s']} at 80 | the pace: {size[4]['step_ms']} ms a word at 4, {size[80]['step_ms']} at 80.",
        f"{steps[2.2, everything]['useful_pct']:.0f}% useful in a rush and not {steps[2.2, 'everything']['useful_pct']:.0f} | "
        f"with time to spare {steps[1.4, everything]['left_pct']}% get no word in time",
        f"{rush['put back, keep 10% free']['useful_pct']:.0f}% useful in a rush and not {rush['put back, keep 0% free']['useful_pct']:.0f}",
        f"| the score | {talk['score']:.0f}% and not {talk['shortest queue']:.0f} for conversations",
        f"| follow only the beginning | most of it, {talk['only the beginning, no bound']:.0f}% and not {talk['score']:.0f} | "
        f"a new server gets {row(new['rows'], rate=7.0, rule='only the beginning, no bound')['share_pct']}% of the requests",
        f"with a death {reserve[3, True]}% broken promises and not {reserve[2, True]} | ${24 * spares['dollars_an_hour']:.0f} a day |",
        f"{jobs['batch jobs that give way']['crowd_useful_pct']:.0f}% useful in a crowd and not {jobs['batch jobs, first come, first served']['crowd_useful_pct']:.0f} | {fewer:.0f}% fewer job tokens |",
        f"above {moved[0]['pause_p50_s']:.1f} s if there is room, and above {moved[1]['pause_p50_s']} s if not (the longest in a usual crowd: {moved[1]['pause_most_s']:.1f} s)",
        f"{small['until_back_useful_pct']:.0f}% useful and not {moved[1]['until_back_useful_pct']:.0f} while a server is missing",
    ]
    guesses = {g["taken"]: g["used_pct"] for g in limits["guesses"]}
    slow, quick = (r["first_ms"] for r in one["rows"][8:10])
    rows += [f"the second time the first word came after {quick} ms and not {slow}", f"Mia asks twice: {slow} ms, then {quick}."]
    rows += [f"At 40% it left {100 - guesses['the largest answer: 8,000 words']:.0f}% of the limit unused", "`Retry-After: 26`"]
    assert [r for r in rows if r not in FLAT] == [] and "26" in [r.get("retry_after") for r in one["rows"]]


def test_the_numbers_of_the_envelope(golden):
    """What stands there as arithmetic, computed again."""
    paper, spares, day = golden("capacity_on_paper"), golden("spares"), golden("day")
    chat = 1_000 * LARGE.per_read * 1_000 + 250 * LARGE.per_word * 1_000
    held = paper["averages"][1]["held_formula"]
    places = LARGE.memory / held
    pace = 1_000 * LARGE.fixed + places * chat / 250
    grows = spares["growth_a_minute"] / 60 * LARGE.start
    lines = [
        f"`1,000 x 0.2 + 250 x 1 = {chat:.0f} ms` of work",
        f"`0.8 / {chat / 1_000:.2f} = {800 / chat:.2f}` chats a second",
        f"with {held:,} tokens for each place, 60,000 hold {places:.1f} answers",
        f"`20 + {places:.1f} x {chat:.0f} / 250 = {pace:.0f} ms`, an answer {pace / 4:.0f} s, and `{places:.1f} / {pace / 4:.0f} = {places / (pace / 4):.1f}` chats",
        f"`15,000 x 0.2 = {15 * LARGE.per_read * 1_000:.0f} s` of reading",
        f"`{grows:.1f} / {spares['one_server']} = {grows / spares['one_server']:.1f}`, so two in reserve",
        "`40 x 8 / 2.5 = 128 s`, and at 50 Gbit 6.4 s",
        f"One step of 100 ms for 48 people** writes 480 words a second. The same server alone with one of them writes {1 / (LARGE.fixed + LARGE.per_word):.0f}.",
        f"alone it can be filled to {paper['enough'][0]['holds_to_pct']}% of {paper['paper']} chats a second",
    ]
    crowds = {4: "Four", 8: "eight", 3: "three", 2: "two"}
    seeds = [golden(n) for n in ("choosing", "server_dies", "signals")]
    lines += [f"{crowds[seeds[0]['seeds']]} for most numbers, {crowds[seeds[1]['seeds']]} where a server dies, {crowds[day['seeds_steps']]} for the table of single steps "
              f"of the day, {crowds[seeds[2]['seeds_following']]} for the autoscalers"]
    assert day["versions"][2]["smaller_pct"] < 0.1 and "fewer than one chat in a thousand" in FLAT
    assert [line for line in lines if line not in FLAT] == []


def said(stage, who, body):
    """Ask as ``make run`` does it, and move the clock until the whole answer is there: status and last event, or the error."""
    person = stage.person(json.loads(body), who.lower())
    stage.until(lambda: not person.is_alive(), 120)
    answer = person.result()
    return answer.status, answer.end or answer.error, answer.words


def test_the_tour_of_the_readme(stage):
    """Every line of the tour in order, against the system of ``make run`` whose clock the test moves."""
    one = stage(TINY)
    tour = section(". .run/env", "## Tests")
    tour = tour[tour.index('LONG="'):].replace("\\\"", '"').replace("$LONG", " ".join(map(str, range(1, 2_001))))
    seen, story = [], None
    for line in tour.splitlines():
        line, _, comment = (part.strip() for part in line.partition("   #"))
        if call := re.match(r"""ask \$(\w+) +['"](\{.*\})['"](.*)$""", line):
            who, body, rest = call.groups()
            if rest:
                story = one.person(json.loads(body), who.lower())
                continue
            status, end, _ = said(one, who, body)
            seen.append((status, end.get("cached_tokens"), end.get("error"), comment))
        elif call := re.match(r"(look|order) ([\w/]+)(?: ['\"](.*)['\"])?$", line.removeprefix("sleep 2; ")):
            what, path, body = call.groups()
            if line.startswith("sleep 2"):
                one.go(2)
            body = json.loads(body.replace("$BUSY", one.busy())) if body else None
            status, answer = one.admin("GET" if what == "look" else "POST", path, body, "viewer" if what == "look" else "operator")
            assert status == 200, (line, answer)
            seen.append((status, comment))
        elif line.startswith("wait"):
            one.until(lambda told=story: not told.is_alive(), 120)
            assert (story.result().error["words"], story.result().error["moves"]) == (300, 1) and '300 words, "moves": 1' in comment
    long, others = seen[:3], seen[3:]
    assert [(cached, comment.split(" cached")[0]) for _, cached, _, comment in long] == [(0, "0"), (2_000, "2,000"), (0, "0")]
    assert [(row[0], row[2]) for row in others if len(row) == 4] == [(200, None), (200, None), (413, "larger_than_limit")]
    assert others[-1][3] == "larger_than_limit" and [row[1] for row in others if len(row) == 2][2].startswith("and a new server")
    [names] = re.findall(r"metrics \| grep -E '\^\((.*)\)'", tour)
    metrics = one.ask("GET", "/metrics")[2]
    assert [name for name in names.split("|") if f"\n{name}" not in metrics] == []


def test_the_samples_of_the_api(stage):
    """The calls that the page shows get the answers that it shows. Names of requests, times and long texts differ."""
    one = stage(TINY)
    text = section("POST /v1/answers   {\"prompt\"", "(Long lines are broken")
    shown = [json.loads(line.removeprefix("data: ")) for line in text.splitlines() if line.startswith("data: ")]
    status, end, words = said(one, "MIA", '{"prompt": "tell me about the sea and write 2 words", "largest": 20}')
    assert status == 200 and [{"n": n, "word": w} for n, w in enumerate(words, 1)] == shown[:2] and end | {"id": ""} == shown[2] | {"id": ""}
    body = '{"beginning": "assistant", "prompt": "hello write 3 words", "stream": false}'
    said(one, "MIA", body)
    one.go(1)
    _, second, _ = said(one, "NOOR", body)
    whole = re.sub(r"\n +", " ", text)
    [piece] = re.findall(r"^200 +(\{.*?\"answer\": \"fiyo.*?\})", whole, re.MULTILINE)
    assert second | {"id": ""} == json.loads(piece) | {"id": ""}
    [usage] = re.findall(r"^200 +(\{\"customer\".*?\})$", text, re.MULTILINE)
    status, _, used = one.ask("GET", "/v1/usage", one.login("mia"))
    assert status == 200 and {**used, "tokens_left": 0} == {**json.loads(usage), "tokens_left": 0}
    story = one.person({"prompt": "a story write 400 words", "stream": False})
    one.go(1)
    kill = one.busy()
    assert one.admin("POST", "lab/kill", {"server": kill}, "viewer") == (403, json.loads(re.findall(r"^403 +(.*)$", text, re.MULTILINE)[0]))
    assert one.admin("POST", "lab/kill", {"server": kill}) == (200, {"killed": kill}) and '{"killed": "large-1-1"}' in text
    one.until(lambda: not story.is_alive(), 120)
    assert (story.result().error["words"], story.result().error["moves"]) == (400, 1) and '"words": 400, "moves": 1' in text
    [order] = one.admin("GET", "orders", role="viewer")[1]["orders"]
    assert set(order) == set(re.findall(r'"(\w+)":', re.findall(r'"orders": \[(.*?)\]', text)[0]))
