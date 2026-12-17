"""Unit tests for example 5, cursor pagination.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import Cursor, FeedRanker, Post, cursor_page, offset_page

pytestmark = pytest.mark.unit


def ranked(n, as_of=0):
    return FeedRanker().rank("bo", [Post(i, "ana", "t", 0) for i in range(1, n + 1)], as_of)


def test_cursor_round_trips_and_is_opaque():
    c = Cursor(1_700_000_000_000, 1_440, 42)
    text = c.encode()
    assert ":" not in text and "=" not in text
    assert Cursor.decode(text) == c


@pytest.mark.parametrize("junk", ["", "!!!", "bm90IGEgY3Vyc29y", "MTox", "LTE6MToy"])
def test_malformed_cursor_is_rejected(junk):
    with pytest.raises(ValueError):
        Cursor.decode(junk)


def test_pages_cover_everything_once_and_last_page_has_no_cursor():
    items = ranked(7)
    seen, after = [], None
    while True:
        page = cursor_page(items, 3, after, as_of=0)
        seen += [i.post.post_id for i in page.items]
        if page.next_cursor is None:
            break
        after = Cursor.decode(page.next_cursor)
    assert seen == [7, 6, 5, 4, 3, 2, 1]


def test_exact_multiple_of_page_size_ends_without_empty_page():
    page = cursor_page(ranked(3), 3, None, as_of=0)
    assert page.next_cursor is None and len(page.items) == 3


def test_empty_feed():
    page = cursor_page([], 5, None, as_of=0)
    assert page.items == [] and page.next_cursor is None


def test_offset_page_slices():
    assert [i.post.post_id for i in offset_page(ranked(5), 2, 2)] == [3, 2]


@pytest.mark.parametrize("limit,offset", [(0, 0), (1, -1)])
def test_bad_page_arguments(limit, offset):
    with pytest.raises(ValueError):
        offset_page([], limit, offset)
    if limit < 1:
        with pytest.raises(ValueError):
            cursor_page([], limit, None, 0)
