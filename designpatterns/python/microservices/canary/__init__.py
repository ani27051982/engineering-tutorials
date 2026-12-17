"""Canary release pattern: staged rollout by stable user bucket, automatic rollback on errors.

Author: Animesh Kumar Dubey
"""

from microservices.canary.canary_release import (
    CANARY,
    CANARY_STAGES,
    STABLE,
    CanaryError,
    CanaryRelease,
    CanaryState,
    VersionMetrics,
)
from microservices.canary.stable_hash import FNV_OFFSET_BASIS, FNV_PRIME, fnv1a32, stable_bucket

__all__ = [
    "CANARY",
    "CANARY_STAGES",
    "FNV_OFFSET_BASIS",
    "FNV_PRIME",
    "STABLE",
    "CanaryError",
    "CanaryRelease",
    "CanaryState",
    "VersionMetrics",
    "fnv1a32",
    "stable_bucket",
]
