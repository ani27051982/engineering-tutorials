"""Integration: what ``make run`` and ``make load-test`` start, in real time.

Nothing here asserts a speed. States are waited for, with a generous limit.

Author: Animesh Kumar Dubey
"""

import os
import threading
from dataclasses import replace

import pytest

from metastable import live, loadtest, server
from metastable.keys import Keys, make_login
from metastable.loadtest import call
from tests.integration.conftest import wait_for

pytestmark = pytest.mark.integration


def test_the_real_run_passes_every_check(capsys):
    result = loadtest.real_run(pages=320)
    assert all(result["checks"].values()), result
    assert result["pages"] == 320 and result["limited"] > 0
    loadtest.print_real_run(result)
    printed = capsys.readouterr().out
    assert printed.count("[ok]") == len(result["checks"]) == 6 and "FAIL" not in printed


def test_the_real_run_without_a_budget_has_nothing_to_check_there():
    result = loadtest.real_run(pages=64, settings=loadtest.REAL.but(retry_budget=None))
    assert result["checks"]["retries stay inside the budget"]


def test_the_real_run_looks_at_every_price(monkeypatch):
    """The bug: a product that had not been changed was compared with "the old price, or nothing", and nothing is 0."""
    real = live.PriceLink.send

    def free(link, call, reply):
        def answered(answer):
            # The three products that the run changes were always checked well.
            right = answer.row is None or call.product in ("p-000", "p-001", "p-002")
            reply(answer if right else replace(answer, row=replace(answer.row, price_cents=0)))
        return real(link, call, answered)

    monkeypatch.setattr(live.PriceLink, "send", free)
    checks = loadtest.real_run(pages=320)["checks"]
    assert [claim for claim, good in checks.items() if not good] == ["nobody sees the page of somebody else, and every price is right"]


def test_the_load_test_fails_the_build_when_a_check_fails(monkeypatch, golden, capsys):
    result = {"pages": 1, "clients": 1, "statuses": {200: 1}, "limited": 0, "retries": 0, "queries": 1, "p50_ms": 1, "p99_ms": 1,
              "checks": {"one check": False}}
    monkeypatch.setattr(loadtest, "SCENARIOS", {name: (lambda name=name: golden(name)) for name in loadtest.LOAD_TEST})
    monkeypatch.setattr(loadtest, "real_run", lambda: result)
    assert loadtest.main() == 1 and "[FAIL] one check" in capsys.readouterr().out
    result["checks"]["one check"] = True
    assert loadtest.main() == 0


def test_the_env_file_is_private_even_if_it_was_not_before(tmp_path):
    (tmp_path / "env").write_text("old")
    (tmp_path / "env").chmod(0o644)
    service = server.start({"PORT": "0", "PEOPLE": "0"}, tmp_path)
    service.close()
    assert (tmp_path / "env").stat().st_mode & 0o777 == 0o600 and "OPERATOR=" in (tmp_path / "env").read_text()


def test_the_cache_is_full_before_anybody_is_served(monkeypatch):
    """The doors are open before the shop is ready. So it is made ready in one step under the lock that every request takes."""
    locked, real = [], live.People.fill_cache
    monkeypatch.setattr(live.People, "fill_cache", lambda people: (locked.append(people.loop.lock._is_owned()), real(people)))
    service = server.Service(server.SMALL, Keys.from_env({}), people=20.0)
    try:
        with service.shop.loop.lock:
            assert locked == [True] and service.shop.prices.cache.warm_share(service.shop.loop.now) > 0.5
        assert all(link.patience <= service.shop.plan.lease / 3 for link in service.shop.fleet._links.values())
    finally:
        service.close()


def test_a_round_of_the_guard_that_fails_is_not_its_last_one(caplog):
    service = server.Service(server.SMALL, Keys.from_env({}))
    try:
        guard, again, real = service.shop.guards[0], threading.Event(), service.shop.guards[0].round
        rounds = []

        def fails_once():
            rounds.append(1)
            if len(rounds) == 1:
                raise RuntimeError("a mistake in the judge")
            again.set()
            return real()

        guard.round = fails_once
        assert again.wait(30) and "a mistake in the judge" in caplog.text
    finally:
        service.close()


def test_the_service_serves_and_its_guard_looks_in_real_time(tmp_path):
    keys = {name: name * 5 for name in ("LOGIN_KEY", "ADMIN_KEY")}
    service = server.start({**keys, "PORT": "0", "PEOPLE": "3"}, tmp_path)
    try:
        path = tmp_path / "env"
        assert path.stat().st_mode & 0o777 == 0o600
        env = dict(line.split("=", 1) for line in path.read_text().splitlines())
        assert env["SERVER_PID"] == str(os.getpid()) and env["SHOP"].endswith(str(service.shop.front.port))
        status, _, page = call(service.shop.front.port, "GET", "/products/p-007", env["MIA"])
        assert status in (200, 503, 504) and (status != 200 or page["customer"] == "mia")
        wait_for(lambda: service.shop.guards[0].state != "quiet")
        assert call(service.shop.back.port, "GET", "/admin/status", env["VIEWER"])[2]["guard"] == "off"
        service.kill_guard()
        assert call(service.shop.front.port, "GET", "/health")[0] == 200
    finally:
        service.close()


def test_the_other_shop_has_every_fix(tmp_path):
    service = server.start({"SHOP": "full", "PORT": "0", "PEOPLE": "0"}, tmp_path)
    try:
        assert service.shop.settings == server.SMALL_FULL and service.shop.settings.late_fill
    finally:
        service.close()


def test_main_serves_until_a_signal_and_uses_the_port_of_the_lesson(monkeypatch, tmp_path, capsys):
    handlers, started, real = {}, [], server.start

    def start(env, directory):
        started.append((env.get("PORT"), directory.name))
        service = real({"PORT": "0", "PEOPLE": "0"}, tmp_path)
        handlers[server.signal.SIGTERM]()  # the signal comes as soon as everything runs
        return service

    monkeypatch.delenv("PORT", raising=False)
    monkeypatch.setattr(server.signal, "signal", lambda number, handler: handlers.__setitem__(number, handler))
    monkeypatch.setattr(server, "start", start)
    assert server.main() == 0
    assert started == [(None, ".run")] and server.PORT == 18159 and "customers: http://127.0.0.1:" in capsys.readouterr().out


def test_operators_and_customers_have_different_logins(tmp_path):
    keys = Keys.from_env({})
    service = server.Service(server.SMALL, keys)
    try:
        customer = make_login(keys.login, "mia", 0.0, group="member")
        operator = make_login(keys.admin, "oscar", 0.0, role="operator")
        assert call(service.shop.back.port, "GET", "/admin/status", customer)[0] == 401
        assert call(service.shop.front.port, "GET", "/products/p-007", operator)[0] == 401
    finally:
        service.close()
