"""Every lesson can be run on its own: ``python3 -m <module>`` prints a demo.

Each lesson's primary module ends with a ``main()`` and an
``if __name__ == "__main__":`` guard. These tests find those modules by
scanning the source tree, run each one exactly the way ``python3 -m`` does
(``runpy.run_module`` with ``run_name="__main__"``), and check that it finishes
and prints something. A count check fails as soon as a lesson folder is added
without a demo.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import runpy
from pathlib import Path

import pytest

pytestmark = pytest.mark.unit

LANGUAGE_DIR = Path(__file__).resolve().parent.parent.parent
CATEGORIES = ("creational", "structural", "behavioral", "microservices")
MAIN_GUARD = 'if __name__ == "__main__":'


def _lesson_dirs() -> list[Path]:
    """Every ``<category>/<pattern>/`` package folder (category index folders excluded)."""
    return sorted(
        path.parent
        for category in CATEGORIES
        for path in (LANGUAGE_DIR / category).glob("*/__init__.py")
    )


def _has_main_guard(path: Path) -> bool:
    return any(line.rstrip() == MAIN_GUARD for line in path.read_text(encoding="utf-8").splitlines())


def _demo_modules() -> list[str]:
    """Dotted names of the lesson modules with a main guard, e.g. ``creational.builder.http_request``."""
    modules = []
    for lesson in _lesson_dirs():
        for path in sorted(lesson.glob("*.py")):
            if _has_main_guard(path):
                modules.append(".".join(path.relative_to(LANGUAGE_DIR).with_suffix("").parts))
    return modules


DEMO_MODULES = _demo_modules()


# runpy warns that the module is already in sys.modules: the lesson package's
# __init__.py imported it first. `python3 -m` prints the same warning; it is
# harmless because each demo only uses names from its own module.
RUNPY_WARNING = "ignore:.*found in sys.modules after import of package:RuntimeWarning"


@pytest.mark.filterwarnings(RUNPY_WARNING)
@pytest.mark.parametrize("module", DEMO_MODULES)
def test_demo_runs_and_prints(module: str, capsys: pytest.CaptureFixture[str]) -> None:
    runpy.run_module(module, run_name="__main__")
    out = capsys.readouterr().out
    assert out.strip(), f"{module} printed nothing"
    assert out.startswith("== "), f"{module} should start with a '== <Pattern> ==' heading"


def test_every_lesson_folder_has_exactly_one_demo() -> None:
    lessons = _lesson_dirs()
    assert len(lessons) == 50
    assert len(DEMO_MODULES) == len(lessons)
    folders_with_demo = [module.rsplit(".", 1)[0] for module in DEMO_MODULES]
    for lesson in lessons:
        dotted = ".".join(lesson.relative_to(LANGUAGE_DIR).parts)
        assert folders_with_demo.count(dotted) == 1, f"{dotted} needs exactly one module with a main() demo"


@pytest.mark.filterwarnings(RUNPY_WARNING)
def test_importing_a_lesson_does_not_run_its_demo(capsys: pytest.CaptureFixture[str]) -> None:
    # Executing the module under its own name (what `import` does) must print
    # nothing: the guard keeps tests and other lessons that import it quiet.
    for module in DEMO_MODULES:
        runpy.run_module(module, run_name=module)
    assert capsys.readouterr().out == ""
