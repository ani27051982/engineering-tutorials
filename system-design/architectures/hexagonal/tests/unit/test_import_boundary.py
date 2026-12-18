"""The dependency rule, enforced: the core imports no adapter and no infrastructure.

Author: Animesh Kumar Dubey
"""

import subprocess
import sys
from pathlib import Path

import pytest

from bank.boundary import ALLOWED_STDLIB, check_package, imports_in_source, is_allowed

pytestmark = pytest.mark.unit

ROOT = Path(__file__).resolve().parents[2]


def test_the_core_package_has_no_violations():
    report = check_package(ROOT)
    assert len(report.files) >= 5
    assert report.violations == [], "\n".join(f"{v.file}:{v.line} {v.module} ({v.reason})" for v in report.violations)


def test_every_core_module_is_checked():
    report = check_package(ROOT)
    on_disk = {p.relative_to(ROOT).as_posix() for p in (ROOT / "bank" / "domain").rglob("*.py")}
    assert set(report.files) == on_disk


def test_the_checker_finds_every_kind_of_forbidden_import(tmp_path):
    core = tmp_path / "bank" / "domain"
    core.mkdir(parents=True)
    (core / "__init__.py").write_text("from .ok import x\n")
    (core / "ok.py").write_text("import json\nfrom dataclasses import dataclass\nx = 1\n")
    (core / "bad.py").write_text(
        "import sqlite3\n"
        "import time as t\n"
        "from ..adapters.memory import memory_store\n"
        "from bank.adapters import http_api\n"
        "import importlib\n"
        "m = importlib.import_module('socket')\n"
        "r = __import__('random')\n"
        "def f():\n    import logging\n"
    )
    report = check_package(tmp_path)
    found = sorted((v.line, v.module, v.reason) for v in report.violations)
    assert found == [
        (1, "sqlite3", "not on the standard-library allowlist"),
        (2, "time", "not on the standard-library allowlist"),
        (3, "bank.adapters.memory", "adapter or infrastructure code"),
        (4, "bank.adapters", "adapter or infrastructure code"),
        (5, "importlib", "not on the standard-library allowlist"),
        (6, "<dynamic: socket>", "dynamic import"),
        (7, "<dynamic: random>", "dynamic import"),
        (9, "logging", "not on the standard-library allowlist"),
    ]
    assert not report.ok


def test_relative_imports_inside_the_core_are_allowed():
    assert imports_in_source("from .model import Account\nfrom . import errors\n", "bank.domain.service") == [
        (1, "bank.domain.model"), (2, "bank.domain")]
    assert is_allowed("bank.domain.model") and not is_allowed("bank.domainx")


def test_time_random_threading_and_logging_are_deliberately_not_allowed():
    assert not {"time", "random", "threading", "logging", "sqlite3", "socket", "os"} & ALLOWED_STDLIB


def test_importing_the_core_loads_no_adapter_and_no_io_module():
    code = ("import sys, bank.domain; "
            "bad = sorted(m for m in sys.modules if m.startswith('bank.') and not m.startswith('bank.domain') "
            "or m in ('sqlite3', 'socket', 'http.server', 'threading', 'logging')); print(bad)")
    out = subprocess.run([sys.executable, "-c", code], cwd=ROOT, capture_output=True, text=True, check=True)
    assert out.stdout.strip() == "[]"
