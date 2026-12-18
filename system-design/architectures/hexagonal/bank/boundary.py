"""The import-boundary checker: the dependency rule of hexagonal architecture, enforced.

"The core depends on nothing outside itself" is easy to say and easy to
break with one convenient ``import sqlite3`` in a use case. This module
parses every ``.py`` file of the core package with :mod:`ast` (it never
imports or runs them) and lists every import:

* ``import x`` and ``from x import y``, including relative imports
  (``from ..adapters import memory`` is resolved to ``bank.adapters``);
* dynamic imports: a call to ``__import__(...)`` or ``import_module(...)``.

An import is allowed only if it is the core package itself or a module on a
short **allowlist** of pure standard-library modules. An allowlist, not a
denylist: a new dependency has to be added here on purpose, in review.
``time`` and ``random`` are deliberately missing (the core gets time and ids
through ports, which is what makes it deterministic), and so are
``logging`` and ``threading`` (observability and concurrency live in the
adapters).

``tests/unit/test_import_boundary.py`` runs :func:`check_package` on
``bank/domain`` and fails on any violation; ``make run-all`` prints the report.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import ast
from dataclasses import dataclass, field
from pathlib import Path

CORE_PACKAGE = "bank.domain"

#: Pure standard-library modules the core may use. Everything else is a violation.
ALLOWED_STDLIB: frozenset[str] = frozenset({
    "__future__", "abc", "collections", "dataclasses", "decimal", "enum", "functools", "hashlib", "itertools",
    "json", "math", "re", "typing",
})

_DYNAMIC = {"__import__", "import_module"}


@dataclass(frozen=True)
class Violation:
    """One forbidden import: where it is and what it imports."""

    file: str
    line: int
    module: str
    reason: str


@dataclass
class BoundaryReport:
    """Result of one check: files read, every module imported, and the violations."""

    package: str
    files: list[str] = field(default_factory=list)
    imports: dict[str, list[str]] = field(default_factory=dict)
    violations: list[Violation] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        """True when nothing forbidden was imported."""
        return not self.violations

    def as_dict(self) -> dict:
        """JSON-friendly form (used by the golden file and ``make run-all``)."""
        return {"package": self.package, "files": self.files, "imports": self.imports,
                "violations": [v.__dict__ for v in self.violations]}


def _resolve(node: ast.ImportFrom, module_name: str, is_package: bool) -> str:
    if not node.level:
        return node.module or ""
    parts = module_name.split(".")
    base = parts if is_package else parts[:-1]
    base = base[: len(base) - (node.level - 1)] if node.level > 1 else base
    return ".".join([*base, node.module] if node.module else base)


def imports_in_source(source: str, module_name: str, is_package: bool = False) -> list[tuple[int, str]]:
    """Every module a piece of source imports, as ``(line, module)``; dynamic imports as ``<dynamic: ...>``."""
    found: list[tuple[int, str]] = []
    for node in ast.walk(ast.parse(source)):
        if isinstance(node, ast.Import):
            found.extend((node.lineno, alias.name) for alias in node.names)
        elif isinstance(node, ast.ImportFrom):
            found.append((node.lineno, _resolve(node, module_name, is_package)))
        elif isinstance(node, ast.Call):
            fn = node.func
            name = fn.id if isinstance(fn, ast.Name) else fn.attr if isinstance(fn, ast.Attribute) else None
            if name in _DYNAMIC:
                arg = node.args[0].value if node.args and isinstance(node.args[0], ast.Constant) else "?"
                found.append((node.lineno, f"<dynamic: {arg}>"))
    return sorted(found)


def is_allowed(module: str, package: str = CORE_PACKAGE, allowed: frozenset[str] = ALLOWED_STDLIB) -> bool:
    """The core package itself, or an allowlisted standard-library module (and its submodules)."""
    if module == package or module.startswith(package + "."):
        return True
    return not module.startswith("<") and module.split(".")[0] in allowed


def check_package(root: Path, package: str = CORE_PACKAGE,
                  allowed: frozenset[str] = ALLOWED_STDLIB) -> BoundaryReport:
    """Check every ``.py`` file of ``package`` found under ``root`` (the folder that holds ``bank/``)."""
    report = BoundaryReport(package)
    pkg_dir = Path(root, *package.split("."))
    for path in sorted(pkg_dir.rglob("*.py")):
        rel = path.relative_to(root)
        is_package = path.name == "__init__.py"
        parts = list(rel.with_suffix("").parts)
        module_name = ".".join(parts[:-1] if is_package else parts)
        report.files.append(rel.as_posix())
        for line, module in imports_in_source(path.read_text(), module_name, is_package):
            report.imports.setdefault(rel.as_posix(), [])
            if module not in report.imports[rel.as_posix()]:
                report.imports[rel.as_posix()].append(module)
            if not is_allowed(module, package, allowed):
                reason = ("dynamic import" if module.startswith("<")
                          else "adapter or infrastructure code" if module.startswith("bank.")
                          else "not on the standard-library allowlist")
                report.violations.append(Violation(rel.as_posix(), line, module, reason))
    return report


def main() -> int:
    """``python -m bank.boundary``: print the report for ``bank/domain``; exit 1 on a violation."""
    report = check_package(Path(__file__).resolve().parent.parent)
    for file in report.files:
        print(f"{file:<32}{', '.join(sorted(report.imports.get(file, []))) or '(no imports)'}")
    for v in report.violations:
        print(f"VIOLATION {v.file}:{v.line} imports {v.module} ({v.reason})")
    print(f"{len(report.files)} files, {len(report.violations)} violations")
    return 0 if report.ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
