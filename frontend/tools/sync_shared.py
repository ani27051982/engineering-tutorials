#!/usr/bin/env python3
"""Copy the shared lesson logic and regression suite into every project.

The pure logic (``frontend/shared/logic/*.ts``) and the regression suite
(``frontend/shared/tests/regression/*.ts``) are the same in every Angular,
React, Next.js and NestJS project. Each project keeps its own copy, because a
build tool (Angular CLI 12, Next.js 12) cannot reliably compile files from
outside its own folder, and a learner should be able to copy one version
folder out of the repo and have it work.

    python3 frontend/tools/sync_shared.py          write the copies
    python3 frontend/tools/sync_shared.py --check  fail if any copy is stale (CI)

Where the copies go:

    angular/v*  src/app/core/logic/      tests/regression/
    react/v*    src/logic/               tests/regression/
    nextjs/v*   src/logic/               tests/regression/
    nestjs/v*   src/logic/               tests/regression/

``__LOGIC__`` in the regression suite becomes the relative path from
``tests/regression`` to the project's logic folder.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

FRONTEND = Path(__file__).resolve().parent.parent
SHARED = FRONTEND / "shared"
LOGIC_DIRS = {
    "angular": "src/app/core/logic",
    "react": "src/logic",
    "nextjs": "src/logic",
    "nestjs": "src/logic",
}


def projects():
    for framework, logic_dir in LOGIC_DIRS.items():
        for project in sorted((FRONTEND / framework).glob("v*")):
            if (project / "package.json").exists():
                yield project, project / logic_dir


def planned():
    """Yield (target path, expected text) for every copy."""
    for project, logic_dir in projects():
        for src in sorted((SHARED / "logic").glob("*.ts")):
            yield logic_dir / src.name, src.read_text()
        reg_dir = project / "tests" / "regression"
        rel = Path(os.path.relpath(logic_dir, reg_dir)).as_posix()
        for src in sorted((SHARED / "tests" / "regression").glob("*.ts")):
            yield reg_dir / src.name, src.read_text().replace("__LOGIC__", rel)


def main() -> int:
    check = "--check" in sys.argv[1:]
    stale = []
    for target, text in planned():
        current = target.read_text() if target.exists() else None
        if current == text:
            continue
        if check:
            stale.append(target)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text)
            print(f"wrote {target.relative_to(FRONTEND.parent)}")
    if stale:
        for path in stale:
            print(f"stale: {path.relative_to(FRONTEND.parent)}")
        print("run: python3 frontend/tools/sync_shared.py")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
