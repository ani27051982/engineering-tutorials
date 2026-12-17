"""Feature flags pattern: kill switch, allow/deny lists, attribute rules and a stable percentage rollout.

Author: Animesh Kumar Dubey
"""

from microservices.featureflags.feature_flags import (
    AttributeRule,
    Evaluation,
    EvaluationContext,
    FeatureFlags,
    FlagDefinition,
    FlagError,
    Reason,
)

__all__ = [
    "AttributeRule",
    "Evaluation",
    "EvaluationContext",
    "FeatureFlags",
    "FlagDefinition",
    "FlagError",
    "Reason",
]
