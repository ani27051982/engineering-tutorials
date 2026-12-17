"""Facade pattern: ``OrderFacade.place_order`` over inventory, payment and shipping.

Author: Animesh Kumar Dubey
"""

from structural.facade.order_facade import (
    Inventory,
    OrderError,
    OrderFacade,
    OrderReceipt,
    OutOfStockError,
    PaymentDeclinedError,
    PaymentGateway,
    ShippingError,
    ShippingService,
)

__all__ = [
    "Inventory",
    "OrderError",
    "OrderFacade",
    "OrderReceipt",
    "OutOfStockError",
    "PaymentDeclinedError",
    "PaymentGateway",
    "ShippingError",
    "ShippingService",
]
