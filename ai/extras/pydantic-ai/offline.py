"""Import this before ``pydantic_ai`` to keep every run offline and quiet.

Author: Animesh Kumar Dubey

pydantic-ai 2.x prints a start-up banner and, from the second run on, checks
``https://info.pydantic.dev/versions.json`` for updates in a background thread.
Neither belongs in a test suite or a deterministic demo, so this module opts out
through the library's own environment switches (``setdefault`` keeps any value the
caller already chose). Every lesson imports it first.
"""

import os

os.environ.setdefault("PYDANTIC_AI_NO_VERSION_CHECK", "1")
os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")
