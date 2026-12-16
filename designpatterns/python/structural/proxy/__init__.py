"""Proxy pattern: caching and access-control proxies in front of a slow service."""

from structural.proxy.data_service import (
    AccessControlProxy,
    CachingProxy,
    DataService,
    SlowDataService,
)

__all__ = ["AccessControlProxy", "CachingProxy", "DataService", "SlowDataService"]
