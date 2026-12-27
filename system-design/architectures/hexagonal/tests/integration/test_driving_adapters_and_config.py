"""Two driving adapters, one core; adapters swapped by configuration, not by code.

Author: Animesh Kumar Dubey
"""

import io
import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

from bank.adapters.cli import run_batch
from bank.bootstrap import Config, build
from tests.integration.conftest import start

pytestmark = pytest.mark.integration

ROOT = Path(__file__).resolve().parents[2]
BATCH = (ROOT / "examples" / "batch.csv").read_text().splitlines()


def _http_equivalent(client):
    """The same lines as examples/batch.csv, sent over HTTP."""
    out = []
    for line in BATCH:
        f = line.split(",")
        if not line or line.startswith("#"):
            continue
        if f[0] == "open":
            out.append(client.call("POST", "/accounts", {"id": f[1], "owner": f[2], "currency": f[3],
                                                         "opening_balance": int(f[4])}))
        elif f[0] == "transfer":
            out.append(client.call("POST", "/transfers", {"from": f[1], "to": f[2], "amount": int(f[3]),
                                                          "currency": f[4]}, key=f[5]))
        elif f[0] == "payout":
            out.append(client.call("POST", "/payouts", {"account": f[1], "beneficiary": f[2], "amount": int(f[3]),
                                                        "currency": f[4]}, key=f[5]))
        elif f[0] == "balance":
            out.append(client.call("GET", f"/accounts/{f[1]}"))
    return out


def test_cli_batch_and_http_give_the_same_answers_and_balances():
    cfg = Config(payments="legacy", legacy_base_ms=0.0, legacy_tail_ms=0.0)
    cli_app = build(cfg)
    cli = run_batch(cli_app, BATCH)
    server = start(cfg)
    try:
        http = _http_equivalent(server.client())
    finally:
        server.stop()
    status_of = {"completed": (201, 200), "rejected": (402,), "ok": (200,), "error": (400, 404, 409, 422)}
    assert len(cli) == len(http)
    for c, (status, body, _, _) in zip(cli, http):
        assert status in status_of[c["result"]]
        if c["result"] == "error":
            assert body["error"] == c["error"]
        else:
            strip = {k: v for k, v in body.items() if k not in ("id", "external_ref", "version")}
            assert strip == {k: v for k, v in c["body"].items() if k not in ("id", "external_ref", "version")}
    assert cli[-2]["body"]["balance"] == http[-2][1]["balance"] == 40_000 - 2_500 - 1_234


def test_cli_rerun_on_sqlite_replays_every_line(tmp_path):
    env = {**os.environ, "BANK_STORE": "sqlite", "BANK_SHARDS": "2", "BANK_SQLITE_DIR": str(tmp_path),
           "PYTHONPATH": str(ROOT)}
    runs = [subprocess.run([sys.executable, "-m", "bank.adapters.cli", "examples/batch.csv"], cwd=ROOT, env=env,
                           capture_output=True, text=True, timeout=60) for _ in range(2)]
    assert [r.returncode for r in runs] == [0, 0]
    first, second = ([json.loads(x) for x in r.stdout.splitlines()] for r in runs)
    assert first[-1]["summary"]["adapters"]["repository"] == "sharded-sqlite"
    moved = [r for r in second if r.get("command") in ("transfer", "payout") and r["result"] != "error"]
    assert moved and all(r["replayed"] for r in moved)
    assert [r["body"]["balance"] for r in first if r.get("command") == "balance"] == \
           [r["body"]["balance"] for r in second if r.get("command") == "balance"]


def test_cli_exits_1_on_a_malformed_line(tmp_path):
    bad = tmp_path / "bad.csv"
    bad.write_text("open,x,X,USD,10\ntransfer,x,y\n")
    r = subprocess.run([sys.executable, "-m", "bank.adapters.cli", str(bad)], cwd=ROOT, capture_output=True,
                       text=True, timeout=60, env={**os.environ, "PYTHONPATH": str(ROOT)})
    assert r.returncode == 1 and '"invalid_command"' in r.stdout


@pytest.mark.parametrize("env, adapters", [
    ({}, {"repository": "memory", "payments": "legacy-acl", "notifier": "memory"}),
    ({"BANK_STORE": "sqlite", "BANK_SHARDS": "3", "BANK_PAYMENTS": "fake", "BANK_NOTIFIER": "jsonl"},
     {"repository": "sharded-sqlite", "payments": "fake", "notifier": "jsonl"}),
])
def test_adapters_are_chosen_by_environment(tmp_path, env, adapters):
    env = {**env, "BANK_JSONL_PATH": str(tmp_path / "n.jsonl")}
    app = build(Config.from_env(env))
    try:
        assert app.adapters == adapters
    finally:
        app.close()


def test_a_variable_wins_against_the_defaults_of_make_run():
    """Bug: make run and the CLI passed their 2 ms switch latency as an override, so the variable did nothing."""
    defaults = {"legacy_base_ms": 2.0, "legacy_tail_ms": 1.0}
    config = Config.from_env({"BANK_LEGACY_BASE_MS": "500"}, defaults=defaults)
    assert (config.legacy_base_ms, config.legacy_tail_ms) == (500.0, 1.0)


def test_unknown_adapter_names_are_refused():
    with pytest.raises(ValueError):
        Config.from_env({"BANK_STORE": "postgres"})


def test_cli_writes_one_json_line_per_input_line():
    out = io.StringIO()
    app = build(Config(payments="fake"))
    run_batch(app, BATCH, out, batch_id="b")
    lines = out.getvalue().splitlines()
    assert len(lines) == sum(1 for x in BATCH if x and not x.startswith("#"))
