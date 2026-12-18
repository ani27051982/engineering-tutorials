"""Auto-scaling with a load test: a fleet, a metrics pipeline and an HPA-style controller.

The same code runs on a virtual clock (the simulations, the worked examples
and the deterministic load test) and on the wall clock behind a real HTTP
API (``make run``). Python standard library only.

Author: Animesh Kumar Dubey
"""

from autoscaler.controller import Controller, ControllerConfig, Decision
from autoscaler.fleet import Conflict, Fleet, FleetConfig
from autoscaler.policies import (
    FixedPolicy,
    PredictivePolicy,
    ScheduledPolicy,
    SeasonalForecaster,
    StepPolicy,
    TargetTrackingPolicy,
    ThresholdPolicy,
)
from autoscaler.signals import MetricsPipeline

__all__ = [
    "Conflict", "Controller", "ControllerConfig", "Decision", "FixedPolicy", "Fleet", "FleetConfig",
    "MetricsPipeline", "PredictivePolicy", "ScheduledPolicy", "SeasonalForecaster", "StepPolicy",
    "TargetTrackingPolicy", "ThresholdPolicy",
]
