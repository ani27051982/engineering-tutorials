"""Service Discovery pattern: a registry with heartbeats and a TTL, and a round-robin client.

Author: Animesh Kumar Dubey
"""

from microservices.servicediscovery.service_discovery import (
    DiscoveryClient,
    NoHealthyInstanceError,
    ServiceInstance,
    ServiceRegistry,
    UnknownInstanceError,
    UnknownServiceError,
)

__all__ = [
    "DiscoveryClient",
    "NoHealthyInstanceError",
    "ServiceInstance",
    "ServiceRegistry",
    "UnknownInstanceError",
    "UnknownServiceError",
]
