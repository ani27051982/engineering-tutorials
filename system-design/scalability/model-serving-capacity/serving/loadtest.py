"""``make load-test``: the simulated day, then a short run over real HTTP that checks correctness and never speed.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
import sys
import threading
import time
from collections import Counter
from collections.abc import Callable
from dataclasses import replace
from typing import Any

from serving.client import Answer, call, listen
from serving.demo import show
from serving.formulas import percentile
from serving.keys import Keys, make_login
from serving.live import BEGINNINGS
from serving.metrics import parse
from serving.prompts import Text, split
from serving.scenarios import LOAD_TEST, SCENARIOS
from serving.server import TINY, Service
from serving.settings import LARGE, Batching, Limits, Routing, Scaling

#: Quick steps and a small memory, so that a few customers fill it. Three servers; the one that dies is replaced.
REAL = replace(
    TINY,
    model=replace(LARGE, memory=1_500, fixed=0.002, per_read=0.00002, per_word=0.0001, machine=0.2, weights=0.4, warm_up=0.2),
    servers=3,
    small_servers=0,
    largest=200,
    batching=Batching(keep_free=0.0),
    limits=Limits(tokens=3_000, running=2),
    routing=Routing(age=0.2, patience=30.0),
    scaling=Scaling(target=100.0, spare=0, least=3, most=4, every=0.2),
)
CLIENTS = 8


def wait_for(state: Callable[[], bool], limit: float = 30.0) -> bool:
    """Wait for a state, never for a time. False if it has not come after ``limit`` real seconds."""
    end = time.monotonic() + limit
    while not state():
        if time.monotonic() > end:
            return False
        time.sleep(0.01)
    return True


def expected(customer: str, body: dict[str, Any], words: int) -> list[str]:
    """What the model says to this prompt if nobody disturbs it."""
    public = split(BEGINNINGS["assistant"]) if "beginning" in body else []
    text = Text(customer, [*public, *split(body["prompt"])], len(public))
    return [text.write() for _ in range(words)]


def real_run(each: int = 12, seed: int = 7) -> dict[str, Any]:
    """``CLIENTS`` customers ask at the same time and read their answers word by word. A server is killed while it
    writes. Some customers hang up, some ask for too much, and all send the same documents."""
    keys = Keys.from_env({})
    service = Service(REAL, keys)
    system, port, back = service.system, service.system.front.port, service.system.back.port
    begun = system.now()
    operator = make_login(keys.admin, "oscar", begun, 86_400, role="operator")
    seen: list[tuple[str, dict[str, Any], Answer]] = []
    firsts: list[float] = []
    hung_up: list[str] = []
    killed: list[tuple[str, int]] = []

    def kill() -> None:
        """Looks more often than a server can take steps, and by the same clock. So it cannot come too late, however
        slow the machine is: a server dies while it writes at least one of the long first answers."""
        for server in system.fleet.servers():
            long = [run.written for run in server.writing if run.goal == 120]
            if len(long) > 1 and min(long) > 4 or long and max(long) > 100:
                killed.append((server.name, len(system.router.entries[server.name].trips)))
                system.fleet.kill(server.name)
                return
        system.loop.after(0.001, kill)

    def customer(number: int) -> None:
        rng = random.Random(seed * 100 + number)
        name = f"customer-{number}"
        login = make_login(keys.login, name, begun, 86_400, kind="job" if number == 0 else "chat")
        for n in range(each):
            document = " ".join(f"line-{n % 3}-{k}" for k in range(rng.choice((40, 260))))
            body: dict[str, Any] = {"prompt": f"{document} write {rng.randint(30, 90)} words", "largest": 120}
            if rng.random() < 0.3:
                body["beginning"] = "assistant"
            if n == 0:
                body["prompt"] = f"{document} write 120 words"
            leaves = n % 6 == 4
            start, told = time.perf_counter(), []

            def heard(answer: Answer, leaves: bool = leaves, start: float = start, told: list[int] = told) -> bool:
                if not told:
                    told.append(1)
                    firsts.append(time.perf_counter() - start)
                return not (leaves and len(answer.words) == 5)

            answer = listen(port, login, body, heard, **{"X-Customer": "somebody", "X-Priority": "chat"})
            if leaves and len(answer.words) == 5:
                hung_up.append(name)
            else:  # also who would have left, and was refused
                seen.append((name, body, answer))

    threads = [threading.Thread(target=customer, args=(n,)) for n in range(CLIENTS)]
    with system.loop.lock:
        kill()
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    quiet = wait_for(lambda: system.gateway.inside == 0 and not any(s.memory.held for s in system.fleet.servers()))
    replaced = wait_for(lambda: len(system.fleet.here(REAL.model.name, "ready")) == REAL.servers)
    # One prompt that somebody else has sent many times, and one of one's own.
    stranger = make_login(keys.login, "stranger", begun, 86_400, kind="chat")
    document = {"prompt": " ".join(f"line-0-{k}" for k in range(260)) + " write 5 words", "largest": 10}
    foreign = [listen(port, stranger, document) for _ in range(2)]
    status, _, _ = call(back, "GET", "/admin/status", operator)
    metrics = parse(call(port, "GET", "/metrics")[2])
    lines = list(system.usage.store.lines)
    with system.loop.lock:
        running = [system.gateway.limiter.look(f"customer-{n}", system.loop.now)["running"] for n in range(CLIENTS)]
    peaks = [s.memory.peak for s in system.fleet.servers()]
    service.close()

    # After ten seconds in line a stream begins without a word, and then a refusal is its last event.
    busy = [a for _, _, a in seen if a.status == 200 and a.end is not None and a.end["finish"] == "busy"]
    good = [(name, body, a) for name, body, a in seen if a.status == 200 and a not in busy]
    refused = Counter(["busy"] * len(busy) + [a.error["error"] for _, _, a in seen if a.status != 200])
    whole = [a.end is not None and a.end["finish"] in ("stop", "length") and a.numbers == list(range(1, a.end["words"] + 1)) for _, _, a in good]
    right = [a.words == expected(name, body, len(a.words)) for name, body, a in good]
    minutes = 1 + (system.loop.now - begun) / 60
    used = Counter[str]()
    for line in lines:
        used[line.customer] += line.used
    return {
        "requests": metrics["answers_asked_total"],
        "clients": CLIENTS,
        "together": CLIENTS * each,
        "afterwards": len(foreign),
        "answered": len(good),
        "hung_up": len(hung_up),
        "refused": dict(sorted(refused.items())),
        "lost_with_the_server": sum(n for _, n in killed),
        "moved": metrics["moved_total"],
        "words": sum(len(a.words) for _, _, a in good),
        "cached": metrics["cached_tokens_total"],
        "first_p50_ms": round(1_000 * percentile(firsts, 0.5), 1),
        "checks": {
            "every answer is complete: each word once and in order": all(whole),
            "and it is the answer to this prompt, also after a server died": all(right) and metrics["moved_total"] > 0,
            "refusals have a documented reason": set(refused) <= {"token_limit", "running_limit", "busy"},
            "nobody used more than the limit, and nothing is reserved any more": max(used.values()) <= (REAL.limits.tokens or 0) * minutes
            and not any(running),
            "no memory went over its limit, and all of it was given back": quiet and max(peaks) <= REAL.model.memory,
            "the prompt of somebody else is never in the cache": foreign[0].end is not None
            and foreign[1].end is not None
            and foreign[0].end["cached_tokens"] == 0 < foreign[1].end["cached_tokens"],
            "one line in the usage log for each request": len(lines) == metrics["answers_asked_total"] == len({line.id for line in lines}),
            "the dead server was replaced": replaced and status == 200,
        },
    }


def print_real_run(d: dict[str, Any]) -> None:
    """The numbers of the real run and its checks."""
    print("Real HTTP run (gateway, router, model servers and operators on loopback ports, every answer a stream)\n")
    print(f"requests of {d['clients']} customers at the same time   {d['together']}, and {d['afterwards']} of a ninth one afterwards")
    print(f"answered, hung up, refused                 {d['answered']}, {d['hung_up']}, {d['refused'] or 'none'}")
    print(f"answers on the server that was killed      {d['lost_with_the_server']}, moved {d['moved']:.0f}")
    print(f"words read, prompt tokens from the cache   {d['words']:,}, {d['cached']:,.0f}")
    print(f"on this machine (not checked)              first word p50 {d['first_p50_ms']} ms")
    for claim, good in d["checks"].items():
        print(f"[{'ok' if good else 'FAIL'}] {claim}")


def main() -> int:
    """Both parts. Exit status 1 if a check fails."""
    well = show(LOAD_TEST, lambda name: SCENARIOS[name]())
    result = real_run()
    print_real_run(result)
    return 0 if well and all(result["checks"].values()) else 1


if __name__ == "__main__":
    sys.exit(main())
