"""Unit tests for tools/make_seed.py run in-process: writing the seeds and the --check report.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

make_seed = load_lesson(DATABASES_DIR / "tools" / "make_seed.py")
DIALECTS = ["postgresql", "mysql", "oracle", "sqlserver"]


def test_writing_reproduces_the_committed_seed_files(tmp_path, monkeypatch, capsys):
    out = tmp_path / "seed"
    monkeypatch.setattr(make_seed, "SEED_DIR", out)
    monkeypatch.setattr("sys.argv", ["make_seed.py"])
    assert make_seed.main() == 0
    printed = capsys.readouterr().out.splitlines()
    assert sorted(printed) == sorted(f"wrote {out / f'{d}.sql'}" for d in DIALECTS)
    for d in DIALECTS:
        assert (out / f"{d}.sql").read_text() == (DATABASES_DIR / "sql" / "seed" / f"{d}.sql").read_text()


def test_check_names_missing_and_stale_files(tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(make_seed, "SEED_DIR", tmp_path)
    monkeypatch.setattr("sys.argv", ["make_seed.py", "--check"])
    (tmp_path / "mysql.sql").write_text(make_seed.render("mysql"))
    (tmp_path / "oracle.sql").write_text("-- edited by hand\n")
    assert make_seed.main() == 1
    out = capsys.readouterr().out
    assert out.startswith("stale seed files (run `make seed`):")
    assert "oracle.sql" in out and "postgresql.sql" in out and "sqlserver.sql" in out
    assert "mysql.sql" not in out
