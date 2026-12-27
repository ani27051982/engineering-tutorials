"""Tests for tools/generate_fixtures.py, the single source of the shared regression fixtures.

The fixtures under dsa/fixtures/regression and designpatterns/fixtures/regression are read
by the regression suites of every language, so these tests pin three things:

* the generator reproduces every committed fixture exactly (same files, same content),
* ``main()`` writes them in the committed byte format, and
* the safety checks that stop a reference module from silently rewriting an existing
  fixture still fire.

Run from tools/: ``python -m pytest`` (CI: ``make coverage``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import importlib
import json
import sys
import types
from pathlib import Path

import pytest

import generate_fixtures as gen

REPO = Path(__file__).resolve().parents[2]
DSA_FIXTURES = REPO / "dsa" / "fixtures" / "regression"
DP_FIXTURES = REPO / "designpatterns" / "fixtures" / "regression"


@pytest.fixture(scope="module")
def dsa_files() -> dict:
    return gen.build_dsa()


@pytest.fixture(scope="module")
def dp_files() -> dict:
    return gen.build_designpatterns()


def committed(directory: Path) -> dict[str, dict]:
    return {
        path.relative_to(directory).as_posix(): json.loads(path.read_text())
        for path in sorted(directory.rglob("*.json"))
    }


# --------------------------------------------------------------------------
# The generator reproduces the committed fixtures
# --------------------------------------------------------------------------
def test_build_dsa_reproduces_every_committed_dsa_fixture(dsa_files):
    on_disk = committed(DSA_FIXTURES)
    assert sorted(dsa_files) == sorted(on_disk)
    for name, payload in dsa_files.items():
        assert payload == on_disk[name], name


def test_build_dsa_drops_the_combined_graph_file_once_it_is_split(dsa_files):
    assert "algorithms/graph.json" not in dsa_files
    for split in ("graphtraversal", "shortestpath", "graphordering"):
        assert f"algorithms/{split}.json" in dsa_files


def test_build_designpatterns_reproduces_every_committed_pattern_fixture(dp_files):
    on_disk = {name.removesuffix(".json"): payload for name, payload in committed(DP_FIXTURES).items()}
    assert sorted(dp_files) == sorted(on_disk)
    for name, payload in dp_files.items():
        assert payload == on_disk[name], name


def test_main_writes_the_committed_bytes(tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(gen, "ROOT", tmp_path)
    monkeypatch.setattr(gen, "DSA_DIR", tmp_path / "dsa")
    monkeypatch.setattr(gen, "DP_DIR", tmp_path / "dp")
    gen.main()
    written_dsa = sorted(p.relative_to(tmp_path / "dsa").as_posix() for p in (tmp_path / "dsa").rglob("*.json"))
    assert written_dsa == sorted(p.relative_to(DSA_FIXTURES).as_posix() for p in DSA_FIXTURES.rglob("*.json"))
    for rel in written_dsa:
        assert (tmp_path / "dsa" / rel).read_bytes() == (DSA_FIXTURES / rel).read_bytes(), rel
    written_dp = sorted(p.name for p in (tmp_path / "dp").glob("*.json"))
    assert written_dp == sorted(p.name for p in DP_FIXTURES.glob("*.json"))
    for name in written_dp:
        assert (tmp_path / "dp" / name).read_bytes() == (DP_FIXTURES / name).read_bytes(), name
    out = capsys.readouterr().out.splitlines()
    assert len(out) == len(written_dsa) + len(written_dp)
    assert all(line.startswith("wrote ") for line in out)
    assert "wrote dsa/datastructures/stack.json" in out


def test_write_creates_folders_and_ends_the_file_with_a_newline(tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(gen, "ROOT", tmp_path)
    gen.write(tmp_path / "a" / "b", "sample", {"cases": [1, None, "error"]})
    text = (tmp_path / "a" / "b" / "sample.json").read_text()
    assert text == '{\n  "cases": [\n    1,\n    null,\n    "error"\n  ]\n}\n'
    assert capsys.readouterr().out == "wrote a/b/sample.json\n"


# --------------------------------------------------------------------------
# Reference implementations: the encoding rules every fixture relies on
# --------------------------------------------------------------------------
def test_run_script_records_null_for_mutators_and_error_for_failures():
    ops = [["push", 1], ["push", 2], ["pop"], ["peek"], ["pop"], ["pop"], ["is_empty"]]
    out = gen.run_script(gen.RefStack, ops)
    assert out[:2] == [None, None]
    assert out[2:5] == [2, 1, 1]
    assert out[5] == gen.ERROR
    assert out[6] is True


def test_dynamic_array_doubles_capacity_and_rejects_bad_indexes():
    ops = [["push", n] for n in range(5)] + [["capacity"], ["get", 4], ["get", 5], ["set", -1, 0], ["remove", 9]]
    out = gen.run_script(gen.RefDynamicArray, ops)
    assert out[5] == 8
    assert out[6] == 4
    assert out[7:] == [gen.ERROR, gen.ERROR, gen.ERROR]


def test_queue_is_first_in_first_out_and_fails_when_empty():
    out = gen.run_script(gen.RefQueue, [["enqueue", "a"], ["enqueue", "b"], ["dequeue"], ["dequeue"], ["dequeue"]])
    assert out == [None, None, "a", "b", gen.ERROR]


def test_search_helpers_on_duplicates_and_missing_targets():
    a = [1, 3, 3, 3, 7]
    assert a[gen.binary_search(a, 3)] == 3
    assert gen.binary_search(a, 4) == -1
    assert gen.lower_bound(a, 3) == 1
    assert gen.lower_bound(a, 8) == len(a)


def test_graph_helpers_on_a_small_directed_graph():
    adj = gen.adjacency(4, [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1]], True)
    assert gen.bfs(adj, 0) == [0, 1, 2, 3]
    assert gen.dfs(adj, 0)[0] == 0 and sorted(gen.dfs(adj, 0)) == [0, 1, 2, 3]
    assert gen.dijkstra(adj, 0) == [0, 3, 1, 4]
    assert gen.kahn(4, [[0, 1], [0, 2], [2, 1], [1, 3]]) == [0, 2, 1, 3]


def test_dynamic_programming_helpers():
    assert [gen.fib(n) for n in range(8)] == [0, 1, 1, 2, 3, 5, 8, 13]
    assert gen.coin_change([1, 5, 10], 18) == 5
    assert gen.coin_change([2], 3) == -1
    assert gen.lcs("ABCBDAB", "BDCABA") == 4
    assert gen.knapsack([1, 3, 4], [15, 20, 30], 4) == 35


def test_two_pointer_helpers():
    assert gen.is_palindrome("A man, a plan, a canal: Panama")
    assert not gen.is_palindrome("ab")
    assert gen.max_area([1, 8, 6, 2, 5, 4, 8, 3, 7]) == 49


# --------------------------------------------------------------------------
# Safety checks on the reference extension modules
# --------------------------------------------------------------------------
def _fake_module(monkeypatch, name: str, extend) -> None:
    module = types.ModuleType(f"reference.{name}")
    module.extend = extend
    monkeypatch.setitem(sys.modules, f"reference.{name}", module)


def test_a_dsa_module_that_rewrites_an_existing_field_is_refused(monkeypatch):
    def extend(files):
        files["datastructures/stack.json"]["cases"] = []

    _fake_module(monkeypatch, "datastructures", extend)
    with pytest.raises(SystemExit, match=r"reference.datastructures changed existing field 'cases'"):
        gen.build_dsa()


def test_a_missing_dsa_extension_module_is_skipped(monkeypatch, dsa_files):
    real_import = importlib.import_module

    def import_module(name, *args, **kwargs):
        if name == "reference.algorithms_more":
            raise ModuleNotFoundError(f"No module named {name!r}", name=name)
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(importlib, "import_module", import_module)
    files = gen.build_dsa()
    # Fewer files, and every file that is still built is unchanged apart from keys the
    # missing module would have added.
    assert set(files) < set(dsa_files)
    for name, payload in files.items():
        for field, value in payload.items():
            assert dsa_files[name][field] == value, (name, field)


def test_a_dsa_module_whose_own_import_fails_is_not_hidden(monkeypatch):
    real_import = importlib.import_module

    def import_module(name, *args, **kwargs):
        if name == "reference.algorithms_core":
            raise ModuleNotFoundError("No module named 'numpy'", name="numpy")
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(importlib, "import_module", import_module)
    with pytest.raises(ModuleNotFoundError, match="numpy"):
        gen.build_dsa()


def test_a_pattern_module_that_replaces_an_existing_fixture_is_refused(monkeypatch):
    def extend(files):
        files["strategy"] = {"cases": []}

    _fake_module(monkeypatch, "designpatterns_gof1", extend)
    with pytest.raises(SystemExit, match=r"reference.designpatterns_gof1 changed existing fixture 'strategy'"):
        gen.build_designpatterns()


def test_the_expression_parser_limits_tokens_and_nesting():
    parse = importlib.import_module("reference.designpatterns_gof3").parse
    parse("(" * 100 + "1" + ")" * 100)
    parse("1" + "+1" * 499)  # 999 tokens
    for source in ("(" * 101 + "1" + ")" * 101, "-" * 50 + "(" * 51 + "1" + ")" * 51, "1" + "+1" * 500):
        with pytest.raises(ValueError, match="nested deeper than 100|more than 1000 tokens"):
            parse(source)
