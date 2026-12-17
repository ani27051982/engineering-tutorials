"""Backend for Frontend pattern: one domain service, one tailored backend per client type.

Author: Animesh Kumar Dubey
"""

from microservices.backendforfrontend.bff import (
    CatalogService,
    InvalidPageError,
    MobileBff,
    MobileProductCard,
    MobileProductDetail,
    MobileProductPage,
    Product,
    RelatedItem,
    UnknownProductError,
    WebBff,
    WebProductDetail,
    WebProductPage,
    WebProductView,
    thumbnail_url,
)

__all__ = [
    "CatalogService",
    "InvalidPageError",
    "MobileBff",
    "MobileProductCard",
    "MobileProductDetail",
    "MobileProductPage",
    "Product",
    "RelatedItem",
    "UnknownProductError",
    "WebBff",
    "WebProductDetail",
    "WebProductPage",
    "WebProductView",
    "thumbnail_url",
]
