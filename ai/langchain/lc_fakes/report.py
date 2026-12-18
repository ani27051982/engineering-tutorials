"""Printing helper shared by every lesson's demo.

Author: Animesh Kumar Dubey

Each lesson's ``demo.run_demo()`` returns plain JSON data (pinned by the regression goldens);
``main()`` prints it with :func:`print_report` (keys sorted, as in the goldens), so what you see is
exactly what is tested and identical on every run.
"""

from __future__ import annotations

import json
from typing import Any


def print_report(title: str, data: dict[str, Any]) -> None:
    print(f"== {title} ==")
    for key, value in data.items():
        rendered = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False, sort_keys=True)
        print(f"{key}: {rendered}")
