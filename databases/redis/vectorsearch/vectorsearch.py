"""Vector search with Redis Search: an HNSW (and FLAT) index on hashes, KNN, filters, ranges.

Author: Animesh Kumar Dubey

What it teaches
    Redis Stack's Search module (RediSearch) can index a vector stored in a hash field and
    answer "the k items most similar to this vector", optionally combined with ordinary
    filters (TAG, NUMERIC, TEXT). The pieces:

    - FT.CREATE idx ON HASH PREFIX 1 t:vectorsearch: SCHEMA ... embedding VECTOR HNSW 6
      TYPE FLOAT32 DIM 4 DISTANCE_METRIC COSINE. Every hash whose key starts with the prefix is
      indexed automatically on write; there is no separate "insert into index" step.
    - The vector is stored as raw bytes: DIM little-endian float32 values (numpy
      ``astype(float32).tobytes()``), 4 * DIM bytes. Not JSON, not text.
    - FT.SEARCH idx "*=>[KNN 3 @embedding $vec AS score]" PARAMS 2 vec <bytes> SORTBY score
      DIALECT 2. The ``$vec`` parameter needs DIALECT 2 or later.
    - Hybrid: "(@genre:{scifi})=>[KNN 3 ...]" first filters, then finds the 3 nearest among
      the matches.

    The embeddings here are hand made, 4 numbers per movie meaning roughly
    (space, romance, crime, comedy), so the results are easy to predict and never change.
    Real embeddings come from a model and have hundreds of dimensions.

How to run
    python redis/vectorsearch/vectorsearch.py    (REDIS_URL, default redis://localhost:6379/0)

Gotchas worth remembering
    - With COSINE the score is a DISTANCE (1 - cosine similarity): smaller is closer, 0 is
      identical direction. SORTBY score ascending.
    - A vector of the wrong length does not raise an error on HSET: the document is just left
      out of the index and FT.INFO counts it under hash_indexing_failures.
    - HNSW is approximate (fast, may miss a true neighbour on big data); FLAT is exact brute
      force. On a few thousand vectors FLAT is fine.
    - With decode_responses=True never RETURN the vector field: its bytes are not UTF-8.
    - FT.CREATE over hashes that already exist returns before they are indexed (a background
      scan); wait for FT.INFO percent_indexed = 1 before querying.
    - FT.DROPINDEX keeps the hashes; add DD to delete them too. FT.CREATE fails if the name
      exists, so drop first when re-running.
"""

from __future__ import annotations

import os
import sys
import time

import numpy as np
import redis
from redis.commands.search.field import NumericField, TagField, TextField, VectorField
from redis.commands.search.index_definition import IndexDefinition, IndexType
from redis.commands.search.query import Query

DEFAULT_URL = "redis://localhost:6379/0"
PREFIX = "t:vectorsearch:"
INDEX = "t_vectorsearch_idx"
FLAT_INDEX = "t_vectorsearch_flat_idx"
DIM = 4

# (id, title, genre, year, embedding as (space, romance, crime, comedy))
MOVIES = [
    (1, "Star Voyage", "scifi", 1999, [0.95, 0.05, 0.05, 0.10]),
    (2, "Moon Colony", "scifi", 2015, [0.90, 0.20, 0.00, 0.05]),
    (3, "Orbit of Hearts", "romance", 2018, [0.60, 0.80, 0.00, 0.10]),
    (4, "Paris in Spring", "romance", 2004, [0.00, 0.95, 0.05, 0.20]),
    (5, "The Heist", "crime", 2010, [0.05, 0.05, 0.95, 0.20]),
    (6, "Space Cops", "comedy", 2021, [0.60, 0.00, 0.50, 0.60]),
    (7, "Laugh Track", "comedy", 2012, [0.00, 0.20, 0.10, 0.95]),
    (8, "Galaxy Lovers", "romance", 2023, [0.70, 0.70, 0.00, 0.20]),
]


def key(*parts) -> str:
    return PREFIX + ":".join(str(p) for p in parts)


def to_bytes(vector) -> bytes:
    """FLOAT32, little endian, exactly DIM values: the format a FLOAT32 VECTOR field reads."""
    arr = np.asarray(vector, dtype="<f4")
    if arr.shape != (DIM,):
        raise ValueError(f"expected {DIM} values, got shape {arr.shape}")
    return arr.tobytes()


def from_bytes(data: bytes) -> list[float]:
    return np.frombuffer(data, dtype="<f4").tolist()


def raw_client(r: redis.Redis) -> redis.Redis:
    """A client on the same server that returns bytes (to read the vector field back)."""
    pool = r.connection_pool
    kwargs = {**pool.connection_kwargs, "decode_responses": False}
    return redis.Redis(connection_pool=redis.ConnectionPool(connection_class=pool.connection_class, **kwargs))


def drop_index(r: redis.Redis, name: str) -> bool:
    """FT.DROPINDEX (without DD); False if the index did not exist."""
    try:
        r.ft(name).dropindex(delete_documents=False)
        return True
    except redis.ResponseError as e:
        if "unknown index" in str(e).lower() or "no such index" in str(e).lower():
            return False
        raise


def reset(r: redis.Redis) -> int:
    drop_index(r, INDEX)
    drop_index(r, FLAT_INDEX)
    keys = list(r.scan_iter(match=PREFIX + "*", count=500))
    if keys:
        r.unlink(*keys)
    return len(keys)


def schema(algorithm: str = "HNSW") -> list:
    """TEXT title, TAG genre, NUMERIC year, VECTOR embedding (HNSW or FLAT, cosine)."""
    vector_options = {"TYPE": "FLOAT32", "DIM": DIM, "DISTANCE_METRIC": "COSINE"}
    if algorithm == "HNSW":
        vector_options.update({"M": 16, "EF_CONSTRUCTION": 200})  # the defaults, made explicit
    return [
        TextField("title"),
        TagField("genre"),
        NumericField("year", sortable=True),
        VectorField("embedding", algorithm, vector_options),
    ]


def create_index(r: redis.Redis, name: str = INDEX, algorithm: str = "HNSW") -> None:
    """FT.CREATE name ON HASH PREFIX 1 t:vectorsearch: SCHEMA ..., then wait for the backfill."""
    definition = IndexDefinition(prefix=[PREFIX], index_type=IndexType.HASH)
    r.ft(name).create_index(schema(algorithm), definition=definition)
    wait_until_indexed(r, name)


def wait_until_indexed(r: redis.Redis, name: str, timeout: float = 10.0) -> None:
    """An index created over EXISTING hashes fills in the background: FT.CREATE returns first.

    Querying before ``percent_indexed`` reaches 1 silently misses documents, so wait for it.
    Hashes written after the index exists are indexed synchronously by the HSET itself.
    """
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        info = r.ft(name).info()
        if float(info["percent_indexed"]) >= 1 and int(info["indexing"]) == 0:
            return
        time.sleep(0.01)
    raise TimeoutError(f"index {name} still building after {timeout} s")


def add_movie(r: redis.Redis, movie_id: int, title: str, genre: str, year: int, vector) -> None:
    r.hset(key("movie", movie_id), mapping={"title": title, "genre": genre, "year": year,
                                             "embedding": to_bytes(vector)})


def knn_query(k: int, filter_expr: str = "*") -> Query:
    """``<filter>=>[KNN k @embedding $vec AS score]`` sorted by distance, DIALECT 2.

    The filter is any Search query: ``*`` (everything), ``@genre:{romance}``,
    ``@year:[2014 +inf]``, or a combination in parentheses.
    """
    base = filter_expr if filter_expr == "*" else f"({filter_expr})"
    return (Query(f"{base}=>[KNN {k} @embedding $vec AS score]")
            .sort_by("score")
            .return_fields("title", "genre", "year", "score")
            .paging(0, k)
            .dialect(2))


def range_query(radius: float) -> Query:
    """Every vector within ``radius`` (cosine distance) of $vec: VECTOR_RANGE."""
    return (Query(f"@embedding:[VECTOR_RANGE {radius} $vec]=>{{$YIELD_DISTANCE_AS: score}}")
            .sort_by("score")
            .return_fields("title", "score")
            .paging(0, 100)
            .dialect(2))


def search(r: redis.Redis, query: Query, vector, index: str = INDEX) -> list[tuple[str, float]]:
    """Run a vector query; returns (title, distance rounded to 3 places)."""
    result = r.ft(index).search(query, query_params={"vec": to_bytes(vector)})
    return [(doc.title, round(float(doc.score), 3)) for doc in result.docs]


def cosine_distance(a, b) -> float:
    """What the index computes, done with numpy: 1 - a.b / (|a| |b|)."""
    a, b = np.asarray(a, dtype=np.float64), np.asarray(b, dtype=np.float64)
    return float(1 - a.dot(b) / (np.linalg.norm(a) * np.linalg.norm(b)))


def index_info(r: redis.Redis, name: str = INDEX) -> dict:
    info = r.ft(name).info()
    return {"num_docs": int(info["num_docs"]),
            "hash_indexing_failures": int(info["hash_indexing_failures"]),
            "percent_indexed": float(info["percent_indexed"])}


def demo(r: redis.Redis, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== Build the index, then add hashes ==")
    create_index(r)
    for movie in MOVIES:
        add_movie(r, *movie)
    p("FT.INFO:", index_info(r))
    stored = raw_client(r).hget(key("movie", 1), "embedding")  # bytes: needs a non-decoding client
    p("a vector is", len(stored), "bytes (4 dims x float32), read back:", [round(x, 2) for x in from_bytes(stored)])

    p("\n== KNN 3: what is closest to a space movie? ==")
    space = [1.0, 0.0, 0.0, 0.0]
    for title, score in search(r, knn_query(3), space):
        p(f"{score:.3f}  {title}")
    p("numpy check, distance to Star Voyage:", round(cosine_distance(space, MOVIES[0][4]), 3))

    p("\n== KNN 3 for 'space romance' ==")
    for title, score in search(r, knn_query(3), [0.7, 0.7, 0.0, 0.1]):
        p(f"{score:.3f}  {title}")

    p("\n== Hybrid: filter first, then KNN ==")
    p("@genre:{romance}, near a space vector:")
    for title, score in search(r, knn_query(2, "@genre:{romance}"), space):
        p(f"  {score:.3f}  {title}")
    p("@genre:{scifi|comedy} @year:[2014 +inf], near a crime vector:")
    for title, score in search(r, knn_query(3, "@genre:{scifi|comedy} @year:[2014 +inf]"), [0, 0, 1, 0]):
        p(f"  {score:.3f}  {title}")
    p("only 2 movies match the filter, so KNN 3 returns 2")

    p("\n== Range query: everything within distance 0.1 of 'comedy' ==")
    p(search(r, range_query(0.1), [0, 0, 0, 1]))

    p("\n== FLAT (exact) index on the same hashes gives the same neighbours ==")
    create_index(r, FLAT_INDEX, "FLAT")
    p("HNSW:", [t for t, _ in search(r, knn_query(4), space)])
    p("FLAT:", [t for t, _ in search(r, knn_query(4), space, index=FLAT_INDEX)])

    p("\n== A vector of the wrong size is silently skipped ==")
    r.hset(key("movie", 99), mapping={"title": "Broken", "genre": "scifi", "year": 2020,
                                      "embedding": np.asarray([1, 0, 0], dtype="<f4").tobytes()})
    p("HSET worked, EXISTS:", r.exists(key("movie", 99)))
    p("FT.INFO now:", index_info(r))
    try:
        to_bytes([1, 0, 0])
    except ValueError as e:
        p("to_bytes guards against it in the client:", e)


def main() -> None:
    r = redis.Redis.from_url(os.environ.get("REDIS_URL", DEFAULT_URL), decode_responses=True)
    reset(r)
    demo(r, sys.stdout)


if __name__ == "__main__":
    main()
