"""Unit tests for the Backend for Frontend pattern (microservices/backendforfrontend).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import dataclasses

import pytest

from microservices.backendforfrontend import (
    CatalogService,
    InvalidPageError,
    MobileBff,
    Product,
    UnknownProductError,
    WebBff,
    thumbnail_url,
)

pytestmark = pytest.mark.unit


def product(pid: str, category: str = "shoes", stock: int = 1) -> Product:
    return Product(pid, f"Name {pid}", f"About {pid}", 1000, f"https://img/{pid}.jpg", category, stock, 500)


@pytest.fixture
def catalog() -> CatalogService:
    return CatalogService([product("p1"), product("p2", stock=0), product("p3", "hats"), product("p4"),
                           product("p5"), product("p6")])


def test_mobile_cards_have_four_fields_and_a_thumbnail(catalog: CatalogService) -> None:
    page = MobileBff(catalog).product_list(1)
    assert [c.id for c in page.items] == ["p1", "p2"]
    assert page.next_page == 2
    assert [f.name for f in dataclasses.fields(page.items[0])] == ["id", "name", "price_cents", "thumbnail_url"]
    assert page.items[0].thumbnail_url == "https://img/p1.jpg?w=200"


def test_mobile_last_page_has_no_next_page(catalog: CatalogService) -> None:
    bff = MobileBff(catalog)
    assert bff.product_list(3).next_page is None
    assert bff.product_list(9).items == []


def test_mobile_detail_hides_the_stock_count(catalog: CatalogService) -> None:
    detail = MobileBff(catalog).product_detail("p2")
    assert detail.in_stock is False
    assert not hasattr(detail, "stock")


def test_web_page_has_page_numbers_and_full_views(catalog: CatalogService) -> None:
    page = WebBff(catalog).product_list(2)
    assert [v.id for v in page.items] == ["p5", "p6"]
    assert (page.page, page.page_size, page.total_items, page.total_pages) == (2, 4, 6, 2)
    assert page.items[0].description == "About p5" and page.items[0].image_url == "https://img/p5.jpg"


def test_web_detail_includes_related_items_of_the_same_category(catalog: CatalogService) -> None:
    detail = WebBff(catalog, related_limit=2).product_detail("p4")
    assert [r.id for r in detail.related] == ["p1", "p2"]
    assert WebBff(catalog).product_detail("p3").related == []


def test_page_sizes_are_per_client_and_configurable(catalog: CatalogService) -> None:
    assert len(MobileBff(catalog, page_size=5).product_list(1).items) == 5
    assert WebBff(catalog, page_size=6).product_list(1).total_pages == 1
    with pytest.raises(ValueError):
        MobileBff(catalog, page_size=0)
    with pytest.raises(ValueError):
        WebBff(catalog, page_size=0)


@pytest.mark.parametrize("page", [0, -1])
def test_page_below_one_is_an_error(catalog: CatalogService, page: int) -> None:
    with pytest.raises(InvalidPageError):
        MobileBff(catalog).product_list(page)
    with pytest.raises(InvalidPageError):
        WebBff(catalog).product_list(page)


def test_unknown_product_is_an_error(catalog: CatalogService) -> None:
    with pytest.raises(UnknownProductError):
        MobileBff(catalog).product_detail("nope")
    with pytest.raises(UnknownProductError):
        WebBff(catalog).product_detail("nope")


def test_one_general_api_fits_neither_client(catalog: CatalogService) -> None:
    """Why BFFs exist: the general API over-fetches for mobile and needs extra calls for web."""
    general_fields = len(dataclasses.fields(Product))
    mobile_fields = len(dataclasses.fields(MobileBff(catalog).product_list(1).items[0]))
    assert mobile_fields < general_fields  # mobile would download fields it never shows
    # Web through the general API: one list call plus one related call per product shown.
    calls = 1 + len(catalog.list_products(0, 4))
    assert calls == 5  # the web BFF does this server-side; the browser makes one request
    assert thumbnail_url("x.jpg") == "x.jpg?w=200"
