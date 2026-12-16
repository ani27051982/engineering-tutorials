"""Circuit Breaker pattern: CLOSED / OPEN / HALF_OPEN with an injected clock."""

from microservices.circuitbreaker.circuit_breaker import (
    BreakerState,
    CircuitBreaker,
    CircuitOpenError,
)

__all__ = ["BreakerState", "CircuitBreaker", "CircuitOpenError"]
