"""The results as Markdown tables. The demo prints them, and the README can take them as they are.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from typing import Any

Data = dict[str, Any]
Tables = list[list[str]]


def _table(head: list[str], rows: Iterable[Iterable[Any]]) -> list[str]:
    lines = ["| " + " | ".join(head) + " |", "|" + "---|" * len(head)]
    return lines + ["| " + " | ".join(str(cell) for cell in row) + " |" for row in rows]


def _n(value: float | None, unit: str = "", none: str = "none") -> str:
    """A number for people: thousands apart, no ``.0``, and its unit."""
    if value is None:
        return none
    text = f"{value:,.0f}" if value == round(value) else f"{value:,}"
    return text + (unit if unit == "%" or not unit else f" {unit}")


def _pct(value: float | None) -> str:
    return _n(value, "%")


def _dollars(value: float | None) -> str:
    return "none" if value is None else f"${value:,.2f}"


def one_request(d: Data) -> Tables:
    """Example 1: every step of the server, then what the limit and the log say."""
    steps = [
        [f"{s['at_ms']:g} ms", f"{s['step_ms']:g} ms", s["read"] or "", ", ".join(s["wrote"]), f"{s['held']:,}", f"{s['used']:,}"] for s in d["steps"]
    ]
    log = d["log"]
    return [
        _table(["Since Mia asked", "The step took", "Read for Mia", "One word for", "Tokens in use", "In the memory, with kept blocks"], steps),
        _table(
            ["When", "Tokens that Mia may still ask for"],
            [
                [row["when"] + (f", with {d['brought_by_time']} that the time has brought" if row["when"] == "at the end" else ""), _n(row["tokens_left"])]
                for row in d["limit"]
            ],
        ),
        _table(
            ["Prompt", "Read", "Cached", "Written", "Taken at the door", "Used", "First word", "End"],
            [[log["prompt"], log["read"], log["cached"], log["written"], _n(log["taken"]), log["used"], f"{log['first']} s", f"{log['seconds']} s"]],
        ),
    ]


def front_door(d: Data) -> Tables:
    """Example 1: requests that should not get through, and prompts that others have sent before."""
    rows = []
    for r in d["rows"]:
        text = f"`{r['answer']}`"
        if "logged_as" in r:
            text += f"; in the log as {r['logged_as']}"
        if "cached" in r:
            text += f"; {_n(r['cached'])} tokens cached" + (f", first word after {r['first_ms']} ms" if "first_ms" in r else "")
        if "retry_after" in r:
            text += f"; retry after {r['retry_after']} s"
        rows.append([r["who"], r["what"], r["status"], text])
    return [_table(["Who", "Sends", "Status", "Answer"], rows)]


def limits(d: Data) -> Tables:
    """Example 2."""
    tokens = d["tokens"]
    return [
        _table(
            [
                "Limit for each customer",
                f"Bots ({tokens['bot']} tokens each): useful",
                "answered",
                "first word p95, of those who got one",
                f"Person ({_n(tokens['person'])}): useful",
                "answered",
                "first word p95, of those who got one",
                f"Reports ({_n(tokens['reports'])}): answered",
                "Tokens a minute for reports",
            ],
            [
                [
                    r["limit"],
                    _pct(r["bot_useful_pct"]),
                    _pct(r["bot_answered_pct"]),
                    _n(r["bot_first_p95_s"], "s"),
                    _pct(r["person_useful_pct"]),
                    _pct(r["person_answered_pct"]),
                    _n(r["person_first_p95_s"], "s"),
                    _pct(r["reports_answered_pct"]),
                    _n(r["reports_tokens_min"]),
                ]
                for r in d["limits"]
            ],
        ),
        _table(
            ["Taken for the answer at the door", "Of the limit used", "Running at a time, most", "Tokens used beyond the limit, most", "Refused"],
            [[r["taken"], _pct(r["used_pct"]), _n(r["running_most"]), _n(r["overdrawn"]), _pct(r["refused_pct"])] for r in d["guesses"]],
        ),
    ]


def running_batch(d: Data) -> Tables:
    """Example 3."""
    slow, busy = 1, 2
    ways = [
        [
            w["way"],
            _n(w["backlog"]["seconds"], "s"),
            w["backlog"]["words_s"],
            w["backlog"]["tokens_s"],
            *(cell for n in (slow, busy) for cell in (_pct(w["steady"][n]["useful_pct"]), _n(w["steady"][n]["first_p95_s"], "s"))),
        ]
        for w in d["ways"]
    ]
    rates = [d["ways"][0]["steady"][n]["rate"] for n in (slow, busy)]
    sizes = [
        [
            s["most"],
            _n(s["step_ms"], "ms"),
            _n(s["alone_step_ms"], "ms"),
            s["words_s"],
            s["alone_words_s"],
            f"{s['useful_words_s']} ({s['lowest']} to {s['highest']})",
            t["useful_words_s"],
            s["useful_words_s_120"],
            t["useful_words_s_120"],
        ]
        for s, t in zip(d["sizes"], d["sizes_step_100ms"])
    ]
    return [
        _table(
            [
                "The server takes",
                f"{d['requests']} requests at once: done after",
                "Words/s",
                "Tokens/s",
                *(x for r in rates for x in (f"{r} requests/s: useful", "first word p95")),
            ],
            ways,
        ),
        _table(
            [
                "Largest batch",
                "One step",
                "Formula, nobody reads",
                "Words/s",
                "Formula",
                "Useful words/s (lowest to highest seed)",
                "The same, a step reads what fits into 100 ms",
                "Useful if 120 ms a word are promised",
                "The same, a step reads what fits into 100 ms",
            ],
            sizes,
        ),
    ]


def long_prompts(d: Data) -> Tables:
    """Example 4."""
    one = [
        [
            _n(r["piece"], none="everything"),
            r["gaps"],
            _n(r["gap_formula_ms"], "ms"),
            _n(r["longest_gap_ms"], "ms"),
            f"{r['first_word_formula_s']} s",
            f"{r['first_word_s']} s",
        ]
        for r in d["one"]
    ]
    orders = {"first": "first come, first served", "shortest": "the shortest first", "shared": "half for the first, the rest for the shortest"}
    traffic = [
        [
            orders[r["order"]],
            _n(r["piece"], none="everything"),
            _pct(r["stood_still_pct"]),
            _n(r["first_p95_s"], "s"),
            _pct(r["useful_pct"]),
            _n(r["book_first_p50_s"], "s"),
        ]
        for r in d["traffic"]
    ]
    budget = [
        [r["rate"], r["reads"], _pct(r["useful_pct"]), _pct(r["useful_pct_120"]), _pct(r["left_pct"]), _pct(r["too_slow_pct"]), _n(r["gap_p95_ms"], "ms")] for r in d["budget"]
    ]
    return [
        _table(
            [
                "Tokens read in one step",
                "Steps",
                "Longest pause of the others: formula",
                "Measured",
                "First word of the long one: formula",
                "Measured",
            ],
            one,
        ),
        _table(
            [
                "Who reads",
                "Tokens in one step",
                "Chats that stood still for 0.5 s",
                "Chats: first word p95",
                "Chats: useful",
                "Documents: first word p50",
            ],
            traffic,
        ),
        _table(["Requests/s", "One step reads", "Useful", "Useful if 120 ms a word are promised", "Left without a word", "Words too slow", "Between two words p95"], budget),
    ]


def memory_full(d: Data) -> Tables:
    """Example 5."""
    names = list(dict.fromkeys(r["rule"] for r in d["rows"]))
    rows = {(r["rule"], r["rate"]): r for r in d["rows"]}
    middle, high = d["rates"][1:]
    return [
        _table(
            [
                "When the memory is full",
                *(f"Useful at {rate}/s" for rate in d["rates"]),
                f"Left without a word at {high}/s",
                f"Answered, but too slow between words at {high}/s",
                f"Memory in use at {middle}/s",
                f"Put back at {high}/s",
                f"Tokens read again for 100 words at {high}/s",
                f"Words/s at {high}/s",
            ],
            [
                [
                    name,
                    *(_pct(rows[name, rate]["useful_pct"]) for rate in d["rates"]),
                    _pct(rows[name, high]["left_pct"]),
                    _pct(rows[name, high]["too_slow_pct"]),
                    _pct(rows[name, middle]["held_pct"]),
                    _n(rows[name, high]["put_back"]),
                    _n(rows[name, high]["again_pct"]),
                    _n(rows[name, high]["words_s"]),
                ]
                for name in names
            ],
        )
    ]


def choosing(d: Data) -> Tables:
    """Example 6."""
    kinds = {"talk": "conversations", "single": "single questions"}
    return [
        _table(
            [
                "Requests",
                f"Rule (under each one: at most {d['unread']} unread prompts at a server, {d['longs']} of them long)",
                "Useful (lowest to highest seed)", 
                "First word p50",
                "p95",
                "p99",
                "Words/s",
                "Cached",
                "Busiest server / average",
            ],
            [
                [
                    f"{kinds[r['kind']]}, {_n(r['rate'])}/s",
                    r["rule"],
                    f"{_pct(r['useful_pct'])} ({r['lowest_pct']} to {r['highest_pct']})",
                    _n(r["first_p50_s"], "s"),
                    _n(r["first_p95_s"], "s"),
                    _n(r["first_p99_s"], "s"),
                    _n(round(r["words_s"])),
                    _pct(r["cached_pct"]),
                    r["most_loaded"],
                ]
                for r in d["rows"]
            ],
        )
    ]


def old_reports(d: Data) -> Tables:
    """Example 6: what a router does with yesterday's news."""
    rows = {(r["bound"], r["age_s"], r["count_own"]): r for r in d["rows"]}
    body = []
    for age, own in dict.fromkeys((r["age_s"], r["count_own"]) for r in d["rows"]):
        free, bound = rows[None, age, own], rows[4, age, own]
        body.append(
            [
                f"{_n(age)} s" if age else "always now",
                "" if not age else "yes" if own else "no",
                _pct(free["useful_pct"]),
                _n(free["first_p95_s"], "s"),
                _pct(bound["useful_pct"]),
                _n(bound["first_p95_s"], "s"),
            ]
        )
    return [
        _table([f"{_n(d['rate'])} conversations/s: reports are", "Counts what it has sent since", "No bound: useful", "first word p95", "Bound of 4: useful", "first word p95"], body)
    ]


def new_server(d: Data) -> Tables:
    """Example 6: a server that knows nobody's beginning."""
    return [
        _table(
            ["Requests/s", "Rule", "Share of the new server", "Useful (lowest to highest seed)", "First word p95"],
            [
                [
                    _n(r["rate"]),
                    r["rule"],
                    _pct(r["share_pct"]),
                    f"{_pct(r['useful_pct'])} ({r['lowest_pct']} to {r['highest_pct']})",
                    _n(r["first_p95_s"], "s"),
                ]
                for r in d["rows"]
            ],
        )
    ]


SIGNAL_NAMES = {
    "busy, 90%": "GPU busy, 90%",
    "rate, 1.4": "requests a second, 1.4",
    "queue, 2": "waiting for a first word, 2",
    "queue, 0.5": "waiting for a first word, 0.5",
    "memory, 80%": "memory in use, 80%",
    "memory, 37%": "memory in use, 37%",
    "first word, 1 s over 1 minute": "first word p95 of one minute, 1 s",
    "first word, 1 s over 5 minutes": "first word p95 of five minutes, 1 s",
    "inside, 18": "requests inside, 18",
}


def signals(d: Data) -> Tables:
    """Example 7."""
    hours = d["hours"]

    def fired(hour: Data, alarm: str) -> str:
        at, lead = hour["fires_s"][alarm], hour["lead_s"][alarm]
        if at is None:
            return "never"
        text = f"minute {at / 60:.0f}"
        return text if lead is None else f"{text}, {_n(lead)} s before" if lead >= 0 else f"{text}, {_n(-lead)} s **after**"

    first = [[SIGNAL_NAMES[s], *(fired(h, s) for h in hours)] for s in d["alarms"]]
    follow = {(r["hour"], r["alarm"]): r for r in d["following"]}
    names = list(dict.fromkeys(r["hour"] for r in d["following"]))
    second = [
        [
            SIGNAL_NAMES[s],
            *(cell for n in names for cell in (_pct(follow[n, s]["useful_pct"]), _n(follow[n, s]["server_hours"]), _n(follow[n, s]["ordered"]))),
        ]
        for s in d["alarms"]
    ]
    heads = [f"{h['hour']} (too late in minute {h['breaks_s'] / 60:.0f})" if h["breaks_s"] else h["hour"] for h in hours]
    return [
        _table(["Signal and limit, for one server", *heads], first),
        _table(["An autoscaler that wants for each server", *(x for n in names for x in (f"{n}: useful", "server hours", "ordered"))], second),
    ]


def spares(d: Data) -> Tables:
    """Example 8."""
    rows = {(r["spare"], r["death"]): r for r in d["rows"]}
    each = 24 * d["dollars_an_hour"]
    first = [
        [n, *(cell for death in (False, True) for cell in (_pct(rows[n, death]["broken_pct"]),)), f"${_n(n * each)}"]
        for n in sorted({r["spare"] for r in d["rows"]})
    ]
    jobs = [[r["way"], _pct(r["calm_useful_pct"]), _pct(r["crowd_useful_pct"]), _n(round(r["job_tokens_min"])), _n(r["put_back"])] for r in d["jobs"]]
    leaving = [[r["way"], _n(r["retired"]), _n(r["cut"]), _n(r["moved"]), _n(r["stood_still_s"], "s")] for r in d["leaving"]]
    return [
        _table(
            [
                "Servers in reserve",
                f"Promises broken (formula: {d['formula']})",
                f"One server dies as well (formula: {d['formula_with_a_death']})",
                "Cost of the reserve a day",
            ],
            first,
        ),
        _table(["Beside the chats run", "Chats useful before the crowd", "Chats useful in the crowd", "Tokens of jobs a minute", "Put back"], jobs),
        _table(["Servers that are not needed", "Retired", "Answers cut", "Answers that moved", "Longest pause of a moved one"], leaving),
    ]


def server_dies(d: Data) -> Tables:
    """Example 9."""
    return [
        _table(
            [
                "Chats/s",
                "The answers that broke off",
                "Answers",
                "Cut",
                "Pause p50",
                "Longest pause",
                "Longest pause of others",
                "First word p95, next minute",
                "Useful, next minute",
                "Useful until the new server is up (lowest to highest seed)",
                "From the smaller model",
            ],
            [
                [
                    _n(r["rate"]),
                    r["way"],
                    _n(r["held"]),
                    _n(r["cut"]),
                    _n(r["pause_p50_s"], "s"),
                    _n(r["pause_most_s"], "s"),
                    _n(r["others_pause_most_s"], "s"),
                    _n(r["minute_first_p95_s"], "s"),
                    _pct(r["minute_useful_pct"]),
                    f"{_pct(r['until_back_useful_pct'])} ({r['until_back_lowest_pct']} to {r['until_back_highest_pct']})",
                    _pct(r["smaller_pct"]),
                ]
                for r in d["rows"]
            ],
        )
    ]


def flood(d: Data) -> Tables:
    """Example 10."""
    return [
        _table(
            [
                "Protection",
                "Others: useful",
                "Others: first word p50, of those who got one",
                "p95",
                "Others: not answered",
                "Books answered",
                "Tokens a minute for the flood",
            ],
            [
                [
                    r["shield"],
                    _pct(r["useful_pct"]),
                    _n(r["first_p50_s"], "s"),
                    _n(r["first_p95_s"], "s"),
                    _pct(r["unanswered_pct"]),
                    _pct(r["flood_answered_pct"]),
                    _n(round(r["flood_tokens_min"])),
                ]
                for r in d["rows"]
            ],
        )
    ]


def capacity_on_paper(d: Data) -> Tables:
    """Example 11."""
    first = [
        [
            r["mix"],
            r["prompt"],
            r["answer"],
            f"{_n(r['step_ms_formula'])} / {r['step_ms']} ms",
            f"{_n(r['writers_formula'])} / {r['writers']}",
            r["batch"],
            _n(r["held_naive"]),
            f"{_n(r['held_formula'])} / {_n(r['held'])}",
            r["by_words"],
            r["by_memory"],
        ]
        for r in d["averages"]
    ]
    shares = list(d["enough"][0]["useful_pct"])
    second = [[r["servers"], *(f"{_pct(r['useful_pct'][s])} ({r['lowest_pct'][s]})" for s in shares), f"{r['holds_to_pct']}%"] for r in d["enough"]]
    third = [
        [
            f"{r['times']}x",
            _n(r["peak_s"]),
            _n(r["tokens_s"]),
            r["servers"],
            f"{r['spare']} ({r['losses']} broken, {r['spare'] - r['losses']} for growth)",
            _pct(r["spare_share_pct"]),
            f"${_n(r['dollars_month'])}",
            r["zones"],
        ]
        for r in d["plans"]
    ]
    return [
        _table(
            [
                "Lengths",
                "Prompt",
                "Answer",
                "Step: formula / measured",
                "Writing: formula / measured",
                "Writing and reading, measured",
                "Tokens for one place: from averages",
                "From the formula / measured",
                "Requests/s: by words",
                "By memory",
            ],
            first,
        ),
        _table(["Servers", *(f"at {s}% of the formula" for s in shares), "Holds up to"], second),
        _table(
            [
                "Load",
                "Chats/s at the peak",
                "Tokens/s",
                f"Servers, each filled to {d['target_pct']}% (measured with up to {d['target_servers']})",
                f"In reserve: 1% broken, and {d['beyond_pct']}% more chats than planned",
                "Reserve, share",
                "A month, if all run all the time",
                "Or in three equal zones, of which one may go",
            ],
            third,
        ),
    ]


def day(d: Data) -> Tables:
    """The simulated day."""

    def useful(row: Data, when: str = "") -> str:
        return f"{_pct(row[when + 'useful_pct'])} ({row[when + 'lowest_pct']} to {row[when + 'highest_pct']})"

    first = [
        [
            v["version"],
            useful(v),
            *(_n(v[f"first_p{p}_s"], "s") for p in (50, 95, 99)),
            " / ".join(_n(v[f"gap_p{p}_ms"]) for p in (50, 95, 99)) + " ms",
            useful(v, "after_the_death_"),
            useful(v, "in_the_flood_"),
        ]
        for v in d["versions"]
    ]
    second = [
        [
            v["version"],
            _n(v["words_s"]),
            _n(v["tokens_s"]),
            _pct(v["cached_pct"]),
            _n(v["server_hours"]),
            _n(v["small_hours"]),
            _dollars(v["dollars"]),
            useful(v),
            _dollars(v["dollars_a_million_useful_words"]),
        ]
        for v in d["versions"]
    ]
    third = [
        [v["version"], useful(v), useful(v, "in_the_flood_"), _n(v["server_hours"]), _dollars(v["dollars"]), _dollars(v["dollars_a_million_useful_words"])]
        for v in d["steps"]
    ]
    return [
        _table(
            [
                "System",
                "Chats: useful (lowest to highest seed)",
                "First word p50",
                "p95",
                "p99",
                "Between two words p50 / p95 / p99",
                "Useful in the hour after a server died",
                "Useful in the flood",
            ],
            first,
        ),
        _table(
            [
                "System",
                "Words/s",
                "Tokens/s",
                "Prompt tokens cached",
                "Server hours of large-1 (6 hours)",
                "And of small-1",
                "Cost (6 hours)",
                "Chats: useful",
                "Dollars for a million useful words",
            ],
            second,
        ),
        _table(
            [f"One change at a time ({d['seeds_steps']} seeds)", "Chats: useful", "In the flood", "Server hours (6 hours)", "Cost (6 hours)", "Dollars for a million useful words"],
            third,
        ),
    ]


TABLES: dict[str, Callable[[Data], Tables]] = {
    "one_request": one_request,
    "front_door": front_door,
    "limits": limits,
    "running_batch": running_batch,
    "long_prompts": long_prompts,
    "memory_full": memory_full,
    "choosing": choosing,
    "old_reports": old_reports,
    "new_server": new_server,
    "signals": signals,
    "spares": spares,
    "server_dies": server_dies,
    "flood": flood,
    "capacity_on_paper": capacity_on_paper,
    "day": day,
}
