"""Backend for Frontend (BFF): one backend per kind of client.

A phone on a slow network and a desktop browser want different things from
the same product data:

* **mobile**: few fields, small pages, a small image, and a "next page"
  pointer for infinite scroll;
* **web**: every field a product page shows, bigger pages with page numbers,
  and related items in the same response (no extra round trips).

A single general-purpose API (:class:`CatalogService`) fits neither: mobile
over-fetches (description, full-size image, warehouse fields such as
``weight_grams``), and web under-fetches (it needs one more call per product
for related items). Each BFF calls the general service and shapes the result
for exactly one client. The domain logic stays in the domain service; a BFF
only selects, reshapes and aggregates.

Behaviour matches ``fixtures/regression/backendforfrontend.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass


class UnknownProductError(LookupError):
    """No product has this id."""


class InvalidPageError(ValueError):
    """Pages are 1-based; ``page < 1`` is a client bug, not an empty page."""


@dataclass(frozen=True)
class Product:
    """The domain model, with fields no client should receive (``stock``, ``weight_grams``)."""

    id: str
    name: str
    description: str
    price_cents: int
    image_url: str
    category: str
    stock: int
    weight_grams: int


class CatalogService:
    """The general-purpose product domain service shared by every client."""

    def __init__(self, products: list[Product]) -> None:
        """Hold the catalog in the given order (the order lists and related items use)."""
        self._products = list(products)

    def count(self) -> int:
        """Number of products."""
        return len(self._products)

    def list_products(self, offset: int, limit: int) -> list[Product]:
        """Products ``offset .. offset + limit`` (empty past the end)."""
        return self._products[offset : offset + limit]

    def get_product(self, product_id: str) -> Product:
        """Return one product.

        Raises:
            UnknownProductError: if no product has this id.
        """
        for product in self._products:
            if product.id == product_id:
                return product
        raise UnknownProductError(product_id)

    def related_products(self, product_id: str, limit: int) -> list[Product]:
        """Same category, catalog order, the product itself excluded, at most ``limit``.

        Raises:
            UnknownProductError: if no product has this id.
        """
        product = self.get_product(product_id)
        same = [p for p in self._products if p.category == product.category and p.id != product.id]
        return same[:limit]


def thumbnail_url(image_url: str) -> str:
    """The 200-pixel rendition of an image (an image CDN resizes on the fly)."""
    return image_url + "?w=200"


def _check_page_size(page_size: int) -> None:
    if page_size < 1:
        raise ValueError("page_size must be >= 1")


def _check_page(page: int) -> None:
    if page < 1:
        raise InvalidPageError(f"pages start at 1, got {page}")


@dataclass(frozen=True)
class MobileProductCard:
    """A list row on a phone: four fields and a thumbnail."""

    id: str
    name: str
    price_cents: int
    thumbnail_url: str


@dataclass(frozen=True)
class MobileProductPage:
    """A page for infinite scroll: ``next_page`` is ``None`` at the end."""

    items: list[MobileProductCard]
    next_page: int | None


@dataclass(frozen=True)
class MobileProductDetail:
    """The product screen on a phone."""

    id: str
    name: str
    price_cents: int
    thumbnail_url: str
    in_stock: bool


class MobileBff:
    """Backend for the mobile app: lean payloads, small pages."""

    def __init__(self, catalog: CatalogService, page_size: int = 2) -> None:
        """Create the BFF. ``page_size`` is small: phones show few rows at a time.

        Raises:
            ValueError: if ``page_size < 1``.
        """
        _check_page_size(page_size)
        self._catalog = catalog
        self._page_size = page_size

    def product_list(self, page: int) -> MobileProductPage:
        """One page of product cards. A page past the end is empty.

        Raises:
            InvalidPageError: if ``page < 1``.
        """
        _check_page(page)
        offset = (page - 1) * self._page_size
        products = self._catalog.list_products(offset, self._page_size)
        cards = [MobileProductCard(p.id, p.name, p.price_cents, thumbnail_url(p.image_url)) for p in products]
        more = offset + self._page_size < self._catalog.count()
        return MobileProductPage(cards, page + 1 if more else None)

    def product_detail(self, product_id: str) -> MobileProductDetail:
        """The product screen. ``in_stock`` is derived: the stock count stays private.

        Raises:
            UnknownProductError: if no product has this id.
        """
        p = self._catalog.get_product(product_id)
        return MobileProductDetail(p.id, p.name, p.price_cents, thumbnail_url(p.image_url), p.stock > 0)


@dataclass(frozen=True)
class WebProductView:
    """A product as the website lists it."""

    id: str
    name: str
    description: str
    price_cents: int
    image_url: str
    category: str
    in_stock: bool


@dataclass(frozen=True)
class WebProductPage:
    """A numbered page, as a desktop pager needs it."""

    items: list[WebProductView]
    page: int
    page_size: int
    total_items: int
    total_pages: int


@dataclass(frozen=True)
class RelatedItem:
    """A small card for the "you may also like" strip."""

    id: str
    name: str
    price_cents: int


@dataclass(frozen=True)
class WebProductDetail:
    """The full product page, with related items already included."""

    id: str
    name: str
    description: str
    price_cents: int
    image_url: str
    category: str
    in_stock: bool
    related: list[RelatedItem]


def _web_view(p: Product) -> WebProductView:
    return WebProductView(p.id, p.name, p.description, p.price_cents, p.image_url, p.category, p.stock > 0)


class WebBff:
    """Backend for the website: full details, bigger pages, related items."""

    def __init__(self, catalog: CatalogService, page_size: int = 4, related_limit: int = 3) -> None:
        """Create the BFF.

        Raises:
            ValueError: if ``page_size < 1`` or ``related_limit < 0``.
        """
        _check_page_size(page_size)
        if related_limit < 0:
            raise ValueError("related_limit must be >= 0")
        self._catalog = catalog
        self._page_size = page_size
        self._related_limit = related_limit

    def product_list(self, page: int) -> WebProductPage:
        """One numbered page. A page past the end is empty.

        Raises:
            InvalidPageError: if ``page < 1``.
        """
        _check_page(page)
        total = self._catalog.count()
        products = self._catalog.list_products((page - 1) * self._page_size, self._page_size)
        total_pages = (total + self._page_size - 1) // self._page_size  # integer ceil
        return WebProductPage([_web_view(p) for p in products], page, self._page_size, total, total_pages)

    def product_detail(self, product_id: str) -> WebProductDetail:
        """The product page with related items, aggregated server-side in one response.

        Raises:
            UnknownProductError: if no product has this id.
        """
        p = self._catalog.get_product(product_id)
        related = [
            RelatedItem(r.id, r.name, r.price_cents)
            for r in self._catalog.related_products(product_id, self._related_limit)
        ]
        view = _web_view(p)
        return WebProductDetail(
            view.id, view.name, view.description, view.price_cents, view.image_url, view.category, view.in_stock,
            related,
        )


def main() -> None:
    """Demo: one catalog served by two BFFs, each shaping the data for its own client.

    Run from ``designpatterns/python``::

        python3 -m microservices.backendforfrontend.bff
    """
    print("== Backend for Frontend ==")
    catalog = CatalogService([
        Product("p1", "Desk lamp", "LED, dimmable", 2_999, "https://img.example.com/p1.jpg", "home", 12, 900),
        Product("p2", "Mug", "350 ml stoneware", 899, "https://img.example.com/p2.jpg", "kitchen", 0, 400),
        Product("p3", "Rug", "Wool, 120 x 180", 8_900, "https://img.example.com/p3.jpg", "home", 3, 4_000),
        Product("p4", "Cushion", "Linen cover", 1_999, "https://img.example.com/p4.jpg", "home", 5, 300),
        Product("p5", "Kettle", "1.7 l", 3_499, "https://img.example.com/p5.jpg", "kitchen", 7, 1_100),
    ])
    mobile = MobileBff(catalog)
    web = WebBff(catalog)
    # Mobile: small pages for infinite scroll, a thumbnail, no stock count.
    page = mobile.product_list(1)
    print(f"mobile product_list(1) -> {[c.name for c in page.items]}, next_page {page.next_page}")
    print(f"  first card -> {page.items[0]}")
    print(f"mobile product_list(3) -> {[c.name for c in mobile.product_list(3).items]}, "
          f"next_page {mobile.product_list(3).next_page}")
    print(f"mobile product_detail('p2') -> {mobile.product_detail('p2')}")
    # Web: bigger numbered pages and related items aggregated server-side.
    web_page = web.product_list(1)
    print(f"web product_list(1) -> {len(web_page.items)} items, page {web_page.page} of {web_page.total_pages}")
    detail = web.product_detail("p1")
    related = [r.name for r in detail.related]
    print(f"web product_detail('p1') -> {detail.name}: {detail.description}, related {related}")
    print(f"web product_list(9) past the end (edge case) -> {web.product_list(9).items}")
    try:
        mobile.product_detail("p9")
    except UnknownProductError as exc:
        print(f"mobile product_detail('p9') -> error: {type(exc).__name__} {exc}")
    try:
        web.product_list(0)
    except InvalidPageError as exc:
        print(f"web product_list(0) -> error: {exc}")


if __name__ == "__main__":
    main()
