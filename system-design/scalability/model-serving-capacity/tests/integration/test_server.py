"""``make run`` and the second half of ``make load-test``: the same system in real time.

Only here time is real. So these tests ask what has come, and never how fast.

Author: Animesh Kumar Dubey
"""

import logging
import os
import signal
import socket
import stat
import threading
from collections import defaultdict

import pytest

from serving import live, loadtest, server
from serving.client import call, listen
from serving.keys import Keys
from tests.helpers import undisturbed
from tests.integration.conftest import wait_for

pytestmark = pytest.mark.integration


def read_env(path):
    return dict(line.split("=", 1) for line in path.read_text().splitlines())


@pytest.fixture
def running(tmp_path):
    """The server of ``make run`` on free ports, and its env file."""
    (tmp_path / "env").write_text("old")
    (tmp_path / "env").chmod(0o644)
    service = server.start({"PORT": "0"}, tmp_path)
    yield service, tmp_path / "env"
    service.close()


def test_the_env_file_has_everything_for_curl_and_is_private(running):
    service, path = running
    env = read_env(path)
    assert stat.S_IMODE(path.stat().st_mode) == 0o600 and env["SERVER_PID"] == str(os.getpid())
    assert env["API"].endswith(f":{service.system.front.port}") and env["ADMIN"].endswith(f":{service.system.back.port}/admin")
    port, back = service.system.front.port, service.system.back.port
    question = {"prompt": "what is the sea made of ? write 12 words"}
    for name in ("MIA", "NOOR", "NIGHT"):
        answer = listen(port, env[name], question)
        customer = {"MIA": "mia", "NOOR": "noor", "NIGHT": "night-jobs"}[name]
        assert answer.end["finish"] == "stop" and answer.words == undisturbed(question["prompt"], 12, customer)
    assert call(back, "GET", "/admin/status", env["VIEWER"])[0] == 200
    assert call(back, "POST", "/admin/lab/kill", env["VIEWER"], {"server": "large-1-1"})[0] == 403


def test_an_answer_survives_its_server_in_real_time(running):
    service, path = running
    port, login, system = service.system.front.port, read_env(path)["MIA"], service.system
    question = "tell me about the sea write 300 words"

    def heard(answer):
        if len(answer.words) == 20:
            with system.loop.lock:
                [busy] = [e.name for e in system.router.entries.values() if e.trips]
                system.fleet.kill(busy)
        return True

    answer = listen(port, login, {"prompt": question}, heard)
    assert answer.numbers == list(range(1, 301)) and answer.words == undisturbed(question, 300) and answer.end["moves"] == 1


def test_who_leaves_while_word_comes_after_word_is_noticed(running):
    """The thread is woken by every word. It must not wait for a pause to look whether anybody still listens."""
    service, path = running
    body = b'{"prompt": "tell me about the sea write 900 words"}'
    with socket.create_connection(("127.0.0.1", service.system.front.port), timeout=30) as connection:
        connection.sendall(b"POST /v1/answers HTTP/1.1\r\nAuthorization: Bearer %b\r\nContent-Length: %d\r\n\r\n%b" % (
            read_env(path)["MIA"].encode(), len(body), body))
        assert connection.recv(100)
        connection.shutdown(socket.SHUT_WR)  # no word that is sent now fails
        while connection.recv(65_536):
            pass
    [line] = service.system.usage.store.last(1)
    assert line["finish"] == "closed" and 0 < line["written"] < 900


def test_the_log_loses_lines_before_it_waits(tmp_path):
    """Whoever writes the lines has stopped: the first one is in its hands, two wait, and the others are lost."""
    gate, said = threading.Event(), []

    class Slow:
        def write(self, text):
            gate.wait(30)
            said.append(text)

        def flush(self):
            pass

    log = server.Log(Slow(), most=2)
    log.handle(logging.makeLogRecord({"msg": "line 0"}))
    wait_for(log.queue.empty)
    for n in range(1, 9):
        log.handle(logging.makeLogRecord({"msg": f"line {n}"}))
    assert not log.finish(0.01)
    gate.set()
    assert log.finish(30) and "".join(said).split("\n") == ["line 0", "line 1", "line 2", ""]


def test_the_server_runs_until_it_gets_a_signal(tmp_path, monkeypatch, capsys):
    monkeypatch.setenv("PORT", "0")
    monkeypatch.setattr(server, "__file__", str(tmp_path / "serving" / "server.py"))
    before = {number: signal.getsignal(number) for number in (signal.SIGINT, signal.SIGTERM)}
    path, status = tmp_path / ".run" / "env", []

    def visitor():
        try:
            wait_for(lambda: path.exists() and "OPERATOR=" in path.read_text())
            status.append(call(int(read_env(path)["API"].rpartition(":")[2]), "GET", "/health")[0])
        finally:
            os.kill(os.getpid(), signal.SIGTERM)

    thread = threading.Thread(target=visitor)
    # Until the server has its own handlers a signal would end the test run. The visitor comes after the env file, and
    # the env file after the handlers.
    thread.start()
    try:
        assert server.main() == 0
    finally:
        thread.join()
        for number, handler in before.items():
            signal.signal(number, handler)
    assert status == [200] and "Ctrl-C to stop" in capsys.readouterr().out


def test_logins_with_keys_of_ones_own_outlive_the_process(tmp_path):
    env = {"PORT": "0", "LOGIN_KEY": "l" * 32, "ADMIN_KEY": "a" * 32, "HOP_KEY": "h" * 32}
    first = server.start(env, tmp_path)
    login = read_env(tmp_path / "env")["MIA"]
    first.close()
    second = server.start(env, tmp_path)
    try:
        assert listen(second.system.front.port, login, {"prompt": "hello write 3 words"}).end["words"] == 3
    finally:
        second.close()
    assert Keys.from_env(env).hop == b"h" * 32


def test_the_service_that_everybody_starts_has_limits(running):
    service, path = running
    port, login = service.system.front.port, read_env(path)["MIA"]
    assert call(port, "GET", "/v1/usage", login)[2]["tokens_a_minute"] == 60_000 and service.system.gateway.limiter.limits.running == 20
    too_much = " ".join(["word"] * 5_500)
    assert listen(port, login, {"prompt": too_much}).error["error"] == "too_long"


def test_the_clock_stops_before_the_doors_close(tmp_path, monkeypatch):
    """The clock retires servers and closes their doors. Both at once closed one door twice, or none."""
    service = server.start({"PORT": "0"}, tmp_path)
    closed, real = [], live.Server.close

    def close(door):
        assert not service._clock._thread.is_alive()
        closed.append(door)
        if len(closed) == 1:  # and somebody else may close one at the same moment all the same
            service.system._server_closes("large-1-1")
        real(door)

    monkeypatch.setattr(live.Server, "close", close)
    service.close()
    assert len(closed) == len(set(closed)) == 6 and not service.system.ports


# -- make load-test ----------------------------------------------------------------------------------------------------
def test_the_real_run_is_correct(capsys):
    result = loadtest.real_run()
    assert all(result["checks"].values()), result
    assert result["requests"] == result["together"] + result["afterwards"] == loadtest.CLIENTS * 12 + 2
    assert result["answered"] + result["hung_up"] + sum(result["refused"].values()) == result["together"]
    assert result["lost_with_the_server"] > 0 < result["cached"]
    loadtest.print_real_run(result)
    out = capsys.readouterr().out
    assert out.count("[ok]") == len(result["checks"]) == 8 and "FAIL" not in out


def test_the_load_test_fails_if_a_check_does(monkeypatch, capsys):
    checks = {"every answer is complete": True}
    result = defaultdict(int, refused={}, checks=checks)
    monkeypatch.setattr(loadtest, "real_run", lambda: result)
    monkeypatch.setattr(loadtest, "show", lambda names, results: names == ("day",))
    assert loadtest.main() == 0
    checks["and it is the answer to this prompt"] = False
    assert loadtest.main() == 1 and "[FAIL] and it is the answer" in capsys.readouterr().out
    checks.popitem()
    monkeypatch.setattr(loadtest, "show", lambda names, results: False)
    assert loadtest.main() == 1


def test_waiting_for_a_state_ends_without_it():
    assert loadtest.wait_for(lambda: True, 0) and not loadtest.wait_for(lambda: False, 0.02)
