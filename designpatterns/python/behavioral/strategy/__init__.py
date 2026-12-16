"""Strategy pattern: interchangeable pricing rules used by a ``Checkout``."""

from behavioral.strategy.pricing import (
    BulkDiscount,
    Checkout,
    PercentageDiscount,
    PricingStrategy,
    RegularPricing,
    create_strategy,
)

__all__ = [
    "BulkDiscount",
    "Checkout",
    "PercentageDiscount",
    "PricingStrategy",
    "RegularPricing",
    "create_strategy",
]
