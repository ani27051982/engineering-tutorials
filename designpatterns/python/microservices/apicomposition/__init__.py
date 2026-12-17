"""API Composition pattern: one response built from several downstream services.

Author: Animesh Kumar Dubey
"""

from microservices.apicomposition.api_composition import (
    ApiComposer,
    Composition,
    CompositionError,
    Order,
    OrderDetails,
    OrderDetailsComposer,
    OrderLine,
    OrderService,
    PartFailure,
    RecommendationService,
    User,
    UserService,
)

__all__ = [
    "ApiComposer",
    "Composition",
    "CompositionError",
    "Order",
    "OrderDetails",
    "OrderDetailsComposer",
    "OrderLine",
    "OrderService",
    "PartFailure",
    "RecommendationService",
    "User",
    "UserService",
]
