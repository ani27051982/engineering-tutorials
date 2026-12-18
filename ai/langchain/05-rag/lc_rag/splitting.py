"""Text splitters: recursive by characters, token-aware, Markdown-section aware, and stable chunk ids.

Author: Animesh Kumar Dubey

Chunking decides what retrieval can find. Too large and a chunk mixes topics (its embedding is
an average of them); too small and it loses the context that makes it answerable. Measure
chunk size in the unit your limits are in: tokens for prompts and embedding models, not
characters.
"""

from __future__ import annotations

from collections.abc import Sequence

from langchain_core.documents import Document
from langchain_text_splitters import (
    MarkdownHeaderTextSplitter,
    RecursiveCharacterTextSplitter,
    Tokenizer,
    split_text_on_tokens,
)

from lc_fakes import count_tokens, tokenize


def recursive_char_split(docs: Sequence[Document], chunk_size: int = 160, overlap: int = 30) -> list[Document]:
    """Split on paragraphs, then lines, then words, until each piece fits ``chunk_size`` characters.

    ``add_start_index`` records where each chunk starts in the original text, which lets you
    highlight the passage in the source document.
    """
    splitter = RecursiveCharacterTextSplitter(chunk_size=chunk_size, chunk_overlap=overlap, add_start_index=True)
    return splitter.split_documents(list(docs))


def token_aware_split(docs: Sequence[Document], max_tokens: int = 40, overlap: int = 8) -> list[Document]:
    """The same recursive algorithm, but chunk length is measured in tokens.

    With a real tokenizer this is ``RecursiveCharacterTextSplitter.from_tiktoken_encoder(...)``
    or ``from_huggingface_tokenizer(...)``; both just pass a token-counting ``length_function``.
    """
    splitter = RecursiveCharacterTextSplitter(chunk_size=max_tokens, chunk_overlap=overlap, length_function=count_tokens)
    return splitter.split_documents(list(docs))


def hard_token_windows(text: str, tokens_per_chunk: int = 12, overlap: int = 3) -> list[str]:
    """Fixed token windows (``split_text_on_tokens``): exact sizes, but cuts mid-sentence."""
    vocabulary: dict[str, int] = {}
    reverse: list[str] = []

    def encode(value: str) -> list[int]:
        ids = []
        for token in tokenize(value):
            if token not in vocabulary:
                vocabulary[token] = len(reverse)
                reverse.append(token)
            ids.append(vocabulary[token])
        return ids

    def decode(ids: list[int]) -> str:
        return " ".join(reverse[i] for i in ids)

    tokenizer = Tokenizer(chunk_overlap=overlap, tokens_per_chunk=tokens_per_chunk, decode=decode, encode=encode)
    return split_text_on_tokens(text=text, tokenizer=tokenizer)


def markdown_sections(docs: Sequence[Document]) -> list[Document]:
    """One chunk per ``##`` section, headings kept as metadata, with stable chunk ids.

    Structure-aware splitting beats blind windows for documents that have structure. The
    heading text is put back in front of the body so the chunk is self-describing (a chunk that
    says "within 5 business days" is useless if nothing in it says "refund").
    """
    splitter = MarkdownHeaderTextSplitter(headers_to_split_on=[("#", "title"), ("##", "section")], strip_headers=True)
    chunks: list[Document] = []
    for doc in docs:
        for index, part in enumerate(p for p in splitter.split_text(doc.page_content) if "section" in p.metadata):
            metadata = {**doc.metadata, **part.metadata, "chunk_id": f"{doc.metadata['doc_id']}#{index}"}
            text = f"{part.metadata['title']} - {part.metadata['section']}: {' '.join(part.page_content.split())}"
            chunks.append(Document(page_content=text, metadata=metadata, id=metadata["chunk_id"]))
    return chunks
