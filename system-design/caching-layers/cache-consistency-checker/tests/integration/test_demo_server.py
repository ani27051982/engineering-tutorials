"""Integration: what ``make run``, ``make run-all`` and ``make load-test`` start.

Author: Animesh Kumar Dubey
"""

import pytest

from cachecheck import demo, http_api, loadtest

pytestmark = pytest.mark.integration


def test_the_real_load_run_passes_every_check(capsys):
    result = loadtest.run_http_load(requests=400, clients=4, planted=10)
    assert all(result["checks"].values()), result
    assert result["healthy"]["decided"] > 0 and result["found"] == 10
    loadtest.print_http_run(result)
    printed = capsys.readouterr().out
    assert printed.count("[ok]") == len(result["checks"]) == 5 and "FAIL" not in printed


def test_main_serves_on_the_lessons_port(monkeypatch, capsys):
    ports, real = [], http_api.start_demo

    def start_and_stop(port):
        ports.append(port)
        service, server = real(0)
        service.stop()  # what Ctrl-C does to the process, so that main() returns
        server.shutdown()
        server.server_close()
        return service, server

    monkeypatch.setattr(http_api, "start_demo", start_and_stop)
    http_api.main()
    assert ports == [18153] and "serving on http://127.0.0.1:" in capsys.readouterr().out


def test_the_load_test_fails_the_build_when_a_check_fails(monkeypatch, capsys):
    result = {"requests": 1, "clients": 1, "requests_per_s": 1.0, "latency_ms": {"p50": 1, "p95": 1, "p99": 1},
              "statuses": {}, "healthy": {"decided": 1, "findings": 1}, "found": 0, "cache_reads": 0,
              "database_reads": 0, "checks": {"one check": False}}
    monkeypatch.setattr(loadtest, "load_simulation", dict)
    monkeypatch.setattr(loadtest, "print_simulation", lambda d: None)
    monkeypatch.setattr(loadtest, "run_http_load", lambda: result)
    assert loadtest.main() == 1 and "[FAIL] one check" in capsys.readouterr().out
    result["checks"]["one check"] = True
    assert loadtest.main() == 0


def test_the_demo_prints_all_examples_in_order(monkeypatch, capsys, golden):
    for name in ("core_check", "slow_vs_wrong", "cheap_checks", "planted_bugs", "finding_cause", "blind_checker"):
        monkeypatch.setattr(demo, name, lambda name=name: golden(name))
    demo.main()
    printed = capsys.readouterr().out
    titles = [line for line in printed.splitlines() if line[:2] in ("1.", "2.", "3.", "4.", "5.", "6.")]
    assert [title[:2] for title in titles] == ["1.", "2.", "3.", "4.", "5.", "6."]
    loadtest.print_simulation(golden("load_simulation"))
    assert "0 false alarms, 0 wrong entries missed" in capsys.readouterr().out
