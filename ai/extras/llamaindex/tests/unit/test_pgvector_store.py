"""Unit tests for lesson 04 that need no database (URLs, naming, configuration).

Author: Animesh Kumar Dubey
"""

import pytest

from pgvector_store import HNSW, TABLE_PREFIX, main, pg_urls, physical_table, table_name_for

pytestmark = pytest.mark.unit


def test_one_url_becomes_a_sync_and_an_async_url():
    sync, async_ = pg_urls("postgresql://postgres:postgres@localhost:5432/ai")
    assert sync == "postgresql+psycopg2://postgres:postgres@localhost:5432/ai"
    assert async_ == "postgresql+asyncpg://postgres:postgres@localhost:5432/ai"


def test_url_without_password_and_with_a_driver_is_normalised():
    sync, async_ = pg_urls("postgresql+psycopg://postgres@127.0.0.1:5433/ai")
    assert sync == "postgresql+psycopg2://postgres@127.0.0.1:5433/ai"
    assert async_.startswith("postgresql+asyncpg://")


def test_password_with_special_characters_survives():
    sync, _ = pg_urls("postgresql://app:p%40ss%2Fword@db:5432/ai")
    assert "p%40ss%2Fword@db" in sync


def test_non_postgres_url_is_rejected_without_leaking_the_password():
    with pytest.raises(ValueError) as info:
        pg_urls("mysql://user:secret@db/ai")
    assert "secret" not in str(info.value)


def test_table_names_carry_the_section_prefix_and_library_prefix():
    table = table_name_for("Run_42")
    assert table == f"{TABLE_PREFIX}_run_42"
    assert physical_table(table) == "data_ai_extras_llamaindex_run_42"


@pytest.mark.parametrize("bad", ["x; drop table users", "a-b", "x" * 60, "run_1\n"])
def test_unsafe_or_too_long_names_are_refused(bad):
    with pytest.raises(ValueError):
        table_name_for(bad)


def test_hnsw_settings_use_cosine_distance():
    assert HNSW["hnsw_dist_method"] == "vector_cosine_ops"


def test_demo_explains_itself_when_the_database_is_not_configured(monkeypatch, capsys):
    monkeypatch.delenv("PGVECTOR_URL", raising=False)
    main()
    assert "PGVECTOR_URL is not set" in capsys.readouterr().out
