"""Every lesson can be run on its own: ``python3 -m <dotted.module>`` prints a short demo.

Each lesson's primary module ends with a ``main()`` and an
``if __name__ == "__main__":`` guard. This test finds those modules by scanning
the source tree (no hand-kept list), runs each one exactly as ``python3 -m``
would (``runpy.run_module(..., run_name="__main__")``) and checks that it
finishes and prints something. It also checks that every lesson folder has
exactly one such module, so a new lesson without a demo fails here.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import runpy
from pathlib import Path

import pytest

pytestmark = pytest.mark.unit

#: The language folder (``dsa/python``); module names are dotted paths relative to it.
LANG_DIR = Path(__file__).resolve().parents[2]
#: The exact guard line a runnable lesson module ends with.
MAIN_GUARD = 'if __name__ == "__main__":'


def _lesson_folders() -> list[Path]:
    """Return every lesson folder: ``datastructures/<topic>`` and ``algorithms/<category>/<algorithm>``.

    Category index folders are not lessons, and ``algorithms/graphutil`` is support code.
    """
    topics = [p.parent for p in (LANG_DIR / "datastructures").glob("*/__init__.py")]
    algorithms = [
        p.parent
        for p in (LANG_DIR / "algorithms").glob("*/*/__init__.py")
        if p.parent.parent.name != "graphutil"
    ]
    return sorted(topics + algorithms)


def _runnable_modules() -> list[Path]:
    """Return every non-package module under the two lesson trees that has the ``__main__`` guard."""
    found = []
    for root in ("datastructures", "algorithms"):
        for path in (LANG_DIR / root).rglob("*.py"):
            if path.name != "__init__.py" and MAIN_GUARD in path.read_text(encoding="utf-8"):
                found.append(path)
    return sorted(found)


def _dotted(path: Path) -> str:
    """``datastructures/array/dynamic_array.py`` -> ``datastructures.array.dynamic_array``."""
    return ".".join(path.relative_to(LANG_DIR).with_suffix("").parts)


RUNNABLE = [_dotted(p) for p in _runnable_modules()]


# runpy warns that the package __init__ already imported the module it is about to run
# as __main__ (every lesson package re-exports its classes). That is expected here and
# harmless: the demo only uses the fresh __main__ copy.
@pytest.mark.filterwarnings("ignore:.*found in sys.modules after import of package:RuntimeWarning")
@pytest.mark.parametrize("module", RUNNABLE)
def test_lesson_main_runs_and_prints(module: str, capsys: pytest.CaptureFixture[str]) -> None:
    runpy.run_module(module, run_name="__main__")
    out = capsys.readouterr().out
    assert out.strip(), f"{module} printed nothing"
    # Every demo opens with a "== Title ==" heading line.
    assert out.startswith("== "), f"{module} should start with a '== Title ==' heading"


def test_every_lesson_folder_has_exactly_one_runnable_module() -> None:
    folders = _lesson_folders()
    by_folder: dict[Path, list[str]] = {}
    for path in _runnable_modules():
        by_folder.setdefault(path.parent, []).append(path.name)
    missing = [str(f.relative_to(LANG_DIR)) for f in folders if f not in by_folder]
    extra = {str(f.relative_to(LANG_DIR)): names for f, names in by_folder.items() if len(names) != 1}
    stray = [str(f.relative_to(LANG_DIR)) for f in by_folder if f not in folders]
    assert not missing, f"lesson folders without a main(): {missing}"
    assert not extra, f"lesson folders with more than one main(): {extra}"
    assert not stray, f"main() outside a lesson folder: {stray}"
    assert len(RUNNABLE) == len(folders)
    # 15 data-structure topics + 74 algorithms when this test was written: guards against
    # a scan that silently finds nothing (new lessons only raise the count).
    assert len(folders) >= 89
