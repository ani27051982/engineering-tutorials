"""Document loaders: turn files into ``Document`` objects with useful metadata.

Author: Animesh Kumar Dubey

``langchain-community`` has hundreds of loaders (PDF, HTML, Notion...). They all implement
``BaseLoader.lazy_load()``, which yields documents one at a time so a large corpus never has to
fit in memory. Writing your own is a few lines and keeps the dependency list short, which is
what this lesson does for a folder of Markdown files.
"""

from __future__ import annotations

import re
from collections.abc import Iterator
from pathlib import Path

from langchain_core.document_loaders import BaseLoader
from langchain_core.documents import Document


_HTML_COMMENT = re.compile(r"<!--.*?-->\n?", re.DOTALL)


class MarkdownFolderLoader(BaseLoader):
    """One ``Document`` per ``*.md`` file, sorted by name so ingestion order is reproducible.

    Metadata is the contract every later step relies on: ``doc_id`` (stable, used in chunk ids
    and citations), ``source`` (what to show users) and ``title``.

    HTML comments (editor notes, authorship lines) are removed: they are not content, and
    anything left in ``page_content`` gets embedded, retrieved and shown to the model.
    """

    def __init__(self, folder: Path) -> None:
        self.folder = folder

    def lazy_load(self) -> Iterator[Document]:
        for path in sorted(self.folder.glob("*.md")):
            text = _HTML_COMMENT.sub("", path.read_text(encoding="utf-8"))
            title = next((line[2:].strip() for line in text.splitlines() if line.startswith("# ")), path.stem)
            yield Document(page_content=text, metadata={"doc_id": path.stem, "source": path.name, "title": title})
